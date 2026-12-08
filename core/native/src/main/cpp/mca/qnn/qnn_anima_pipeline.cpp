#include "mca/qnn/qnn_anima_pipeline.hpp"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <random>
#include <sstream>
#include <string>
#include <vector>

#include "diffusion_scheduler.hpp"
#include "mca/qnn/qnn_bundle_files.hpp"
#include "mca/qnn/qnn_capability_probe.hpp"
#include "mca/qnn/qnn_contract_parser.hpp"
#include "mca/qnn/qnn_executable_graph.hpp"
#include "mca/qnn/qnn_image_writer.hpp"
#include "mca/qnn/qnn_preview_manager.hpp"
#include "mca/qnn/qnn_prompt_cache.hpp"
#include "mca/qnn/qnn_tensor_quantizer.hpp"
#include "qnn_image_pixel_range.hpp"

#if __has_include(<nlohmann/json.hpp>)
#include <nlohmann/json.hpp>
#elif __has_include("nlohmann/json.hpp")
#include "nlohmann/json.hpp"
#else
#include "../../../../../third_party/llama.cpp/vendor/nlohmann/json.hpp"
#endif

namespace mca {
namespace qnn {

namespace {

constexpr int kAnimaLatentChannels = 16;
constexpr int kAnimaDefaultSize = 1024;
constexpr int kAnimaLatentDownsample = 8;

// Wan 2.1 16-channel VAE per-channel normalization constants (mean & std).
constexpr std::array<float, 16> kWan21LatentMean = {
    -0.7571f, -0.7089f, -0.9113f,  0.1075f,
    -0.1745f,  0.9653f, -0.1517f,  1.5508f,
     0.4134f, -0.0715f,  0.5517f, -0.3632f,
    -0.1922f, -0.9497f,  0.2503f, -0.2921f
};

constexpr std::array<float, 16> kWan21LatentStd = {
    2.8184f, 1.4541f, 2.3275f, 2.6558f,
    1.2196f, 1.7708f, 2.6052f, 2.0743f,
    3.2687f, 2.1526f, 2.8652f, 1.5579f,
    1.6382f, 1.1253f, 2.8251f, 1.9160f
};

void apply_wan21_channel_affine(std::vector<float>& latents, size_t spatial_size, bool invert) {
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
    const int steps = std::clamp(params.value("steps", 20), 1, 100);
    const double cfg_scale = params.value("cfgScale", 4.5);
    const bool use_cfg = params.value("useCfg", cfg_scale > 1.0);
    const int64_t seed = params.value("seed", static_cast<int64_t>(42));
    const float flow_shift = static_cast<float>(params.value("flowShift", 3.0));
    const std::string sample_method = params.value("sampleMethod", "flow_match");
    const float eta = (sample_method == "euler") ? 0.0f : 1.0f;
    const std::string progress_journal = params.value("progressJournalPath", "");
    const uint64_t spill_fill_bytes = static_cast<uint64_t>(
            std::max<long long>(0LL, params.value("spillFillBufferBytes", 0LL)));

    std::vector<float> conditioning_blob;
    std::string cond_sha;
    std::string io_error;
    if (!read_float_binary_file(embeddings_path, &conditioning_blob, &io_error, &cond_sha)) {
        return anima_error_json("conditioning_read_failed", io_error);
    }

    if (::mca::qnn::g_qnn_runtime_poisoned.load()) {
        return anima_error_json(
                "runtime_resource_release_failed",
                "QNN worker rejected reuse after resource release failure.");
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

    // Load vae_decoder first as SpillFillGroup head so it outlives part1 & part2.
    QnnExecutableGraph vae_decoder;
    if (!vae_decoder.load_in_session(&session, runtime, vae_path, "", true)) {
        return anima_error_json("vae_load_failed", vae_decoder.message);
    }
    QnnExecutableGraph unet_part1;
    if (!unet_part1.load_in_session(&session, runtime, part1_path, "", false)) {
        vae_decoder.close();
        return anima_error_json("unet_part1_load_failed", unet_part1.message);
    }
    QnnExecutableGraph unet_part2;
    if (!unet_part2.load_in_session(&session, runtime, part2_path, "", false)) {
        unet_part1.close();
        vae_decoder.close();
        return anima_error_json("unet_part2_load_failed", unet_part2.message);
    }

    if (unet_part1.inputs.size() < 3u || unet_part1.outputs.size() < 2u ||
        unet_part2.inputs.size() < 4u || unet_part2.outputs.empty()) {
        unet_part2.close();
        unet_part1.close();
        vae_decoder.close();
        return anima_error_json(
                "anima_graph_layout_invalid",
                "Anima split-DiT expects unet_part1(3->2) and unet_part2(4->1) tensors.");
    }

    const size_t latent_h = static_cast<size_t>(height / kAnimaLatentDownsample);
    const size_t latent_w = static_cast<size_t>(width / kAnimaLatentDownsample);
    const size_t spatial = latent_h * latent_w;
    const size_t latent_elements = static_cast<size_t>(kAnimaLatentChannels) * spatial;

    const size_t single_cond_elements = use_cfg
            ? conditioning_blob.size() / 2u
            : conditioning_blob.size();
    const float* neg_cond = use_cfg ? conditioning_blob.data() : nullptr;
    const float* pos_cond = use_cfg ? (conditioning_blob.data() + single_cond_elements) : conditioning_blob.data();

    std::mt19937_64 rng(static_cast<uint64_t>(seed));
    std::normal_distribution<float> normal(0.0f, 1.0f);
    std::vector<float> latents(latent_elements);
    for (float& v : latents) v = normal(rng);

    std::vector<float> p1_hidden;
    std::vector<float> p1_emb;
    std::vector<float> vel_pos;
    std::vector<float> vel_neg;
    std::string exec_error;
    size_t unet_exec_count = 0;

    auto run_split_dit = [&](size_t current_step_idx, const float* cond_ptr, std::vector<float>* vel_out) -> bool {
        long long step_ms = 0;
        const float sigma_t = static_cast<float>(scheduler.timesteps()[current_step_idx]);
        if (!qnn_write_float_tensor(&unet_part1.inputs[0], latents.data(), latents.size(), &exec_error) ||
            !qnn_write_timestep_tensor(&unet_part1.inputs[1], sigma_t, &exec_error) ||
            !qnn_write_float_tensor(&unet_part1.inputs[2], cond_ptr, single_cond_elements, &exec_error) ||
            !unet_part1.execute(&step_ms, &exec_error) ||
            !qnn_read_float_tensor(unet_part1.outputs[0], &p1_hidden, &exec_error) ||
            !qnn_read_float_tensor(unet_part1.outputs[1], &p1_emb, &exec_error)) {
            return false;
        }
        if (!qnn_write_float_tensor(&unet_part2.inputs[0], p1_hidden.data(), p1_hidden.size(), &exec_error) ||
            !qnn_write_timestep_tensor(&unet_part2.inputs[1], sigma_t, &exec_error) ||
            !qnn_write_float_tensor(&unet_part2.inputs[2], p1_emb.data(), p1_emb.size(), &exec_error) ||
            !qnn_write_float_tensor(&unet_part2.inputs[3], cond_ptr, single_cond_elements, &exec_error) ||
            !unet_part2.execute(&step_ms, &exec_error) ||
            !qnn_read_float_tensor(unet_part2.outputs[0], vel_out, &exec_error)) {
            return false;
        }
        ++unet_exec_count;
        return true;
    };

    generation.set_phase(kQnnImageSampling);
    for (size_t step_idx = 0; step_idx < scheduler.timesteps().size(); ++step_idx) {
        if (generation.cancelled()) {
            unet_part2.close();
            unet_part1.close();
            vae_decoder.close();
            return nlohmann::json({{"ok", false}, {"cancelled", true}, {"message", "Anima generation cancelled."}}).dump();
        }
        std::vector<float> model_output(latent_elements);
        if (use_cfg) {
            if (!run_split_dit(step_idx, neg_cond, &vel_neg) ||
                !run_split_dit(step_idx, pos_cond, &vel_pos)) {
                unet_part2.close();
                unet_part1.close();
                vae_decoder.close();
                return anima_error_json("unet_execute_failed", exec_error);
            }
            for (size_t i = 0; i < latent_elements; ++i) {
                model_output[i] = vel_neg[i] + static_cast<float>(cfg_scale) * (vel_pos[i] - vel_neg[i]);
            }
        } else {
            if (!run_split_dit(step_idx, pos_cond, &model_output)) {
                unet_part2.close();
                unet_part1.close();
                vae_decoder.close();
                return anima_error_json("unet_execute_failed", exec_error);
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
            return anima_error_json("scheduler_step_failed", exec_error);
        }
        latents = std::move(step_result.previous_sample);
        generation.set_step(static_cast<int>(step_idx + 1u));
    }

    // Release split-DiT contexts before VAE decode (dependent contexts freed before SpillFillGroup head).
    unet_part2.close();
    unet_part1.close();

    generation.set_phase(kQnnImageDecoding);

    apply_wan21_channel_affine(latents, spatial, false);
    long long vae_ms = 0;
    std::vector<float> vae_output;
    if (!qnn_write_float_tensor(&vae_decoder.inputs[0], latents.data(), latents.size(), &exec_error) ||
        !vae_decoder.execute(&vae_ms, &exec_error) ||
        !qnn_read_float_tensor(vae_decoder.outputs[0], &vae_output, &exec_error)) {
        vae_decoder.close();
        return anima_error_json("vae_execute_failed", exec_error);
    }

    mca::qnn::ImagePixelRangeEvidence range_evidence{};
    int out_w = 0;
    int out_h = 0;
    if (!write_qnn_image_png_atomic(
            vae_decoder.outputs[0],
            vae_output,
            output_path,
            mca::qnn::ImagePixelRange::NegativeOneToOne,
            &range_evidence,
            &out_w,
            &out_h,
            &exec_error)) {
        vae_decoder.close();
        return anima_error_json("png_write_failed", exec_error);
    }

    std::string close_error;
    const bool vae_closed = vae_decoder.close_checked(&close_error);
    const bool session_closed = session.close_checked(&close_error);

    const long long elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();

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
        {"unetExecutionCount", unet_exec_count},
        {"nativeEffective", {
            {"profileId", params.value("profileId", "discovered.qnn.anima")},
            {"profileRevision", params.value("profileRevision", 1)},
            {"modelFingerprint", params.value("modelFingerprint", "")},
            {"runtime", "QNN_HTP"},
            {"scheduler", "FLOW_MATCH"},
            {"predictionType", "FLOW"},
            {"steps", steps},
            {"timetableCount", steps},
            {"unetExecutionCount", unet_exec_count},
            {"cfgScale", cfg_scale},
            {"useCfg", use_cfg},
            {"unconditionalBranch", use_cfg},
            {"width", out_w},
            {"height", out_h},
            {"seed", seed},
            {"graphName", unet_part1.graph_name},
            {"fallback", false},
            {"conditioningArtifactSha256", cond_sha},
            {"spillFillShared", spill_fill_bytes > 0}
        }}
    };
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

#endif  // MCA_QNN_SYSTEM_LOADER_HAS_SDK

}  // namespace qnn
}  // namespace mca
