#include "mca/mnn/mnn_safetensors_converter.hpp"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <limits>
#include <memory>
#include <unordered_map>
#include <unordered_set>

#include "flatbuffers/flatbuffers.h"
#include "MNN_generated.h"

#if __has_include(<nlohmann/json.hpp>)
#include <nlohmann/json.hpp>
#elif __has_include("nlohmann/json.hpp")
#include "nlohmann/json.hpp"
#else
#include "../../../../../third_party/llama.cpp/vendor/nlohmann/json.hpp"
#endif

#if !defined(MCA_HOST_CONTRACT_TEST_ONLY) && (defined(MCA_WITH_MNN_LLM) && MCA_WITH_MNN_LLM)
#include <MNN/Interpreter.hpp>
#define MCA_CONVERTER_CAN_VERIFY_MNN 1
#else
#define MCA_CONVERTER_CAN_VERIFY_MNN 0
#endif

namespace mca::mnn {

namespace {

constexpr uint64_t kMaxSafeTensorsHeaderBytes = 64ULL * 1024ULL * 1024ULL;
constexpr size_t kDefaultMnnQuantBlockSize = 32u;

std::string normalize_key(const std::string& raw) {
    std::string out;
    out.reserve(raw.size());
    for (unsigned char ch : raw) {
        if (std::isalnum(ch)) {
            out.push_back(static_cast<char>(std::tolower(ch)));
        } else if (!out.empty() && out.back() != '_') {
            out.push_back('_');
        }
    }
    while (!out.empty() && out.back() == '_') out.pop_back();
    return out;
}

std::string strip_prefix_tokens(const std::string& s) {
    static const char* kPrefixes[] = {
        "model_diffusion_model_",
        "diffusion_model_",
        "cond_stage_model_transformer_text_model_",
        "cond_stage_model_transformer_",
        "cond_stage_model_",
        "conditioner_embedders_0_transformer_text_model_",
        "conditioner_embedders_1_model_",
        "first_stage_model_",
        "text_model_",
        "unet_",
        "vae_"
    };
    for (const char* p : kPrefixes) {
        const size_t len = std::strlen(p);
        if (s.rfind(p, 0) == 0) {
            return s.substr(len);
        }
    }
    return s;
}

float fp16_to_fp32(uint16_t bits) {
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
            out_bits = sign | ((127u - 15u + 1u - shift) << 23) | (mant << 13);
        }
    } else if (exp == 31u) {
        out_bits = sign | 0x7F800000u | (mant << 13);
    } else {
        out_bits = sign | ((exp + 112u) << 23) | (mant << 13);
    }
    float out = 0.0f;
    std::memcpy(&out, &out_bits, sizeof(float));
    return out;
}

size_t product_shape(const std::vector<uint64_t>& shape) {
    if (shape.empty()) return 1u;
    size_t p = 1u;
    for (uint64_t d : shape) {
        if (d == 0u) return 0u;
        p *= static_cast<size_t>(d);
    }
    return p;
}

bool read_file_bytes(const std::string& path, std::vector<uint8_t>* out, std::string* error) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in.is_open()) {
        if (error) *error = "Failed to open file: " + path;
        return false;
    }
    const std::streamoff sz = in.tellg();
    if (sz <= 0) {
        if (error) *error = "File is empty or unreadable: " + path;
        return false;
    }
    out->resize(static_cast<size_t>(sz));
    in.seekg(0, std::ios::beg);
    if (!in.read(reinterpret_cast<char*>(out->data()), sz)) {
        if (error) *error = "Failed reading file: " + path;
        return false;
    }
    return true;
}

bool write_file_bytes(const std::string& path, const uint8_t* data, size_t size, std::string* error) {
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out.is_open()) {
        if (error) *error = "Failed creating file: " + path;
        return false;
    }
    if (size > 0u) {
        out.write(reinterpret_cast<const char*>(data), static_cast<std::streamsize>(size));
    }
    if (!out.good()) {
        if (error) *error = "Failed writing file: " + path;
        return false;
    }
    return true;
}

bool file_exists(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    return in.good();
}

std::string join_path(const std::string& a, const std::string& b) {
    if (a.empty()) return b;
    const char last = a.back();
    if (last == '/' || last == '\\') return a + b;
    return a + "/" + b;
}

const SafeTensorView* find_tensor_for_op(
        const SafeTensorsFile& st,
        const std::unordered_map<std::string, std::string>& norm_lookup,
        const std::string& op_name,
        const char* suffix,
        size_t expected_elems) {
    if (op_name.empty()) return nullptr;
    const std::string norm_op = strip_prefix_tokens(normalize_key(op_name));
    const std::string candidate = norm_op + "_" + suffix;
    auto it = norm_lookup.find(candidate);
    if (it != norm_lookup.end()) {
        auto st_it = st.tensors.find(it->second);
        if (st_it != st.tensors.end() &&
            (expected_elems == 0u || product_shape(st_it->second.shape) == expected_elems)) {
            return &st_it->second;
        }
    }
    // Partial stem match ending with `<norm_op>_<suffix>` and exact tensor element count.
    for (const auto& kv : norm_lookup) {
        if (kv.first.size() > candidate.size() &&
            kv.first.compare(kv.first.size() - candidate.size(), candidate.size(), candidate) == 0) {
            auto st_it = st.tensors.find(kv.second);
            if (st_it != st.tensors.end() &&
                (expected_elems == 0u || product_shape(st_it->second.shape) == expected_elems)) {
                return &st_it->second;
            }
        }
    }
    return nullptr;
}

const SafeTensorView* find_tensor_by_candidates(
        const SafeTensorsFile& st,
        std::initializer_list<const char*> exact_names) {
    for (const char* name : exact_names) {
        auto it = st.tensors.find(name);
        if (it != st.tensors.end()) return &it->second;
    }
    return nullptr;
}

bool contains_layer_marker(const std::string& norm_name, const char* marker_a, const char* marker_b) {
    return norm_name.find(marker_a) != std::string::npos ||
           norm_name.find(marker_b) != std::string::npos;
}

int rewire_clip_net_inplace(MNN::NetT* net) {
    if (net == nullptr) return 0;
    std::unordered_set<int32_t> layer10_outputs;
    std::unordered_set<int32_t> layer11_inputs;
    std::unordered_set<int32_t> layer11_outputs;
    std::vector<size_t> layer11_op_indices;

    for (size_t i = 0; i < net->oplists.size(); ++i) {
        const auto& op = net->oplists[i];
        if (!op) continue;
        const std::string norm = normalize_key(op->name);
        if (contains_layer_marker(norm, "layers_10", "layer_10")) {
            for (int32_t idx : op->outputIndexes) layer10_outputs.insert(idx);
        } else if (contains_layer_marker(norm, "layers_11", "layer_11")) {
            layer11_op_indices.push_back(i);
            for (int32_t idx : op->inputIndexes) layer11_inputs.insert(idx);
            for (int32_t idx : op->outputIndexes) layer11_outputs.insert(idx);
        }
    }
    if (layer11_op_indices.empty() || layer10_outputs.empty() || layer11_outputs.empty()) {
        return 0;
    }

    int32_t bridge_src = -1;
    for (int32_t idx : layer10_outputs) {
        if (layer11_inputs.count(idx) > 0u) {
            bridge_src = idx;
            break;
        }
    }
    if (bridge_src < 0) {
        bridge_src = *layer10_outputs.begin();
    }

    int rewired_consumers = 0;
    for (size_t i = 0; i < net->oplists.size(); ++i) {
        auto& op = net->oplists[i];
        if (!op) continue;
        const std::string norm = normalize_key(op->name);
        if (contains_layer_marker(norm, "layers_11", "layer_11")) continue;
        for (int32_t& inp : op->inputIndexes) {
            if (layer11_outputs.count(inp) > 0u) {
                inp = bridge_src;
                ++rewired_consumers;
            }
        }
    }
    if (rewired_consumers == 0) return 0;

    std::unordered_set<size_t> to_remove(layer11_op_indices.begin(), layer11_op_indices.end());
    std::vector<std::unique_ptr<MNN::OpT>> kept;
    kept.reserve(net->oplists.size() - to_remove.size());
    for (size_t i = 0; i < net->oplists.size(); ++i) {
        if (to_remove.count(i) == 0u) {
            kept.push_back(std::move(net->oplists[i]));
        }
    }
    net->oplists = std::move(kept);
    return static_cast<int>(to_remove.size());
}

}  // namespace

uint16_t fp32_to_ieee_fp16(float value) {
    uint32_t bits = 0u;
    std::memcpy(&bits, &value, sizeof(uint32_t));
    const uint32_t sign = (bits >> 16) & 0x8000u;
    const int32_t exp = static_cast<int32_t>((bits >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = bits & 0x007FFFFFu;
    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant = (mant | 0x00800000u) >> (1 - exp);
        return static_cast<uint16_t>(sign | ((mant + 0x1000u) >> 13));
    }
    if (exp >= 31) {
        return static_cast<uint16_t>(sign | 0x7C00u);
    }
    return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | ((mant + 0x1000u) >> 13));
}

bool parse_safetensors_header(
        const std::string& path,
        SafeTensorsFile* out,
        std::string* error) {
    if (out == nullptr) return false;
    *out = SafeTensorsFile{};
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in.is_open()) {
        if (error) *error = "Unable to open SafeTensors file: " + path;
        return false;
    }
    const std::streamoff total_size_off = in.tellg();
    if (total_size_off < 8) {
        if (error) *error = "SafeTensors file shorter than 8-byte header length.";
        return false;
    }
    const uint64_t total_size = static_cast<uint64_t>(total_size_off);
    in.seekg(0, std::ios::beg);
    uint8_t len_buf[8]{};
    in.read(reinterpret_cast<char*>(len_buf), 8);
    uint64_t header_len = 0u;
    for (int i = 0; i < 8; ++i) {
        header_len |= static_cast<uint64_t>(len_buf[i]) << (8 * i);
    }
    if (header_len == 0u || header_len > kMaxSafeTensorsHeaderBytes || 8ULL + header_len > total_size) {
        if (error) *error = "Invalid or truncated SafeTensors JSON header.";
        return false;
    }
    std::string header_str(static_cast<size_t>(header_len), '\0');
    if (!in.read(&header_str[0], static_cast<std::streamsize>(header_len))) {
        if (error) *error = "Failed reading SafeTensors JSON header.";
        return false;
    }
    const nlohmann::json hdr = nlohmann::json::parse(header_str, nullptr, false);
    if (hdr.is_discarded() || !hdr.is_object()) {
        if (error) *error = "Malformed SafeTensors JSON header.";
        return false;
    }
    out->header_bytes = 8ULL + header_len;
    for (auto it = hdr.begin(); it != hdr.end(); ++it) {
        if (it.key() == "__metadata__" || !it.value().is_object()) continue;
        SafeTensorView v;
        v.dtype = it.value().value("dtype", "");
        if (it.value().contains("shape") && it.value()["shape"].is_array()) {
            for (const auto& dim : it.value()["shape"]) {
                v.shape.push_back(dim.get<uint64_t>());
            }
        }
        if (!it.value().contains("data_offsets") || !it.value()["data_offsets"].is_array() ||
            it.value()["data_offsets"].size() != 2u) {
            if (error) *error = "SafeTensors entry missing data_offsets: " + it.key();
            return false;
        }
        v.data_begin = it.value()["data_offsets"][0].get<uint64_t>();
        v.data_end = it.value()["data_offsets"][1].get<uint64_t>();
        if (v.data_end < v.data_begin || out->header_bytes + v.data_end > total_size) {
            if (error) *error = "SafeTensors entry data_offsets out of bounds: " + it.key();
            return false;
        }
        out->tensors.emplace(it.key(), std::move(v));
    }
    return true;
}

bool read_safetensors_f32(
        const std::string& path,
        const SafeTensorView& view,
        std::vector<float>* out,
        std::string* error) {
    if (out == nullptr) return false;
    std::ifstream in(path, std::ios::binary);
    if (!in.is_open()) {
        if (error) *error = "Unable to open SafeTensors file for tensor read.";
        return false;
    }
    const uint64_t bytes = view.data_end - view.data_begin;
    std::vector<uint8_t> raw(static_cast<size_t>(bytes));
    in.seekg(static_cast<std::streamoff>(view.data_begin), std::ios::beg);
    if (bytes > 0u && !in.read(reinterpret_cast<char*>(raw.data()), static_cast<std::streamsize>(bytes))) {
        if (error) *error = "Failed reading SafeTensors tensor bytes.";
        return false;
    }
    const size_t count = product_shape(view.shape);
    out->resize(count);
    if (view.dtype == "F32") {
        if (bytes != count * 4u) {
            if (error) *error = "SafeTensors F32 byte size mismatch.";
            return false;
        }
        std::memcpy(out->data(), raw.data(), bytes);
        return true;
    }
    if (view.dtype == "F16") {
        if (bytes != count * 2u) {
            if (error) *error = "SafeTensors F16 byte size mismatch.";
            return false;
        }
        for (size_t i = 0; i < count; ++i) {
            const uint16_t b = static_cast<uint16_t>(raw[i * 2u]) |
                               (static_cast<uint16_t>(raw[i * 2u + 1u]) << 8);
            (*out)[i] = fp16_to_fp32(b);
        }
        return true;
    }
    if (view.dtype == "BF16") {
        if (bytes != count * 2u) {
            if (error) *error = "SafeTensors BF16 byte size mismatch.";
            return false;
        }
        for (size_t i = 0; i < count; ++i) {
            const uint32_t hi = static_cast<uint32_t>(raw[i * 2u]) |
                                (static_cast<uint32_t>(raw[i * 2u + 1u]) << 8);
            const uint32_t bits = hi << 16;
            std::memcpy(&(*out)[i], &bits, sizeof(float));
        }
        return true;
    }
    if (error) *error = "Unsupported SafeTensors dtype: " + view.dtype;
    return false;
}

void quantize_mnn_int8_asymmetric_blocks(
        const std::vector<float>& weights,
        size_t output_channels,
        size_t block_size,
        std::vector<int8_t>* q_out,
        std::vector<float>* alpha_out) {
    if (q_out == nullptr || alpha_out == nullptr || weights.empty()) return;
    const size_t count = weights.size();
    const size_t oc = std::max<size_t>(1u, output_channels);
    const size_t channel_stride = (count % oc == 0u) ? (count / oc) : count;
    const size_t eff_block = (block_size > 0u && channel_stride % block_size == 0u)
            ? block_size
            : channel_stride;
    const size_t num_blocks = (count + eff_block - 1u) / eff_block;

    q_out->resize(count);
    alpha_out->resize(num_blocks * 2u);
    for (size_t b = 0; b < num_blocks; ++b) {
        const size_t start = b * eff_block;
        const size_t end = std::min(count, start + eff_block);
        float min_v = weights[start];
        float max_v = weights[start];
        for (size_t i = start + 1u; i < end; ++i) {
            min_v = std::min(min_v, weights[i]);
            max_v = std::max(max_v, weights[i]);
        }
        const float scale = std::max((max_v - min_v) / 255.0f, 1e-8f);
        (*alpha_out)[b * 2u + 0u] = min_v;
        (*alpha_out)[b * 2u + 1u] = scale;
        const float inv_scale = 1.0f / scale;
        for (size_t i = start; i < end; ++i) {
            const long q = std::lround((weights[i] - min_v) * inv_scale) - 128L;
            (*q_out)[i] = static_cast<int8_t>(std::clamp(q, -128L, 127L));
        }
    }
}

int rewire_clip_net_bytes_for_clip_skip_2(
        std::vector<uint8_t>* mnn_bytes,
        std::string* error) {
    if (mnn_bytes == nullptr || mnn_bytes->empty()) {
        if (error) *error = "CLIP FlatBuffer input is empty.";
        return -1;
    }
    flatbuffers::Verifier verifier(mnn_bytes->data(), mnn_bytes->size());
    if (!MNN::VerifyNetBuffer(verifier)) {
        if (error) *error = "Template CLIP .mnn failed FlatBuffer verification.";
        return -1;
    }
    std::unique_ptr<MNN::NetT> net = MNN::UnPackNet(mnn_bytes->data());
    if (!net) {
        if (error) *error = "Unable to unpack template CLIP .mnn FlatBuffer.";
        return -1;
    }
    const int pruned = rewire_clip_net_inplace(net.get());
    flatbuffers::FlatBufferBuilder fbb(std::max<size_t>(mnn_bytes->size(), 4096u));
    auto packed = MNN::Net::Pack(fbb, net.get());
    MNN::FinishNetBuffer(fbb, packed);
    mnn_bytes->assign(fbb.GetBufferPointer(), fbb.GetBufferPointer() + fbb.GetSize());
    return pruned;
}

bool rewrite_mnn_graph_with_safetensors(
        const std::string& template_mnn_path,
        const std::string& fused_safetensors_path,
        const std::string& out_mnn_path,
        const std::string& out_weight_path,
        const std::string& component_role,
        int quant_bits,
        int clip_skip,
        size_t* updated_op_count,
        std::string* error) {
    std::vector<uint8_t> mnn_bytes;
    if (!read_file_bytes(template_mnn_path, &mnn_bytes, error)) return false;

    flatbuffers::Verifier verifier(mnn_bytes.data(), mnn_bytes.size());
    if (!MNN::VerifyNetBuffer(verifier)) {
        if (error) *error = "Template .mnn is not a valid MNN FlatBuffer: " + template_mnn_path;
        return false;
    }
    std::unique_ptr<MNN::NetT> net = MNN::UnPackNet(mnn_bytes.data());
    if (!net) {
        if (error) *error = "Failed unpacking MNN FlatBuffer: " + template_mnn_path;
        return false;
    }

    SafeTensorsFile st{};
    if (!parse_safetensors_header(fused_safetensors_path, &st, error)) return false;
    std::unordered_map<std::string, std::string> norm_lookup;
    norm_lookup.reserve(st.tensors.size());
    for (const auto& kv : st.tensors) {
        norm_lookup[strip_prefix_tokens(normalize_key(kv.first))] = kv.first;
    }

    if (component_role == "clip" && clip_skip == 2) {
        rewire_clip_net_inplace(net.get());
    }

    std::ofstream weight_stream(out_weight_path, std::ios::binary | std::ios::trunc);
    if (!weight_stream.is_open()) {
        if (error) *error = "Failed creating external .mnn.weight stream: " + out_weight_path;
        return false;
    }
    int64_t weight_offset = 0;
    size_t updated = 0u;

    auto read_view = [&](const SafeTensorView* view, std::vector<float>* dst) -> bool {
        if (view == nullptr) return false;
        SafeTensorView abs_view = *view;
        abs_view.data_begin += st.header_bytes;
        abs_view.data_end += st.header_bytes;
        return read_safetensors_f32(fused_safetensors_path, abs_view, dst, error);
    };

    for (auto& op : net->oplists) {
        if (!op) continue;
        if (op->type == MNN::OpType_Convolution || op->type == MNN::OpType_ConvolutionDepthwise) {
            auto* conv = op->main.AsConvolution2D();
            if (conv == nullptr || !conv->common) continue;
            const size_t oc = static_cast<size_t>(std::max(0, conv->common->outputCount));
            const size_t ic = static_cast<size_t>(std::max(0, conv->common->inputCount));
            const size_t kx = static_cast<size_t>(std::max(1, conv->common->kernelX));
            const size_t ky = static_cast<size_t>(std::max(1, conv->common->kernelY));
            const size_t expected_w = oc * ic * kx * ky;
            const SafeTensorView* w_view = find_tensor_for_op(st, norm_lookup, op->name, "weight", expected_w);
            if (w_view == nullptr) continue;

            std::vector<float> w_vals;
            if (!read_view(w_view, &w_vals)) return false;

            std::vector<float> b_vals;
            if (const SafeTensorView* b_view = find_tensor_for_op(st, norm_lookup, op->name, "bias", oc)) {
                if (!read_view(b_view, &b_vals)) return false;
            } else if (!conv->bias.empty()) {
                b_vals = conv->bias;
            }

            if (!conv->quanParameter) {
                conv->quanParameter.reset(new MNN::IDSTQuanT);
            }
            conv->weight.clear();
            conv->bias.clear();
            conv->quanParameter->buffer.clear();
            conv->quanParameter->alpha.clear();
            conv->quanParameter->alphaFp16.clear();
            conv->quanParameter->weightSize = static_cast<uint32_t>(w_vals.size());

            int64_t w_bytes = 0;
            int64_t a_bytes = 0;
            const int64_t b_bytes = static_cast<int64_t>(b_vals.size() * sizeof(float));

            if (quant_bits == 16) {
                conv->quanParameter->type = 3;
                std::vector<uint16_t> fp16_w(w_vals.size());
                for (size_t i = 0; i < w_vals.size(); ++i) {
                    fp16_w[i] = fp32_to_ieee_fp16(w_vals[i]);
                }
                w_bytes = static_cast<int64_t>(fp16_w.size() * sizeof(uint16_t));
                weight_stream.write(reinterpret_cast<const char*>(fp16_w.data()), w_bytes);
            } else {
                conv->quanParameter->type = 4;
                conv->quanParameter->readType = 1;
                conv->quanParameter->aMin = -128;
                conv->quanParameter->aMaxOrBits = 127;
                conv->quanParameter->scaleStorage = MNN::ScaleStorageType_FP32;
                std::vector<int8_t> q_w;
                std::vector<float> alpha;
                quantize_mnn_int8_asymmetric_blocks(w_vals, oc, kDefaultMnnQuantBlockSize, &q_w, &alpha);
                w_bytes = static_cast<int64_t>(q_w.size());
                a_bytes = static_cast<int64_t>(alpha.size() * sizeof(float));
                weight_stream.write(reinterpret_cast<const char*>(q_w.data()), w_bytes);
                if (a_bytes > 0) {
                    weight_stream.write(reinterpret_cast<const char*>(alpha.data()), a_bytes);
                }
            }
            if (b_bytes > 0) {
                weight_stream.write(reinterpret_cast<const char*>(b_vals.data()), b_bytes);
            }
            conv->external = {weight_offset, w_bytes, a_bytes, b_bytes};
            op->externalPath.clear();
            weight_offset += w_bytes + a_bytes + b_bytes;
            ++updated;
        } else if (op->type == MNN::OpType_InnerProduct) {
            auto* ip = op->main.AsInnerProduct();
            if (ip == nullptr) continue;
            const SafeTensorView* w_view = find_tensor_for_op(
                st, norm_lookup, op->name, "weight", static_cast<size_t>(std::max(0, ip->weightSize)));
            if (w_view == nullptr) continue;
            std::vector<float> w_vals;
            if (!read_view(w_view, &w_vals)) return false;
            ip->weight = std::move(w_vals);
            ip->weightSize = static_cast<int32_t>(ip->weight.size());
            ip->quanParameter.reset();
            if (const SafeTensorView* b_view = find_tensor_for_op(
                    st, norm_lookup, op->name, "bias", static_cast<size_t>(std::max(0, ip->outputCount)))) {
                if (!read_view(b_view, &ip->bias)) return false;
            }
            ++updated;
        } else if (op->type == MNN::OpType_LayerNorm) {
            auto* ln = op->main.AsLayerNorm();
            if (ln == nullptr) continue;
            bool touched = false;
            if (const SafeTensorView* g_view = find_tensor_for_op(st, norm_lookup, op->name, "weight", ln->gamma.size())) {
                if (!read_view(g_view, &ln->gamma)) return false;
                touched = true;
            }
            if (const SafeTensorView* b_view = find_tensor_for_op(st, norm_lookup, op->name, "bias", ln->beta.size())) {
                if (!read_view(b_view, &ln->beta)) return false;
                touched = true;
            }
            if (touched) {
                ln->external.clear();
                ++updated;
            }
        } else if (op->type == MNN::OpType_Scale) {
            auto* sc = op->main.AsScale();
            if (sc == nullptr) continue;
            bool touched = false;
            if (const SafeTensorView* g_view = find_tensor_for_op(st, norm_lookup, op->name, "weight", sc->scaleData.size())) {
                if (!read_view(g_view, &sc->scaleData)) return false;
                touched = true;
            }
            if (const SafeTensorView* b_view = find_tensor_for_op(st, norm_lookup, op->name, "bias", sc->biasData.size())) {
                if (!read_view(b_view, &sc->biasData)) return false;
                touched = true;
            }
            if (touched) ++updated;
        } else if (op->type == MNN::OpType_Const) {
            auto* blob = op->main.AsBlob();
            if (blob == nullptr || blob->dataType != MNN::DataType_DT_FLOAT || blob->float32s.empty()) continue;
            if (const SafeTensorView* c_view = find_tensor_for_op(st, norm_lookup, op->name, "weight", blob->float32s.size())) {
                if (!read_view(c_view, &blob->float32s)) return false;
                ++updated;
            }
        }
    }
    weight_stream.flush();
    if (!weight_stream.good()) {
        if (error) *error = "I/O error writing external .mnn.weight stream: " + out_weight_path;
        return false;
    }
    weight_stream.close();

    flatbuffers::FlatBufferBuilder fbb(std::max<size_t>(mnn_bytes.size(), 65536u));
    auto packed = MNN::Net::Pack(fbb, net.get());
    MNN::FinishNetBuffer(fbb, packed);
    if (!write_file_bytes(out_mnn_path, fbb.GetBufferPointer(), fbb.GetSize(), error)) {
        return false;
    }

#if MCA_CONVERTER_CAN_VERIFY_MNN
    std::unique_ptr<MNN::Interpreter> interp(MNN::Interpreter::createFromFile(out_mnn_path.c_str()));
    if (!interp) {
        if (error) *error = "MNN::Interpreter rejected generated graph: " + out_mnn_path;
        return false;
    }
    interp->setExternalFile(out_weight_path.c_str());
#endif

    if (updated_op_count != nullptr) *updated_op_count = updated;
    return true;
}

std::string convert_safetensors_to_mnn_bundle_json(const std::string& request_json) {
    const nlohmann::json req = nlohmann::json::parse(request_json, nullptr, false);
    if (req.is_discarded() || !req.is_object()) {
        return nlohmann::json({{"ok", false}, {"error", "Invalid SafeTensors converter request JSON."}}).dump();
    }
    const std::string fused_path = req.value("fusedSafeTensorsPath", "");
    const std::string template_dir = req.value("templateBundleDir", "");
    const std::string output_dir = req.value("outputDir", "");
    const int quant_bits = req.value("quantBits", 8) == 16 ? 16 : 8;
    const int clip_skip = req.value("clipSkip", 1) == 2 ? 2 : 1;

    if (fused_path.empty() || template_dir.empty() || output_dir.empty()) {
        return nlohmann::json({{"ok", false}, {"error", "fusedSafeTensorsPath, templateBundleDir, and outputDir are required."}}).dump();
    }

    SafeTensorsFile st{};
    std::string error;
    if (!parse_safetensors_header(fused_path, &st, &error)) {
        return nlohmann::json({{"ok", false}, {"error", error}}).dump();
    }

    struct ComponentTarget {
        const char* role;
        std::initializer_list<const char*> names;
    };
    const ComponentTarget targets[] = {
        {"unet", {"unet.mnn"}},
        {"clip", {"clip_v2.mnn", "clip.mnn", "text_encoder.mnn"}},
        {"clip2", {"clip_2.mnn"}},
        {"vae", {"vae_decoder.mnn", "vae.mnn"}},
        {"vae_encoder", {"vae_encoder.mnn"}}
    };

    size_t total_updated_ops = 0u;
    std::vector<std::string> written_files;
    for (const auto& t : targets) {
        for (const char* name : t.names) {
            const std::string tpl_mnn = join_path(template_dir, name);
            if (!file_exists(tpl_mnn)) continue;
            const std::string out_mnn = join_path(output_dir, name);
            const std::string out_weight = out_mnn + ".weight";
            size_t op_count = 0u;
            if (!rewrite_mnn_graph_with_safetensors(
                    tpl_mnn, fused_path, out_mnn, out_weight, t.role,
                    quant_bits, clip_skip, &op_count, &error)) {
                return nlohmann::json({{"ok", false}, {"error", error}}).dump();
            }
            total_updated_ops += op_count;
            written_files.push_back(name);
            written_files.push_back(std::string(name) + ".weight");
            break;
        }
    }

    if (written_files.empty()) {
        return nlohmann::json({{"ok", false}, {"error", "No valid .mnn graph templates found in templateBundleDir."}}).dump();
    }

    // Export CLIP embedding tables (`token_emb.bin`, `pos_emb.bin`, `_2` for SDXL) when present.
    auto export_emb_bin = [&](const SafeTensorView* view, const char* filename) -> bool {
        if (view == nullptr) return true;
        SafeTensorView abs_view = *view;
        abs_view.data_begin += st.header_bytes;
        abs_view.data_end += st.header_bytes;
        std::vector<float> vals;
        if (!read_safetensors_f32(fused_path, abs_view, &vals, &error)) return false;
        const std::string dst = join_path(output_dir, filename);
        if (!write_file_bytes(dst, reinterpret_cast<const uint8_t*>(vals.data()),
                              vals.size() * sizeof(float), &error)) {
            return false;
        }
        written_files.push_back(filename);
        return true;
    };

    const auto* tok1 = find_tensor_by_candidates(st, {
        "cond_stage_model.transformer.text_model.embeddings.token_embedding.weight",
        "conditioner.embedders.0.transformer.text_model.embeddings.token_embedding.weight",
        "text_encoder.text_model.embeddings.token_embedding.weight"
    });
    const auto* pos1 = find_tensor_by_candidates(st, {
        "cond_stage_model.transformer.text_model.embeddings.position_embedding.weight",
        "conditioner.embedders.0.transformer.text_model.embeddings.position_embedding.weight",
        "text_encoder.text_model.embeddings.position_embedding.weight"
    });
    const auto* tok2 = find_tensor_by_candidates(st, {
        "conditioner.embedders.1.model.token_embedding.weight",
        "text_encoder_2.text_model.embeddings.token_embedding.weight"
    });
    const auto* pos2 = find_tensor_by_candidates(st, {
        "conditioner.embedders.1.model.positional_embedding",
        "text_encoder_2.text_model.embeddings.position_embedding.weight"
    });

    if (!export_emb_bin(tok1, "token_emb.bin") ||
        !export_emb_bin(pos1, "pos_emb.bin") ||
        !export_emb_bin(tok2, "token_emb_2.bin") ||
        !export_emb_bin(pos2, "pos_emb_2.bin")) {
        return nlohmann::json({{"ok", false}, {"error", error}}).dump();
    }

    return nlohmann::json({
        {"ok", true},
        {"updatedOps", total_updated_ops},
        {"quantBits", quant_bits},
        {"clipSkip", clip_skip},
        {"files", written_files}
    }).dump();
}

}  // namespace mca::mnn
