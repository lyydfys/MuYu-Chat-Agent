#include "mca/qnn/qnn_anima_text_encoder.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

#if !defined(MCA_HOST_CONTRACT_TEST_ONLY) && MCA_QNN_SYSTEM_LOADER_HAS_SDK
#include "mca/qnn/qnn_bundle_files.hpp"
#include "mca/qnn/qnn_conditioning_pipeline.hpp"
#include "mca/qnn/qnn_prompt_cache.hpp"
#include "mca/qnn/qnn_tensor_quantizer.hpp"
#include "qnn_controlnet_execution.hpp"
#endif

namespace mca::qnn {

namespace {

constexpr std::array<float, kAnimaLatentChannels> kWan21LatentMean = {
    -0.7571f, -0.7089f, -0.9113f,  0.1075f,
    -0.1745f,  0.9653f, -0.1517f,  1.5508f,
     0.4134f, -0.0715f,  0.5517f, -0.3632f,
    -0.1922f, -0.9497f,  0.2503f, -0.2921f
};

constexpr std::array<float, kAnimaLatentChannels> kWan21LatentStd = {
    2.8184f, 1.4541f, 2.3275f, 2.6558f,
    1.2196f, 1.7708f, 2.6052f, 2.0743f,
    3.2687f, 2.1526f, 2.8652f, 1.5579f,
    1.6382f, 1.1253f, 2.8251f, 1.9160f
};

std::string lowercase_ascii(std::string text) {
    for (char& ch : text) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return text;
}

size_t product_dims(const std::vector<uint32_t>& dims) {
    if (dims.empty()) return 0u;
    size_t p = 1u;
    for (uint32_t d : dims) {
        if (d == 0u || p > std::numeric_limits<size_t>::max() / static_cast<size_t>(d)) {
            return 0u;
        }
        p *= static_cast<size_t>(d);
    }
    return p;
}

#if !defined(MCA_HOST_CONTRACT_TEST_ONLY) && MCA_QNN_SYSTEM_LOADER_HAS_SDK
std::string find_bundle_file(const std::string& bundle_root, const std::string& filename) {
    const std::string direct = join_path(bundle_root, filename);
    if (exists_file(direct)) return direct;
    const auto files = list_files_recursive(bundle_root);
    return qnn_nonempty_bundle_file_named(files, filename);
}

bool read_token_emb_fp16(
        const std::string& path,
        std::vector<uint16_t>* out,
        size_t hidden_dim,
        std::string* error) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in.is_open()) {
        if (error) *error = "Failed to open Anima token_emb.bin at " + path;
        return false;
    }
    const std::streamoff raw_size = in.tellg();
    const size_t row_bytes = hidden_dim * sizeof(uint16_t);
    if (raw_size <= 0 || row_bytes == 0u || (static_cast<size_t>(raw_size) % row_bytes) != 0u) {
        if (error) *error = "Anima token_emb.bin byte size is invalid or unaligned to hidden_dim * 2.";
        return false;
    }
    out->resize(static_cast<size_t>(raw_size) / sizeof(uint16_t));
    in.seekg(0, std::ios::beg);
    if (!in.read(reinterpret_cast<char*>(out->data()), raw_size)) {
        if (error) *error = "Failed reading Anima token_emb.bin weights.";
        return false;
    }
    return true;
}

std::string build_anima_branch_cache_key(const std::string& label, const AnimaDualTokenBranch& branch) {
    std::vector<uint8_t> raw;
    raw.reserve(label.size() + 4u * (branch.qwen_ids.size() + branch.t5_ids.size()) * 2u + 32u);
    raw.insert(raw.end(), label.begin(), label.end());
    auto append_vec = [&](const void* data, size_t bytes) {
        const auto* ptr = static_cast<const uint8_t*>(data);
        raw.insert(raw.end(), ptr, ptr + bytes);
    };
    const uint32_t counts[5] = {
        static_cast<uint32_t>(branch.qwen_ids.size()),
        static_cast<uint32_t>(branch.qwen_weights.size()),
        static_cast<uint32_t>(branch.qwen_mask.size()),
        static_cast<uint32_t>(branch.t5_ids.size()),
        static_cast<uint32_t>(branch.t5_mask.size()),
    };
    append_vec(counts, sizeof(counts));
    append_vec(branch.qwen_ids.data(), branch.qwen_ids.size() * sizeof(int32_t));
    append_vec(branch.qwen_weights.data(), branch.qwen_weights.size() * sizeof(float));
    append_vec(branch.qwen_mask.data(), branch.qwen_mask.size() * sizeof(float));
    append_vec(branch.t5_ids.data(), branch.t5_ids.size() * sizeof(int32_t));
    append_vec(branch.t5_mask.data(), branch.t5_mask.size() * sizeof(float));
    return label + ":" + mca::qnn::controlnet::sha256_hex_bytes(raw.data(), raw.size());
}

bool is_integer_qnn_type(Qnn_DataType_t dtype) {
    return dtype == QNN_DATATYPE_INT_32 || dtype == QNN_DATATYPE_UINT_32 ||
           dtype == QNN_DATATYPE_INT_64 || dtype == QNN_DATATYPE_UINT_64;
}
#endif

}  // namespace

float ieee_fp16_to_fp32(uint16_t bits) {
    const uint32_t sign = static_cast<uint32_t>(bits & 0x8000u) << 16;
    const uint32_t exp = (bits >> 10) & 0x1Fu;
    uint32_t mant = bits & 0x03FFu;
    uint32_t out_bits = 0u;
    if (exp == 0u) {
        if (mant == 0u) {
            out_bits = sign;
        } else {
            uint32_t shift = 1u;
            while ((mant & 0x0400u) == 0u) {
                mant <<= 1u;
                ++shift;
            }
            mant &= 0x03FFu;
            const uint32_t out_exp = 127u - 15u + 1u - shift;
            out_bits = sign | (out_exp << 23) | (mant << 13);
        }
    } else if (exp == 31u) {
        out_bits = sign | 0x7F800000u | (mant << 13);
    } else {
        out_bits = sign | ((exp + (127u - 15u)) << 23) | (mant << 13);
    }
    float out = 0.0f;
    std::memcpy(&out, &out_bits, sizeof(float));
    return out;
}

bool resolve_anima_clip_4input_slots(
        const std::vector<AnimaTensorDescriptor>& inputs,
        AnimaClipInputSlotRoles* roles,
        std::string* error) {
    if (roles == nullptr) return false;
    *roles = AnimaClipInputSlotRoles{};
    if (inputs.size() < 4u) {
        if (error) *error = "4-input Anima clip.bin requires at least 4 input tensors.";
        return false;
    }

    auto slot_used = [&](int idx) {
        return idx == roles->embed_idx || idx == roles->t5_ids_idx ||
               idx == roles->t5_mask_idx || idx == roles->qwen_mask_idx ||
               idx == roles->t5_weights_idx;
    };

    for (size_t i = 0; i < inputs.size(); ++i) {
        const std::string low = lowercase_ascii(inputs[i].name);
        if (roles->embed_idx < 0 && low.find("embed") != std::string::npos) {
            roles->embed_idx = static_cast<int>(i);
        } else if (roles->t5_ids_idx < 0 && low.find("t5") != std::string::npos &&
                   (low.find("id") != std::string::npos || low.find("token") != std::string::npos ||
                    inputs[i].is_integer)) {
            roles->t5_ids_idx = static_cast<int>(i);
        } else if (roles->t5_mask_idx < 0 && low.find("t5") != std::string::npos &&
                   low.find("mask") != std::string::npos) {
            roles->t5_mask_idx = static_cast<int>(i);
        } else if (roles->qwen_mask_idx < 0 && low.find("qwen") != std::string::npos &&
                   low.find("mask") != std::string::npos) {
            roles->qwen_mask_idx = static_cast<int>(i);
        } else if (roles->t5_weights_idx < 0 && low.find("t5") != std::string::npos &&
                   low.find("weight") != std::string::npos) {
            roles->t5_weights_idx = static_cast<int>(i);
        }
    }

    // Fallback by rank, trailing hidden dimension (1024), and integer/float type for stripped tensor names.
    for (size_t i = 0; i < inputs.size(); ++i) {
        if (slot_used(static_cast<int>(i))) continue;
        const size_t elems = product_dims(inputs[i].dims);
        if (roles->embed_idx < 0 && !inputs[i].is_integer &&
            (elems == kAnimaSeqLen * kAnimaQwenHiddenDim ||
             (!inputs[i].dims.empty() && inputs[i].dims.back() == kAnimaQwenHiddenDim))) {
            roles->embed_idx = static_cast<int>(i);
        } else if (roles->t5_ids_idx < 0 && inputs[i].is_integer && elems == kAnimaSeqLen) {
            roles->t5_ids_idx = static_cast<int>(i);
        }
    }
    for (size_t i = 0; i < inputs.size(); ++i) {
        if (slot_used(static_cast<int>(i))) continue;
        const size_t elems = product_dims(inputs[i].dims);
        if (!inputs[i].is_integer && elems == kAnimaSeqLen) {
            if (roles->t5_mask_idx < 0) {
                roles->t5_mask_idx = static_cast<int>(i);
            } else if (roles->qwen_mask_idx < 0) {
                roles->qwen_mask_idx = static_cast<int>(i);
            }
        }
    }

    if (roles->embed_idx < 0 || roles->t5_ids_idx < 0 ||
        roles->t5_mask_idx < 0 || roles->qwen_mask_idx < 0) {
        if (error) {
            *error = "Unable to map Anima clip.bin 4 inputs (input_embedding, t5_ids, t5_mask, qwen_mask).";
        }
        return false;
    }
    return true;
}

bool apply_anima_qwen_token_weights(
        const std::vector<int32_t>& ids,
        const std::vector<float>& weights,
        const std::vector<float>& qwen_mask,
        const uint16_t* token_emb_fp16,
        size_t vocab_size,
        size_t hidden_dim,
        std::vector<float>* out_embedding,
        std::string* error) {
    if (token_emb_fp16 == nullptr || out_embedding == nullptr || vocab_size == 0u || hidden_dim == 0u) {
        if (error) *error = "Invalid token_emb.bin buffer or output pointer.";
        return false;
    }
    if (ids.empty() || ids.size() != qwen_mask.size() ||
        (!weights.empty() && weights.size() != ids.size())) {
        if (error) *error = "Anima Qwen token IDs, mask, and weight lengths must match.";
        return false;
    }

    const size_t seq_len = ids.size();
    out_embedding->resize(seq_len * hidden_dim);

    double sum_before = 0.0;
    size_t active_elems = 0u;
    bool has_non_unity_weight = false;

    for (size_t t = 0; t < seq_len; ++t) {
        const int32_t tok = ids[t];
        if (tok < 0 || static_cast<size_t>(tok) >= vocab_size) {
            if (error) *error = "Anima Qwen token ID exceeds token_emb.bin vocabulary size.";
            return false;
        }
        const uint16_t* row = token_emb_fp16 + static_cast<size_t>(tok) * hidden_dim;
        float* dst = out_embedding->data() + t * hidden_dim;
        const bool is_active = qwen_mask[t] > 0.5f;
        const float w = (is_active && !weights.empty() && std::isfinite(weights[t])) ? weights[t] : 1.0f;
        if (is_active && std::abs(w - 1.0f) > 1e-4f) {
            has_non_unity_weight = true;
        }
        for (size_t d = 0; d < hidden_dim; ++d) {
            const float v = ieee_fp16_to_fp32(row[d]);
            dst[d] = v;
            if (is_active) {
                sum_before += static_cast<double>(v);
                ++active_elems;
            }
        }
    }

    if (has_non_unity_weight && active_elems > 0u) {
        double sum_after = 0.0;
        for (size_t t = 0; t < seq_len; ++t) {
            if (qwen_mask[t] <= 0.5f) continue;
            const float w = !weights.empty() && std::isfinite(weights[t]) ? weights[t] : 1.0f;
            float* dst = out_embedding->data() + t * hidden_dim;
            for (size_t d = 0; d < hidden_dim; ++d) {
                dst[d] *= w;
                sum_after += static_cast<double>(dst[d]);
            }
        }
        const double mean_before = sum_before / static_cast<double>(active_elems);
        const double mean_after = sum_after / static_cast<double>(active_elems);
        if (std::abs(mean_before) > 1e-8 && std::abs(mean_after) > 1e-8) {
            const float rescale = static_cast<float>(mean_before / mean_after);
            for (size_t t = 0; t < seq_len; ++t) {
                if (qwen_mask[t] <= 0.5f) continue;
                float* dst = out_embedding->data() + t * hidden_dim;
                for (size_t d = 0; d < hidden_dim; ++d) {
                    dst[d] *= rescale;
                }
            }
        }
    }
    return true;
}

void apply_wan21_channel_affine(
        std::vector<float>& latents,
        size_t spatial_size,
        bool invert) {
    if (latents.size() < static_cast<size_t>(kAnimaLatentChannels) * spatial_size) return;
    for (int c = 0; c < kAnimaLatentChannels; ++c) {
        const float mean = kWan21LatentMean[static_cast<size_t>(c)];
        const float std_val = kWan21LatentStd[static_cast<size_t>(c)];
        const size_t offset = static_cast<size_t>(c) * spatial_size;
        if (!invert) {
            for (size_t i = 0; i < spatial_size; ++i) {
                latents[offset + i] = latents[offset + i] * std_val + mean;
            }
        } else {
            const float inv_std = 1.0f / std::max(std_val, 1e-6f);
            for (size_t i = 0; i < spatial_size; ++i) {
                latents[offset + i] = (latents[offset + i] - mean) * inv_std;
            }
        }
    }
}

#if !defined(MCA_HOST_CONTRACT_TEST_ONLY) && MCA_QNN_SYSTEM_LOADER_HAS_SDK

bool encode_anima_clip_conditioning(
        QnnCoherentRuntimeSession* session,
        const RuntimeProbe& runtime,
        const AnimaConditioningRequest& req,
        AnimaConditioningResult* out,
        std::string* error_stage,
        std::string* error_message) {
    if (session == nullptr || out == nullptr || error_stage == nullptr || error_message == nullptr) {
        return false;
    }
    *out = AnimaConditioningResult{};

    const bool token_id_file = !req.embeddings_path.empty() &&
        (req.cond_format == "qnn_clip_token_ids_i32" ||
         req.cond_format == "qnn_clip_token_ids_weights_v1" ||
         req.cond_format == "qnn_anima_dual_tokens_v1" ||
         req.embeddings_path.find(".i32") != std::string::npos);

    if (!req.has_dual_tokens && req.legacy_token_ids.empty() && !token_id_file) {
        if (!read_float_binary_file(req.embeddings_path, &out->conditioning_blob, error_message, &out->cond_sha256)) {
            *error_stage = "conditioning_read_failed";
            return false;
        }
        return true;
    }

    if (req.clip_path.empty()) {
        *error_stage = "clip_load_failed";
        *error_message = "Anima clip.bin is missing from the bundle.";
        return false;
    }
    if (!qnn_file_sha256(req.clip_path, &out->clip_sha256, error_message)) {
        *error_stage = "clip_load_failed";
        return false;
    }
    if (!req.embeddings_path.empty() && exists_file(req.embeddings_path)) {
        std::string dummy_sha;
        if (!qnn_file_sha256(req.embeddings_path, &out->cond_sha256, &dummy_sha)) {
            out->cond_sha256.clear();
        }
    }

    // Fast PromptCache pre-check on default [1, 512, 1024] output before loading clip.bin into HTP RAM.
    const std::string pos_cache_key = req.has_dual_tokens
        ? build_anima_branch_cache_key("pos", req.pos_branch)
        : std::string();
    const std::string neg_cache_key = (req.has_dual_tokens && req.use_cfg)
        ? build_anima_branch_cache_key("neg", req.neg_branch)
        : std::string();
    if (req.has_dual_tokens && !out->clip_sha256.empty()) {
        std::vector<float> cached_pos(kAnimaSeqLen * kAnimaQwenHiddenDim);
        const bool pos_hit = prompt_cache::load_prompt_cache(
            req.bundle_root, pos_cache_key, out->clip_sha256,
            prompt_cache::kModeAnima, static_cast<uint32_t>(kAnimaSeqLen),
            static_cast<uint32_t>(kAnimaQwenHiddenDim), 0u, cached_pos.data(), nullptr);
        std::vector<float> cached_neg;
        bool neg_hit = !req.use_cfg;
        if (pos_hit && req.use_cfg) {
            cached_neg.resize(kAnimaSeqLen * kAnimaQwenHiddenDim);
            neg_hit = prompt_cache::load_prompt_cache(
                req.bundle_root, neg_cache_key, out->clip_sha256,
                prompt_cache::kModeAnima, static_cast<uint32_t>(kAnimaSeqLen),
                static_cast<uint32_t>(kAnimaQwenHiddenDim), 0u, cached_neg.data(), nullptr);
        }
        if (pos_hit && neg_hit) {
            if (req.use_cfg) {
                out->conditioning_blob.reserve(cached_neg.size() + cached_pos.size());
                out->conditioning_blob.insert(out->conditioning_blob.end(), cached_neg.begin(), cached_neg.end());
                out->conditioning_blob.insert(out->conditioning_blob.end(), cached_pos.begin(), cached_pos.end());
            } else {
                out->conditioning_blob = std::move(cached_pos);
            }
            out->clip_encoded = true;
            out->used_four_input_clip = true;
            out->prompt_cache_hit = true;
            return true;
        }
    }

    QnnExecutableGraph clip_graph;
    if (!clip_graph.load_in_session(session, runtime, req.clip_path, "", false)) {
        *error_stage = "clip_load_failed";
        *error_message = clip_graph.message;
        clip_graph.close();
        return false;
    }
    out->clip_graph_name = clip_graph.graph_name;
    if (clip_graph.inputs.empty() || clip_graph.outputs.empty()) {
        clip_graph.close();
        *error_stage = "clip_graph_layout_invalid";
        *error_message = "clip.bin requires at least 1 input and 1 output.";
        return false;
    }

    if (clip_graph.inputs.size() >= 4u && req.has_dual_tokens) {
        std::vector<AnimaTensorDescriptor> descriptors;
        descriptors.reserve(clip_graph.inputs.size());
        for (const auto& binding : clip_graph.inputs) {
            descriptors.push_back({
                binding.name,
                binding.dimensions,
                is_integer_qnn_type(qnn_tensor_data_type(binding.tensor))
            });
        }
        AnimaClipInputSlotRoles slots{};
        if (!resolve_anima_clip_4input_slots(descriptors, &slots, error_message)) {
            clip_graph.close();
            *error_stage = "clip_graph_layout_invalid";
            return false;
        }
        const std::string token_emb_path = find_bundle_file(req.bundle_root, "token_emb.bin");
        if (token_emb_path.empty()) {
            clip_graph.close();
            *error_stage = "clip_token_emb_missing";
            *error_message = "4-input Anima clip.bin requires token_emb.bin in the bundle.";
            return false;
        }
        std::vector<uint16_t> token_emb_fp16;
        if (!read_token_emb_fp16(token_emb_path, &token_emb_fp16, kAnimaQwenHiddenDim, error_message)) {
            clip_graph.close();
            *error_stage = "clip_token_emb_invalid";
            return false;
        }
        const size_t vocab_size = token_emb_fp16.size() / kAnimaQwenHiddenDim;
        const auto& out_dims = clip_graph.outputs[0].dimensions;
        const size_t cache_seq = out_dims.size() >= 2u ? static_cast<size_t>(out_dims[1]) : 1u;
        const size_t cache_hid = out_dims.size() >= 3u ? static_cast<size_t>(out_dims[2]) :
            (out_dims.size() == 1u ? static_cast<size_t>(out_dims[0]) : 1u);

        auto run_4input_branch = [&](const std::string& label, const AnimaDualTokenBranch& branch,
                                     std::vector<float>* branch_out) -> bool {
            const std::string branch_key = label == "pos" ? pos_cache_key : neg_cache_key;
            if (!out->clip_sha256.empty() && cache_seq * cache_hid > 0u) {
                branch_out->resize(cache_seq * cache_hid);
                if (prompt_cache::load_prompt_cache(
                        req.bundle_root, branch_key, out->clip_sha256,
                        prompt_cache::kModeAnima, static_cast<uint32_t>(cache_seq),
                        static_cast<uint32_t>(cache_hid), 0u, branch_out->data(), nullptr)) {
                    out->prompt_cache_hit = true;
                    return true;
                }
                branch_out->clear();
            }
            std::vector<float> qwen_embed;
            if (!apply_anima_qwen_token_weights(
                    branch.qwen_ids, branch.qwen_weights, branch.qwen_mask,
                    token_emb_fp16.data(), vocab_size, kAnimaQwenHiddenDim,
                    &qwen_embed, error_message)) {
                return false;
            }
            long long clip_ms = 0;
            bool ok = qnn_write_float_tensor(&clip_graph.inputs[slots.embed_idx], qwen_embed.data(), qwen_embed.size(), error_message) &&
                      qnn_write_int32_vector_tensor(&clip_graph.inputs[slots.t5_ids_idx], branch.t5_ids.data(), branch.t5_ids.size(), error_message) &&
                      qnn_write_float_tensor(&clip_graph.inputs[slots.t5_mask_idx], branch.t5_mask.data(), branch.t5_mask.size(), error_message) &&
                      qnn_write_float_tensor(&clip_graph.inputs[slots.qwen_mask_idx], branch.qwen_mask.data(), branch.qwen_mask.size(), error_message);
            if (ok && slots.t5_weights_idx >= 0 && !branch.t5_weights.empty()) {
                ok = qnn_write_float_tensor(&clip_graph.inputs[slots.t5_weights_idx], branch.t5_weights.data(), branch.t5_weights.size(), error_message);
            }
            ok = ok && clip_graph.execute(&clip_ms, error_message) &&
                 qnn_read_float_tensor(clip_graph.outputs[0], branch_out, error_message);
            if (ok && !out->clip_sha256.empty() && branch_out->size() == cache_seq * cache_hid) {
                prompt_cache::save_prompt_cache(
                    req.bundle_root, branch_key, out->clip_sha256,
                    prompt_cache::kModeAnima, static_cast<uint32_t>(cache_seq),
                    static_cast<uint32_t>(cache_hid), 0u, branch_out->data(), nullptr);
            }
            return ok;
        };

        std::vector<float> pos_out;
        if (req.use_cfg) {
            std::vector<float> neg_out;
            if (!run_4input_branch("neg", req.neg_branch, &neg_out) ||
                !run_4input_branch("pos", req.pos_branch, &pos_out)) {
                clip_graph.close();
                *error_stage = "clip_execute_failed";
                return false;
            }
            out->conditioning_blob.reserve(neg_out.size() + pos_out.size());
            out->conditioning_blob.insert(out->conditioning_blob.end(), neg_out.begin(), neg_out.end());
            out->conditioning_blob.insert(out->conditioning_blob.end(), pos_out.begin(), pos_out.end());
        } else {
            if (!run_4input_branch("pos", req.pos_branch, &pos_out)) {
                clip_graph.close();
                *error_stage = "clip_execute_failed";
                return false;
            }
            out->conditioning_blob = std::move(pos_out);
        }
        clip_graph.close();
        out->clip_encoded = true;
        out->used_four_input_clip = true;
        return true;
    }

    // Fallback 1-input legacy token-ID graph.
    std::vector<int32_t> token_ids = req.legacy_token_ids;
    if (token_ids.empty() && req.has_dual_tokens) {
        if (req.use_cfg) {
            token_ids.insert(token_ids.end(), req.neg_branch.qwen_ids.begin(), req.neg_branch.qwen_ids.end());
        }
        token_ids.insert(token_ids.end(), req.pos_branch.qwen_ids.begin(), req.pos_branch.qwen_ids.end());
    } else if (token_ids.empty()) {
        std::vector<float> unused_weights;
        if (req.cond_format == "qnn_clip_token_ids_weights_v1") {
            QnnConditioningEvidence clip_ev{};
            if (!read_qnn_clip_token_weight_payload(
                    req.embeddings_path, &token_ids, &unused_weights, req.use_cfg,
                    &clip_ev, error_message, &out->cond_sha256)) {
                clip_graph.close();
                *error_stage = "conditioning_read_failed";
                return false;
            }
        } else if (!read_int32_binary_file(req.embeddings_path, &token_ids, error_message, &out->cond_sha256)) {
            clip_graph.close();
            *error_stage = "conditioning_read_failed";
            return false;
        }
    }
    if (token_ids.empty()) {
        clip_graph.close();
        *error_stage = "conditioning_read_failed";
        *error_message = "QNN Anima tokenIds payload is empty.";
        return false;
    }
    auto encode_seq = [&](const int32_t* ptr, size_t count, std::vector<float>* seq_out) -> bool {
        long long clip_ms = 0;
        return qnn_write_int32_vector_tensor(&clip_graph.inputs[0], ptr, count, error_message) &&
               clip_graph.execute(&clip_ms, error_message) &&
               qnn_read_float_tensor(clip_graph.outputs[0], seq_out, error_message);
    };
    if (req.use_cfg && token_ids.size() % 2u == 0u) {
        const size_t half = token_ids.size() / 2u;
        std::vector<float> neg_out;
        std::vector<float> pos_out;
        if (!encode_seq(token_ids.data(), half, &neg_out) ||
            !encode_seq(token_ids.data() + half, half, &pos_out)) {
            clip_graph.close();
            *error_stage = "clip_execute_failed";
            return false;
        }
        out->conditioning_blob.reserve(neg_out.size() + pos_out.size());
        out->conditioning_blob.insert(out->conditioning_blob.end(), neg_out.begin(), neg_out.end());
        out->conditioning_blob.insert(out->conditioning_blob.end(), pos_out.begin(), pos_out.end());
    } else if (!encode_seq(token_ids.data(), token_ids.size(), &out->conditioning_blob)) {
        clip_graph.close();
        *error_stage = "clip_execute_failed";
        return false;
    }
    clip_graph.close();
    out->clip_encoded = true;
    return true;
}

#endif

}  // namespace mca::qnn
