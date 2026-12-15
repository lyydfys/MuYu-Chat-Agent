#include "mca/qnn/qnn_anima_pipeline.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <random>
#include <string>
#include <vector>

#include "diffusion_scheduler.hpp"
#include "mca/qnn/qnn_anima_text_encoder.hpp"
#include "mca/qnn/qnn_bundle_files.hpp"
#include "mca/qnn/qnn_capability_probe.hpp"
#include "mca/qnn/qnn_conditioning_pipeline.hpp"
#include "mca/qnn/qnn_contract_parser.hpp"
#include "mca/qnn/qnn_executable_graph.hpp"
#include "mca/qnn/qnn_image_writer.hpp"
#include "mca/qnn/qnn_inpaint_blend.hpp"
#include "mca/qnn/qnn_preview_manager.hpp"
#include "mca/qnn/qnn_tensor_quantizer.hpp"
#include "qnn_image_pixel_range.hpp"

#if __has_include(<nlohmann/json.hpp>)
#include <nlohmann/json.hpp>
#elif __has_include("nlohmann/json.hpp")
#include "nlohmann/json.hpp"
#else
#include "../../../../../third_party/llama.cpp/vendor/nlohmann/json.hpp"
#endif

namespace mca::qnn {

namespace {

constexpr uint64_t kAnimaDefaultSpillFillBytes = 601096192ULL;

std::string find_bundle_artifact(const std::string& bundle_root, const std::string& filename) {
    const std::string direct = join_path(bundle_root, filename);
    if (exists_file(direct)) return direct;
    const auto files = list_files_recursive(bundle_root);
    return qnn_nonempty_bundle_file_named(files, filename);
}

std::string anima_error_json(const std::string& stage, const std::string& message) {
    return nlohmann::json({
        {"ok", false},
        {"backend", "qnn_htp"},
        {"family", "ANIMA"},
        {"executionStage", stage},
        {"message", message}
    }).dump();
}

std::vector<int32_t> json_int32_array(const nlohmann::json& obj, const char* key) {
    std::vector<int32_t> out;
    auto it = obj.find(key);
    if (it == obj.end() || !it->is_array()) return out;
    out.reserve(it->size());
    for (const auto& entry : *it) {
        if (entry.is_number_integer()) {
            out.push_back(entry.get<int32_t>());
        }
    }
    return out;
}

std::vector<float> json_float_array(const nlohmann::json& obj, const char* key) {
    std::vector<float> out;
    auto it = obj.find(key);
    if (it == obj.end() || !it->is_array()) return out;
    out.reserve(it->size());
    for (const auto& entry : *it) {
        if (entry.is_number()) {
            out.push_back(entry.get<float>());
        }
    }
    return out;
}

AnimaDualTokenBranch extract_branch_tokens(const nlohmann::json& params, bool negative) {
    AnimaDualTokenBranch b;
    b.qwen_ids = json_int32_array(params, negative ? "animaQwenIdsNeg" : "animaQwenIds");
    b.qwen_weights = json_float_array(params, negative ? "animaQwenWeightsNeg" : "animaQwenWeights");
    b.qwen_mask = json_float_array(params, negative ? "animaQwenMaskNeg" : "animaQwenMask");
    b.t5_ids = json_int32_array(params, negative ? "animaT5IdsNeg" : "animaT5Ids");
    b.t5_weights = json_float_array(params, negative ? "animaT5WeightsNeg" : "animaT5Weights");
    b.t5_mask = json_float_array(params, negative ? "animaT5MaskNeg" : "animaT5Mask");
    return b;
}

bool valid_dual_branch(const AnimaDualTokenBranch& b) {
    return !b.qwen_ids.empty() && b.qwen_ids.size() == b.qwen_mask.size() &&
           !b.t5_ids.empty() && b.t5_ids.size() == b.t5_mask.size();
}

void copy_if_present(const nlohmann::json& src, nlohmann::json& dst, const char* key) {
    auto it = src.find(key);
    if (it != src.end()) {
        dst[key] = *it;
    }
}

std::vector<float> nchw_to_nhwc_rgb(const std::vector<float>& nchw, int width, int height) {
    const size_t spatial = static_cast<size_t>(width) * static_cast<size_t>(height);
    std::vector<float> nhwc(spatial * 3u);
    for (size_t i = 0; i < spatial; ++i) {
        nhwc[i * 3u + 0u] = nchw[0u * spatial + i];
        nhwc[i * 3u + 1u] = nchw[1u * spatial + i];
        nhwc[i * 3u + 2u] = nchw[2u * spatial + i];
    }
    return nhwc;
}

}  // namespace

bool is_qnn_anima_bundle(const std::string& bundle_root) {
    if (bundle_root.empty()) return false;
    const std::string part1 = find_bundle_artifact(bundle_root, "unet_part1.bin");
    const std::string part2 = find_bundle_artifact(bundle_root, "unet_part2.bin");
    const std::string vae = !find_bundle_artifact(bundle_root, "vae_decoder.bin").empty()
            ? find_bundle_artifact(bundle_root, "vae_decoder.bin")
            : find_bundle_artifact(bundle_root, "vae.bin");
    return !part1.empty() && !part2.empty() && !vae.empty();
}

#if MCA_QNN_SYSTEM_LOADER_HAS_SDK

std::string qnn_anima_generate_json(
        const std::string& bundle_root,
        const std::string& runtime_dirs_json,
        const std::string& params_json,
        const std::string& embeddings_path,
        const std::string& output_path) {
    const auto started = std::chrono::steady_clock::now();
    const nlohmann::json params = nlohmann::json::parse(params_json, nullptr, false);
    if (params.is_discarded() || !params.is_object()) {
        return anima_error_json("params_invalid", "Anima paramsJson must be a valid JSON object.");
    }

    const std::string part1_path = find_bundle_artifact(bundle_root, "unet_part1.bin");
    const std::string part2_path = find_bundle_artifact(bundle_root, "unet_part2.bin");
    std::string vae_path = find_bundle_artifact(bundle_root, "vae_decoder.bin");
    if (vae_path.empty()) vae_path = find_bundle_artifact(bundle_root, "vae.bin");
    if (part1_path.empty() || part2_path.empty() || vae_path.empty()) {
        return anima_error_json(
                "anima_artifacts_missing",
                "QNN Anima bundle requires unet_part1.bin, unet_part2.bin, and vae_decoder.bin.");
    }

    const int width = params.value("width", kAnimaDefaultSize);
    const int height = params.value("height", kAnimaDefaultSize);
    if (width <= 0 || height <= 0 || (width % kAnimaLatentDownsample) != 0 ||
        (height % kAnimaLatentDownsample) != 0) {
        return anima_error_json("dimensions_invalid", "Anima width and height must be positive multiples of 8.");
    }
    const int steps = std::clamp(params.value("steps", 20), 1, 100);
    const double cfg_scale = params.value("cfgScale", 4.5);
    const bool use_cfg = params.value("useCfg", cfg_scale > 1.0);
    const int64_t seed = params.value("seed", static_cast<int64_t>(42));
    const float flow_shift = static_cast<float>(params.value("flowShift", 3.0));
    const std::string sample_method = params.value("sampleMethod", "flow_match");
    const float eta = (normalized_contract_enum(sample_method) == "euler") ? 0.0f : 1.0f;
    const std::string progress_journal = params.value("progressJournalPath", "");
    const bool force_sequential = params.value("sequential12gb", false) ||
            params.value("sequentialSwap", false);
    const std::string cond_format = normalized_contract_enum(params.value("conditioningFormat", ""));
    const std::string task_mode = normalized_contract_enum(params.value("taskMode", "text_to_image"));
    const double strength = params.value("strength", 1.0);

    uint64_t spill_fill_bytes = 0ULL;
    if (params.contains("spillFillBufferBytes") && params["spillFillBufferBytes"].is_number_integer()) {
        spill_fill_bytes = static_cast<uint64_t>(std::max<long long>(0LL, params.value("spillFillBufferBytes", 0LL)));
    } else if (!force_sequential) {
        spill_fill_bytes = kAnimaDefaultSpillFillBytes;
    }

    if (::mca::qnn::g_qnn_runtime_poisoned.load()) {
        return anima_error_json("runtime_resource_release_failed", "QNN worker rejected reuse after resource release failure.");
    }
    const RuntimeProbe runtime = inspect_runtime_internal(
            parse_json_string_array(runtime_dirs_json),
            true,
            false,
            &::mca::qnn::g_qnn_runtime_poisoned);
    if (!runtime.loadable || !runtime.qnn_system_interface_present) {
        return anima_error_json(
                "runtime_unavailable",
                runtime.message.empty() ? "QNN runtime is unavailable." : runtime.message);
    }

    mca::diffusion::DiffusionScheduler scheduler(
            mca::diffusion::DiffusionSchedulerConfig::anima_flow_match(flow_shift, eta));
    std::string sched_error;
    if (!scheduler.set_timesteps(steps, &sched_error)) {
        return anima_error_json("scheduler_invalid", sched_error);
    }

    const bool has_img2img_request = (task_mode == "img2img" || task_mode == "inpaint");
    const std::string input_tensor_path = params.value("inputImageTensorPath", "");
    const std::string expected_input_tensor_sha = normalized_contract_enum(params.value("inputImageTensorSha256", ""));
    const std::string full_mask_tensor_path = params.value("maskImageFullTensorPath", "");
    const std::string expected_full_mask_sha = normalized_contract_enum(params.value("maskImageFullTensorSha256", ""));
    const std::string vae_encoder_path = find_bundle_artifact(bundle_root, "vae_encoder.bin");

    mca::diffusion::Img2ImgTailSchedule img2img_sched{};
    img2img_sched.begin_index = 0u;
    img2img_sched.effective_step_count = scheduler.timesteps().size();
    img2img_sched.strength = 1.0f;

    std::vector<float> source_nchw;
    std::vector<float> full_mask_values;
    std::string io_error;
    if (has_img2img_request && !input_tensor_path.empty()) {
        std::string actual_tensor_sha;
        if (!read_float_binary_file(input_tensor_path, &source_nchw, &io_error, &actual_tensor_sha)) {
            return anima_error_json("input_tensor_read_failed", io_error);
        }
        if (!expected_input_tensor_sha.empty() && actual_tensor_sha != expected_input_tensor_sha) {
            return anima_error_json("input_tensor_identity_mismatch", "Input tensor SHA-256 differs from contract.");
        }
        const size_t expected_rgb_elems = static_cast<size_t>(width) * static_cast<size_t>(height) * 3u;
        if (source_nchw.size() != expected_rgb_elems) {
            return anima_error_json("input_tensor_shape_mismatch", "Anima input RGB tensor shape mismatches requested width/height.");
        }
        if (task_mode == "inpaint" && !full_mask_tensor_path.empty()) {
            std::string actual_mask_sha;
            if (!read_float_binary_file(full_mask_tensor_path, &full_mask_values, &io_error, &actual_mask_sha)) {
                return anima_error_json("inpaint_mask_read_failed", io_error);
            }
            if (!expected_full_mask_sha.empty() && actual_mask_sha != expected_full_mask_sha) {
                return anima_error_json("inpaint_mask_identity_mismatch", "Full inpaint mask SHA-256 differs from contract.");
            }
            if (full_mask_values.size() != static_cast<size_t>(width) * static_cast<size_t>(height)) {
                return anima_error_json("inpaint_mask_shape_mismatch", "Full inpaint mask shape mismatches width/height.");
            }
        }
        if (!mca::diffusion::resolve_img2img_tail_schedule(steps, strength, &img2img_sched, &sched_error) ||
            !scheduler.set_begin_index(img2img_sched.begin_index, &sched_error)) {
            return anima_error_json("scheduler_invalid", sched_error);
        }
    }

    QnnImageGenerationScope generation(steps, progress_journal);
    if (!generation.active()) {
        return anima_error_json("generation_busy", "Another QNN image generation is active.");
    }
    std::unique_lock<std::timed_mutex> execution_lock(
            ::mca::qnn::g_qnn_context_execution_mutex, std::defer_lock);
    while (!execution_lock.try_lock_for(std::chrono::milliseconds(50))) {
        if (generation.cancelled()) {
            return nlohmann::json({{"ok", false}, {"cancelled", true}, {"message", "Anima generation cancelled."}}).dump();
        }
    }

    QnnCoherentRuntimeSession session;
    if (!session.open(runtime, vae_path, &generation)) {
        return anima_error_json("session_open_failed", session.message);
    }
    if (spill_fill_bytes > 0) {
        session.enable_spill_fill_sharing(spill_fill_bytes);
    }

    // Step 1: Text conditioning (PromptCache -> 4-input clip.bin -> 1-input fallback -> .f32 blob).
    AnimaConditioningRequest cond_req{};
    cond_req.bundle_root = bundle_root;
    cond_req.clip_path = find_bundle_artifact(bundle_root, "clip.bin");
    if (cond_req.clip_path.empty()) cond_req.clip_path = find_bundle_artifact(bundle_root, "text_encoder.bin");
    cond_req.embeddings_path = embeddings_path;
    cond_req.cond_format = cond_format;
    cond_req.use_cfg = use_cfg;
    cond_req.pos_branch = extract_branch_tokens(params, false);
    if (use_cfg) {
        cond_req.neg_branch = extract_branch_tokens(params, true);
    }
    cond_req.has_dual_tokens = valid_dual_branch(cond_req.pos_branch) &&
            (!use_cfg || valid_dual_branch(cond_req.neg_branch));
    cond_req.legacy_token_ids = json_int32_array(params, "tokenIds");

    AnimaConditioningResult cond_res{};
    std::string cond_stage;
    std::string cond_error;
    if (!encode_anima_clip_conditioning(&session, runtime, cond_req, &cond_res, &cond_stage, &cond_error)) {
        if (spill_fill_bytes > 0) {
            // Low-RAM recovery: reset session without spill-fill and retry conditioning in sequential mode.
            session.close_checked(&io_error);
            spill_fill_bytes = 0ULL;
            if (!session.open(runtime, vae_path, &generation) ||
                !encode_anima_clip_conditioning(&session, runtime, cond_req, &cond_res, &cond_stage, &cond_error)) {
                session.close_checked(&io_error);
                return anima_error_json(cond_stage.empty() ? "clip_execute_failed" : cond_stage, cond_error);
            }
        } else {
            session.close_checked(&io_error);
            return anima_error_json(cond_stage.empty() ? "clip_execute_failed" : cond_stage, cond_error);
        }
    }

    const size_t latent_h = static_cast<size_t>(height / kAnimaLatentDownsample);
    const size_t latent_w = static_cast<size_t>(width / kAnimaLatentDownsample);
    const size_t spatial = latent_h * latent_w;
    const size_t latent_elements = static_cast<size_t>(kAnimaLatentChannels) * spatial;

    // Step 2: Prepare initial latents (txt2img Gaussian noise or vae_encoder.bin + FlowMatch add_noise).
    std::mt19937_64 rng(static_cast<uint64_t>(seed));
    std::normal_distribution<float> normal(0.0f, 1.0f);
    std::vector<float> noise(latent_elements);
    for (float& v : noise) v = normal(rng);

    std::vector<float> latents = noise;
    bool vae_encoder_executed = false;
    std::string encoder_sha256;
    if (has_img2img_request && !source_nchw.empty() && !vae_encoder_path.empty()) {
        if (!qnn_file_sha256(vae_encoder_path, &encoder_sha256, &io_error)) {
            encoder_sha256.clear();
        }
        QnnExecutableGraph vae_encoder;
        if (!vae_encoder.load_in_session(&session, runtime, vae_encoder_path, "", false)) {
            if (spill_fill_bytes > 0) {
                session.close_checked(&io_error);
                spill_fill_bytes = 0ULL;
                if (!session.open(runtime, vae_path, &generation) ||
                    !vae_encoder.load_in_session(&session, runtime, vae_encoder_path, "", false)) {
                    vae_encoder.close();
                    session.close_checked(&io_error);
                    return anima_error_json("vae_encoder_load_failed", vae_encoder.message);
                }
            } else {
                vae_encoder.close();
                session.close_checked(&io_error);
                return anima_error_json("vae_encoder_load_failed", vae_encoder.message);
            }
        }
        if (vae_encoder.inputs.empty() || vae_encoder.outputs.empty()) {
            vae_encoder.close();
            session.close_checked(&io_error);
            return anima_error_json("vae_encoder_layout_invalid", "Anima vae_encoder.bin requires 1 input and 1 output.");
        }
        const auto& enc_in_dims = vae_encoder.inputs[0].dimensions;
        const bool is_nhwc_input = enc_in_dims.size() == 4u && enc_in_dims[3] == 3u && enc_in_dims[1] != 3u;
        const std::vector<float> enc_buf = is_nhwc_input ? nchw_to_nhwc_rgb(source_nchw, width, height) : source_nchw;
        long long enc_ms = 0;
        std::vector<float> encoded_latents;
        std::string enc_error;
        if (!qnn_write_float_tensor(&vae_encoder.inputs[0], enc_buf.data(), enc_buf.size(), &enc_error) ||
            !vae_encoder.execute(&enc_ms, &enc_error) ||
            !qnn_read_float_tensor(vae_encoder.outputs[0], &encoded_latents, &enc_error)) {
            vae_encoder.close();
            session.close_checked(&io_error);
            return anima_error_json("vae_encoder_execute_failed", enc_error);
        }
        vae_encoder.close();
        if (encoded_latents.size() != latent_elements) {
            session.close_checked(&io_error);
            return anima_error_json("vae_encoder_output_invalid", "Anima vae_encoder.bin output tensor size mismatch.");
        }
        apply_wan21_channel_affine(encoded_latents, spatial, /*invert=*/true);
        if (!scheduler.add_noise(encoded_latents, noise, img2img_sched.begin_index, &latents, &sched_error)) {
            session.close_checked(&io_error);
            return anima_error_json("scheduler_add_noise_failed", sched_error);
        }
        vae_encoder_executed = true;
    }

    // Step 3: Load split-DiT graphs (prefer resident graphs + SpillFill; fallback cleanly to sequential swap).
    QnnExecutableGraph vae_decoder;
    QnnExecutableGraph unet_part1;
    QnnExecutableGraph unet_part2;
    bool sequential_swap = force_sequential;
    std::string primary_graph_name = "unet_part1";

    if (!sequential_swap) {
        if (!vae_decoder.load_in_session(&session, runtime, vae_path, "", true)) {
            sequential_swap = true;
        } else if (!unet_part1.load_in_session(&session, runtime, part1_path, "", false)) {
            vae_decoder.close();
            sequential_swap = true;
        } else if (!unet_part2.load_in_session(&session, runtime, part2_path, "", false)) {
            unet_part1.close();
            vae_decoder.close();
            sequential_swap = true;
        } else if (unet_part1.inputs.size() < 3u || unet_part1.outputs.size() < 2u ||
                   unet_part2.inputs.size() < 4u || unet_part2.outputs.empty()) {
            unet_part2.close();
            unet_part1.close();
            vae_decoder.close();
            session.close_checked(&io_error);
            return anima_error_json(
                    "anima_graph_layout_invalid",
                    "Anima split-DiT expects unet_part1(3->2) and unet_part2(4->1) tensors.");
        } else {
            primary_graph_name = unet_part1.graph_name;
        }
        if (sequential_swap) {
            std::string reset_err;
            session.close_checked(&reset_err);
            // Fall back to sequential swap and clear spill-fill so 12GB devices cannot OOM during reopening.
            spill_fill_bytes = 0ULL;
            if (!session.open(runtime, vae_path, &generation)) {
                return anima_error_json("session_open_failed", session.message);
            }
        }
    }

    const size_t single_cond_elements = use_cfg
            ? cond_res.conditioning_blob.size() / 2u
            : cond_res.conditioning_blob.size();
    const float* neg_cond = use_cfg ? cond_res.conditioning_blob.data() : nullptr;
    const float* pos_cond = use_cfg
            ? (cond_res.conditioning_blob.data() + single_cond_elements)
            : cond_res.conditioning_blob.data();

    std::vector<float> p1_hidden;
    std::vector<float> p1_emb;
    std::vector<float> p1_hidden_alt;
    std::vector<float> p1_emb_alt;
    std::vector<float> vel_pos;
    std::vector<float> vel_neg;
    std::string exec_error;
    size_t unet_exec_count = 0;

    auto run_part1 = [&](size_t current_step_idx, const float* cond_ptr,
                         std::vector<float>* hidden_out, std::vector<float>* emb_out) -> bool {
        long long step_ms = 0;
        const float sigma_t = static_cast<float>(scheduler.timesteps()[current_step_idx]);
        return qnn_write_float_tensor(&unet_part1.inputs[0], latents.data(), latents.size(), &exec_error) &&
                qnn_write_timestep_tensor(&unet_part1.inputs[1], sigma_t, &exec_error) &&
                qnn_write_float_tensor(&unet_part1.inputs[2], cond_ptr, single_cond_elements, &exec_error) &&
                unet_part1.execute(&step_ms, &exec_error) &&
                qnn_read_float_tensor(unet_part1.outputs[0], hidden_out, &exec_error) &&
                qnn_read_float_tensor(unet_part1.outputs[1], emb_out, &exec_error);
    };
    auto run_part2 = [&](size_t current_step_idx, const float* cond_ptr,
                         const std::vector<float>& hidden_in, const std::vector<float>& emb_in,
                         std::vector<float>* vel_out) -> bool {
        long long step_ms = 0;
        const float sigma_t = static_cast<float>(scheduler.timesteps()[current_step_idx]);
        return qnn_write_float_tensor(&unet_part2.inputs[0], hidden_in.data(), hidden_in.size(), &exec_error) &&
                qnn_write_timestep_tensor(&unet_part2.inputs[1], sigma_t, &exec_error) &&
                qnn_write_float_tensor(&unet_part2.inputs[2], emb_in.data(), emb_in.size(), &exec_error) &&
                qnn_write_float_tensor(&unet_part2.inputs[3], cond_ptr, single_cond_elements, &exec_error) &&
                unet_part2.execute(&step_ms, &exec_error) &&
                qnn_read_float_tensor(unet_part2.outputs[0], vel_out, &exec_error);
    };

    generation.set_phase(kQnnImageSampling);
    for (size_t step_idx = img2img_sched.begin_index; step_idx < scheduler.timesteps().size(); ++step_idx) {
        if (generation.cancelled()) {
            unet_part2.close();
            unet_part1.close();
            vae_decoder.close();
            session.close_checked(&io_error);
            return nlohmann::json({{"ok", false}, {"cancelled", true}, {"message", "Anima generation cancelled."}}).dump();
        }
        std::vector<float> model_output(latent_elements);
        if (sequential_swap) {
            if (!unet_part1.load_in_session(&session, runtime, part1_path, "", false)) {
                session.close_checked(&io_error);
                return anima_error_json("unet_part1_load_failed", unet_part1.message);
            }
            if (unet_part1.inputs.size() < 3u || unet_part1.outputs.size() < 2u) {
                unet_part1.close();
                session.close_checked(&io_error);
                return anima_error_json("anima_graph_layout_invalid", "unet_part1 expects >=3 inputs and >=2 outputs.");
            }
            primary_graph_name = unet_part1.graph_name;
            bool p1_ok = use_cfg
                    ? (run_part1(step_idx, neg_cond, &p1_hidden_alt, &p1_emb_alt) &&
                       run_part1(step_idx, pos_cond, &p1_hidden, &p1_emb))
                    : run_part1(step_idx, pos_cond, &p1_hidden, &p1_emb);
            unet_part1.close();
            if (!p1_ok) {
                session.close_checked(&io_error);
                return anima_error_json("unet_execute_failed", exec_error);
            }
            if (!unet_part2.load_in_session(&session, runtime, part2_path, "", false)) {
                session.close_checked(&io_error);
                return anima_error_json("unet_part2_load_failed", unet_part2.message);
            }
            if (unet_part2.inputs.size() < 4u || unet_part2.outputs.empty()) {
                unet_part2.close();
                session.close_checked(&io_error);
                return anima_error_json("anima_graph_layout_invalid", "unet_part2 expects >=4 inputs and >=1 output.");
            }
            bool p2_ok = false;
            if (use_cfg) {
                p2_ok = run_part2(step_idx, neg_cond, p1_hidden_alt, p1_emb_alt, &vel_neg) &&
                        run_part2(step_idx, pos_cond, p1_hidden, p1_emb, &vel_pos);
                if (p2_ok) {
                    unet_exec_count += 2u;
                    for (size_t i = 0; i < latent_elements; ++i) {
                        model_output[i] = vel_neg[i] + static_cast<float>(cfg_scale) * (vel_pos[i] - vel_neg[i]);
                    }
                }
            } else {
                p2_ok = run_part2(step_idx, pos_cond, p1_hidden, p1_emb, &model_output);
                if (p2_ok) ++unet_exec_count;
            }
            unet_part2.close();
            if (!p2_ok) {
                session.close_checked(&io_error);
                return anima_error_json("unet_execute_failed", exec_error);
            }
        } else {
            if (use_cfg) {
                if (!run_part1(step_idx, neg_cond, &p1_hidden, &p1_emb) ||
                    !run_part2(step_idx, neg_cond, p1_hidden, p1_emb, &vel_neg) ||
                    !run_part1(step_idx, pos_cond, &p1_hidden, &p1_emb) ||
                    !run_part2(step_idx, pos_cond, p1_hidden, p1_emb, &vel_pos)) {
                    unet_part2.close();
                    unet_part1.close();
                    vae_decoder.close();
                    session.close_checked(&io_error);
                    return anima_error_json("unet_execute_failed", exec_error);
                }
                unet_exec_count += 2u;
                for (size_t i = 0; i < latent_elements; ++i) {
                    model_output[i] = vel_neg[i] + static_cast<float>(cfg_scale) * (vel_pos[i] - vel_neg[i]);
                }
            } else {
                if (!run_part1(step_idx, pos_cond, &p1_hidden, &p1_emb) ||
                    !run_part2(step_idx, pos_cond, p1_hidden, p1_emb, &model_output)) {
                    unet_part2.close();
                    unet_part1.close();
                    vae_decoder.close();
                    session.close_checked(&io_error);
                    return anima_error_json("unet_execute_failed", exec_error);
                }
                ++unet_exec_count;
            }
        }
        mca::diffusion::SchedulerStepOptions step_opts{};
        step_opts.eta = eta;
        step_opts.seed = static_cast<uint64_t>(seed);
        mca::diffusion::SchedulerStepResult step_result;
        if (!scheduler.step(model_output, step_idx, latents, &step_result, &exec_error, step_opts)) {
            unet_part2.close();
            unet_part1.close();
            vae_decoder.close();
            session.close_checked(&io_error);
            return anima_error_json("scheduler_step_failed", exec_error);
        }
        latents = std::move(step_result.previous_sample);
        generation.set_step(static_cast<int>(step_idx + 1u - img2img_sched.begin_index));
    }

    // Release split-DiT contexts before VAE decode (dependent contexts freed before SpillFillGroup head).
    unet_part2.close();
    unet_part1.close();
    if (sequential_swap) {
        if (!vae_decoder.load_in_session(&session, runtime, vae_path, "", true)) {
            session.close_checked(&io_error);
            return anima_error_json("vae_load_failed", vae_decoder.message);
        }
    }

    generation.set_phase(kQnnImageDecoding);
    apply_wan21_channel_affine(latents, spatial, /*invert=*/false);
    long long vae_ms = 0;
    std::vector<float> vae_output;
    if (!qnn_write_float_tensor(&vae_decoder.inputs[0], latents.data(), latents.size(), &exec_error) ||
        !vae_decoder.execute(&vae_ms, &exec_error) ||
        !qnn_read_float_tensor(vae_decoder.outputs[0], &vae_output, &exec_error)) {
        vae_decoder.close();
        session.close_checked(&io_error);
        return anima_error_json("vae_execute_failed", exec_error);
    }

    bool inpaint_blend_applied = false;
    int inpaint_blend_levels = 0;
    uint64_t inpaint_blend_checksum = 0ULL;
    if (task_mode == "inpaint" && !full_mask_values.empty() && !source_nchw.empty()) {
        std::vector<float> blended_vae;
        if (!qnn_laplacian_blend_inpaint_vae_output(
                vae_decoder.outputs[0], vae_output, mca::qnn::ImagePixelRange::NegativeOneToOne,
                source_nchw, full_mask_values, &blended_vae, &inpaint_blend_levels, &inpaint_blend_checksum, &exec_error)) {
            vae_decoder.close();
            session.close_checked(&io_error);
            return anima_error_json("inpaint_pixel_blend_failed", exec_error);
        }
        vae_output = std::move(blended_vae);
        inpaint_blend_applied = true;
    }

    mca::qnn::ImagePixelRangeEvidence range_evidence{};
    int out_w = 0;
    int out_h = 0;
    if (!write_qnn_image_png_atomic(
            vae_decoder.outputs[0], vae_output, output_path,
            mca::qnn::ImagePixelRange::NegativeOneToOne,
            &range_evidence, &out_w, &out_h, &exec_error)) {
        vae_decoder.close();
        session.close_checked(&io_error);
        return anima_error_json("png_write_failed", exec_error);
    }

    std::string close_error;
    const bool vae_closed = vae_decoder.close_checked(&close_error);
    const bool session_closed = session.close_checked(&close_error);
    const long long elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();

    const std::string effective_cond_sha = !cond_res.cond_sha256.empty()
            ? cond_res.cond_sha256
            : params.value("conditioningArtifactSha256", "");
    const size_t eff_steps = scheduler.timesteps().size() - img2img_sched.begin_index;
    const std::string cond_order = use_cfg ? "negative_then_positive" : "positive_only";
    const size_t cond_exec_count = use_cfg ? 2u : 1u;
    const std::string cond_graph_name = !cond_res.clip_graph_name.empty()
            ? cond_res.clip_graph_name
            : params.value("textEncoderGraphName", cond_req.clip_path.empty() ? "" : "clip.bin");
    const std::string worker_strategy = normalized_contract_enum(params.value("workerStrategy", "shared_text_unet_vae"));
    const bool is_shared_text_strategy = worker_strategy == "shared_text_unet_vae";

    nlohmann::json native_effective = {
        {"profileId", params.value("profileId", "discovered.qnn.anima")},
        {"profileRevision", params.value("profileRevision", 1)},
        {"modelFingerprint", params.value("modelFingerprint", "")},
        {"runtime", "QNN_HTP"},
        {"taskMode", task_mode},
        {"scheduler", params.value("scheduler", "FLOW_MATCH")},
        {"predictionType", params.value("predictionType", "FLOW")},
        {"pixelRange", "NEGATIVE_ONE_TO_ONE"},
        {"sampleMethod", normalized_contract_enum(sample_method).empty() ? "flow_match" : normalized_contract_enum(sample_method)},
        {"backendMode", params.value("backendMode", "auto")},
        {"steps", steps},
        {"fullTimetableCount", steps},
        {"effectiveDenoiseSteps", eff_steps},
        {"img2imgBeginIndex", img2img_sched.begin_index},
        {"timetableCount", eff_steps},
        {"unetExecutionCount", unet_exec_count},
        {"cfgScale", cfg_scale},
        {"useCfg", use_cfg},
        {"unconditionalBranch", use_cfg},
        {"width", out_w},
        {"height", out_h},
        {"seed", seed},
        {"batchCount", 1},
        {"graphName", primary_graph_name},
        {"fallback", false},
        {"conditioningArtifactSha256", effective_cond_sha},
        {"conditioningArtifactConsumed", true},
        {"conditioningExecutionMode", is_shared_text_strategy ? "qnn_text_encoder" : "external_mnn_embeddings"},
        {"conditioningBackend", is_shared_text_strategy ? "QNN" : "MNN"},
        {"conditioningGraph", cond_graph_name},
        {"conditioningGraphSha256", cond_res.clip_sha256},
        {"conditioningOrder", cond_order},
        {"conditioningEncoderExecutionCount", cond_exec_count},
        {"textEncoderExecutionCount", is_shared_text_strategy ? cond_exec_count : 0u},
        {"runtimeSessionMode", is_shared_text_strategy ? "shared_text_unet_vae" : "shared_unet_vae"},
        {"spillFillShared", spill_fill_bytes > 0},
        {"spillFillBufferBytes", spill_fill_bytes},
        {"sequentialSwap", sequential_swap},
        {"clipEncoded", cond_res.clip_encoded},
        {"fourInputClip", cond_res.used_four_input_clip},
        {"promptCacheHit", cond_res.prompt_cache_hit},
        {"vaeEncoderExecuted", vae_encoder_executed},
        {"encoderContextSha256", encoder_sha256},
        {"inpaintPixelBlendApplied", inpaint_blend_applied},
        {"inpaintPixelBlendLevels", inpaint_blend_levels}
    };

    const char* passthrough_fields[] = {
        "prompt", "negativePrompt", "promptWeightingApplied", "positiveWeightedTokenCount",
        "negativeWeightedTokenCount", "promptWeightFingerprint", "nativePromptExecutionSha256",
        "nativePromptBindingStage", "tokenizerBackend", "tokenCount", "tokenizerMaxLength",
        "conditioningFormat", "embeddingDiskDataType", "vaeScalingLocation", "vaeScalingFactor",
        "inputImagePath", "inputImageSha256", "inputImageTensorPath", "inputImageTensorSha256",
        "maskImagePath", "maskImageSha256", "maskImageFullTensorPath", "maskImageFullTensorSha256",
        "strength"
    };
    for (const char* field : passthrough_fields) {
        copy_if_present(params, native_effective, field);
    }

    nlohmann::json result = {
        {"ok", true},
        {"backend", "qnn_htp"},
        {"family", "ANIMA"},
        {"semanticReady", true},
        {"nativeExecution", true},
        {"contextReleased", vae_closed && session_closed},
        {"elapsedMs", elapsed_ms},
        {"width", out_w},
        {"height", out_h},
        {"steps", steps},
        {"taskMode", task_mode},
        {"batchCount", 1},
        {"unetExecutionCount", unet_exec_count},
        {"conditioningArtifactSha256", effective_cond_sha},
        {"conditioningArtifactConsumed", true},
        {"conditioningGraphSha256", cond_res.clip_sha256},
        {"img2imgBeginIndex", img2img_sched.begin_index},
        {"effectiveDenoiseSteps", eff_steps},
        {"fullTimetableCount", steps},
        {"vaeEncoderExecuted", vae_encoder_executed},
        {"encoderContextSha256", encoder_sha256},
        {"inpaintPixelBlendApplied", inpaint_blend_applied},
        {"inputImageExecutionCount", (has_img2img_request && !source_nchw.empty()) ? 1 : 0},
        {"maskImageExecutionCount", (task_mode == "inpaint" && !full_mask_values.empty()) ? 1 : 0},
        {"controlImageExecutionCount", 0},
        {"nativeEffective", native_effective}
    };
    for (const char* field : passthrough_fields) {
        copy_if_present(native_effective, result, field);
    }
    return result.dump();
}

#else

std::string qnn_anima_generate_json(
        const std::string&,
        const std::string&,
        const std::string&,
        const std::string&,
        const std::string&) {
    return anima_error_json("sdk_headers_missing", "QNN SDK headers were not available at build time.");
}

#endif

}  // namespace mca::qnn
