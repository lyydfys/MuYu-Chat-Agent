#include "mca/qnn/qnn_upscaler_execution.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "mca/qnn/qnn_bundle_files.hpp"
#include "mca/qnn/qnn_capability_probe.hpp"
#include "mca/qnn/qnn_executable_graph.hpp"
#include "mca/qnn/qnn_image_writer.hpp"
#include "mca/qnn/qnn_preview_manager.hpp"
#include "mca/qnn/qnn_tensor_quantizer.hpp"
#include "qnn_controlnet_execution.hpp"

// Declarations only: STB_IMAGE_IMPLEMENTATION lives in qnn_controlnet_execution.cpp
// and STB_IMAGE_WRITE_IMPLEMENTATION lives in qnn_image_writer.cpp.
#include "stb_image.h"
#include "stb_image_write.h"

#if __has_include(<nlohmann/json.hpp>)
#include <nlohmann/json.hpp>
#elif __has_include("nlohmann/json.hpp")
#include "nlohmann/json.hpp"
#else
#include "../../../../../third_party/llama.cpp/vendor/nlohmann/json.hpp"
#endif

namespace mca {
namespace qnn {

#if MCA_QNN_SYSTEM_LOADER_HAS_SDK

namespace {

constexpr int kDefaultMinOverlap = 12;
constexpr int kMaxInputSide = 2048;
constexpr int kMaxNativeOutputSide = 8192;

std::vector<int> compute_tile_origins(int image_extent, int tile_size, int min_overlap) {
    std::vector<int> origins;
    if (image_extent <= tile_size) {
        origins.push_back(0);
        return origins;
    }
    const int effective_stride = std::max(1, tile_size - min_overlap);
    const int tile_count = static_cast<int>(
            std::ceil(static_cast<double>(image_extent - tile_size) / effective_stride)) + 1;
    origins.reserve(static_cast<size_t>(tile_count));
    if (tile_count <= 1) {
        origins.push_back(0);
        return origins;
    }
    const double step = static_cast<double>(image_extent - tile_size) / static_cast<double>(tile_count - 1);
    for (int i = 0; i < tile_count; ++i) {
        const int pos = (i == tile_count - 1)
                ? (image_extent - tile_size)
                : static_cast<int>(std::round(i * step));
        origins.push_back(std::clamp(pos, 0, image_extent - tile_size));
    }
    return origins;
}

std::string upscale_error_json(const std::string& stage, const std::string& message) {
    nlohmann::json out = {
        {"ok", false},
        {"backend", "qnn_htp"},
        {"executionStage", stage},
        {"message", message}
    };
    return out.dump();
}

}  // namespace

std::string qnn_upscale_image_json(
        const std::string& upscaler_path,
        const std::string& runtime_dirs_json,
        const std::string& input_path,
        const std::string& params_json,
        const std::string& output_path) {
    const auto started = std::chrono::steady_clock::now();
    const nlohmann::json params = nlohmann::json::parse(params_json, nullptr, false);
    if (params.is_discarded() || !params.is_object()) {
        return upscale_error_json("params_invalid", "QNN upscaler paramsJson must be a JSON object.");
    }
    const std::string upscaler_id = params.value("upscalerId", "");
    const std::string expected_upscaler_sha = params.value("upscalerSha256", "");
    const std::string expected_input_sha = params.value("inputImageSha256", "");
    const int requested_target_scale = params.value("targetScale", 4);
    const std::string progress_journal = params.value("progressJournalPath", "");

    if (upscaler_path.empty() || !exists_file(upscaler_path)) {
        return upscale_error_json("upscaler_missing", "QNN upscaler binary does not exist.");
    }
    if (input_path.empty() || !exists_file(input_path)) {
        return upscale_error_json("input_missing", "Upscale input image does not exist.");
    }

    std::string actual_input_sha;
    std::string sha_error;
    if (!qnn_file_sha256(input_path, &actual_input_sha, &sha_error)) {
        return upscale_error_json("input_hash_failed", "Failed to hash input image: " + sha_error);
    }
    if (!expected_input_sha.empty() && actual_input_sha != expected_input_sha) {
        return upscale_error_json("input_hash_mismatch", "Input image SHA-256 differs from request.");
    }

    int src_w = 0;
    int src_h = 0;
    int src_c = 0;
    unsigned char* decoded = stbi_load(input_path.c_str(), &src_w, &src_h, &src_c, 3);
    if (decoded == nullptr || src_w <= 0 || src_h <= 0 ||
        src_w > kMaxInputSide || src_h > kMaxInputSide) {
        if (decoded != nullptr) stbi_image_free(decoded);
        return upscale_error_json("input_decode_failed", "Failed to decode bounded RGB input image.");
    }
    std::vector<uint8_t> src_rgb(
            decoded,
            decoded + static_cast<size_t>(src_w) * static_cast<size_t>(src_h) * 3u);
    stbi_image_free(decoded);

    if (::mca::qnn::g_qnn_runtime_poisoned.load()) {
        return upscale_error_json(
                "runtime_resource_release_failed",
                "QNN worker rejected reuse after resource release failure.");
    }
    const RuntimeProbe runtime = inspect_runtime_internal(
            parse_json_string_array(runtime_dirs_json),
            true,
            false,
            &::mca::qnn::g_qnn_runtime_poisoned);
    if (!runtime.loadable || !runtime.qnn_system_interface_present) {
        return upscale_error_json(
                "runtime_unavailable",
                runtime.message.empty() ? "QNN runtime is unavailable." : runtime.message);
    }

    QnnImageGenerationScope generation(1, progress_journal);
    if (!generation.active()) {
        return upscale_error_json("generation_busy", "Another QNN image operation is active.");
    }
    std::unique_lock<std::timed_mutex> execution_lock(
            ::mca::qnn::g_qnn_context_execution_mutex, std::defer_lock);
    while (!execution_lock.try_lock_for(std::chrono::milliseconds(50))) {
        if (generation.cancelled()) {
            return nlohmann::json({{"ok", false}, {"cancelled", true}, {"message", "QNN upscale cancelled."}}).dump();
        }
    }

    QnnExecutableGraph graph;
    if (!graph.load(runtime, upscaler_path, "", &generation, false, false, expected_upscaler_sha)) {
        return upscale_error_json("upscaler_load_failed", graph.message);
    }
    if (graph.inputs.empty() || graph.outputs.empty()) {
        graph.close();
        return upscale_error_json("upscaler_layout_invalid", "QNN upscaler graph missing input/output tensors.");
    }

    const auto& in_dims = graph.inputs[0].dimensions;
    const auto& out_dims = graph.outputs[0].dimensions;
    if (in_dims.size() != 4u || out_dims.size() != 4u) {
        graph.close();
        return upscale_error_json("upscaler_rank_invalid", "QNN upscaler input and output tensors must be rank 4.");
    }

    bool in_nchw = false;
    int in_tile_h = 0;
    int in_tile_w = 0;
    if (in_dims[1] == 3u) {
        in_nchw = true;
        in_tile_h = static_cast<int>(in_dims[2]);
        in_tile_w = static_cast<int>(in_dims[3]);
    } else if (in_dims[3] == 3u) {
        in_nchw = false;
        in_tile_h = static_cast<int>(in_dims[1]);
        in_tile_w = static_cast<int>(in_dims[2]);
    } else {
        graph.close();
        return upscale_error_json("upscaler_input_channels_invalid", "QNN upscaler input must have 3 RGB channels.");
    }

    bool out_nchw = false;
    int out_tile_h = 0;
    int out_tile_w = 0;
    if (out_dims[1] == 3u) {
        out_nchw = true;
        out_tile_h = static_cast<int>(out_dims[2]);
        out_tile_w = static_cast<int>(out_dims[3]);
    } else if (out_dims[3] == 3u) {
        out_nchw = false;
        out_tile_h = static_cast<int>(out_dims[1]);
        out_tile_w = static_cast<int>(out_dims[2]);
    } else {
        graph.close();
        return upscale_error_json("upscaler_output_channels_invalid", "QNN upscaler output must have 3 RGB channels.");
    }

    if (in_tile_w <= 0 || in_tile_h <= 0 || out_tile_w % in_tile_w != 0 ||
        out_tile_h % in_tile_h != 0 || (out_tile_w / in_tile_w) != (out_tile_h / in_tile_h)) {
        graph.close();
        return upscale_error_json("upscaler_scale_invalid", "QNN upscaler tensor dimensions do not define an integer scale factor.");
    }
    const int native_scale = out_tile_w / in_tile_w;
    if (native_scale < 2 || native_scale > 8) {
        graph.close();
        return upscale_error_json("upscaler_scale_out_of_range", "QNN upscaler scale factor must be between 2x and 8x.");
    }

    const int out_w = src_w * native_scale;
    const int out_h = src_h * native_scale;
    if (out_w > kMaxNativeOutputSide || out_h > kMaxNativeOutputSide) {
        graph.close();
        return upscale_error_json("upscaler_output_too_large", "QNN upscaler output exceeds 8192 px limit.");
    }

    const int pad_w = std::max(src_w, in_tile_w);
    const int pad_h = std::max(src_h, in_tile_h);
    const auto x_origins = compute_tile_origins(pad_w, in_tile_w, kDefaultMinOverlap);
    const auto y_origins = compute_tile_origins(pad_h, in_tile_h, kDefaultMinOverlap);
    const size_t total_tiles = x_origins.size() * y_origins.size();
    generation.set_steps(static_cast<int>(total_tiles));
    generation.set_phase(kQnnImageDecoding);

    const int fade_size = (kDefaultMinOverlap * native_scale) / 2;
    std::vector<float> tile_weight(static_cast<size_t>(out_tile_w) * static_cast<size_t>(out_tile_h), 1.0f);
    if (fade_size > 0) {
        for (int i = 0; i < fade_size && i < out_tile_h && i < out_tile_w; ++i) {
            const float alpha = static_cast<float>(i + 1) / static_cast<float>(fade_size);
            for (int x = 0; x < out_tile_w; ++x) {
                tile_weight[static_cast<size_t>(i) * out_tile_w + x] *= alpha;
                tile_weight[static_cast<size_t>(out_tile_h - 1 - i) * out_tile_w + x] *= alpha;
            }
            for (int y = 0; y < out_tile_h; ++y) {
                tile_weight[static_cast<size_t>(y) * out_tile_w + i] *= alpha;
                tile_weight[static_cast<size_t>(y) * out_tile_w + (out_tile_w - 1 - i)] *= alpha;
            }
        }
    }

    const size_t padded_out_w = static_cast<size_t>(pad_w) * static_cast<size_t>(native_scale);
    const size_t padded_out_h = static_cast<size_t>(pad_h) * static_cast<size_t>(native_scale);
    std::vector<float> accum(padded_out_w * padded_out_h * 3u, 0.0f);
    std::vector<float> weights(padded_out_w * padded_out_h, 0.0f);

    std::vector<float> tile_in(static_cast<size_t>(in_tile_w) * static_cast<size_t>(in_tile_h) * 3u, 0.0f);
    std::vector<float> tile_out;
    size_t completed_tiles = 0;
    long long total_exec_ms = 0;
    std::string exec_error;

    for (int ty : y_origins) {
        for (int tx : x_origins) {
            if (generation.cancelled()) {
                graph.close();
                return nlohmann::json({{"ok", false}, {"cancelled", true}, {"message", "QNN upscale cancelled."}}).dump();
            }
            for (int y = 0; y < in_tile_h; ++y) {
                const int sy = std::clamp(ty + y, 0, src_h - 1);
                for (int x = 0; x < in_tile_w; ++x) {
                    const int sx = std::clamp(tx + x, 0, src_w - 1);
                    const size_t src_idx = (static_cast<size_t>(sy) * src_w + sx) * 3u;
                    for (int c = 0; c < 3; ++c) {
                        const float v = static_cast<float>(src_rgb[src_idx + c]) / 255.0f;
                        if (in_nchw) {
                            tile_in[(static_cast<size_t>(c) * in_tile_h + y) * in_tile_w + x] = v;
                        } else {
                            tile_in[(static_cast<size_t>(y) * in_tile_w + x) * 3u + c] = v;
                        }
                    }
                }
            }

            if (!qnn_write_float_tensor(&graph.inputs[0], tile_in.data(), tile_in.size(), &exec_error)) {
                graph.close();
                return upscale_error_json("upscaler_input_write_failed", exec_error);
            }
            long long step_ms = 0;
            if (!graph.execute(&step_ms, &exec_error)) {
                graph.close();
                return upscale_error_json("upscaler_execute_failed", exec_error);
            }
            total_exec_ms += step_ms;
            if (!qnn_read_float_tensor(graph.outputs[0], &tile_out, &exec_error)) {
                graph.close();
                return upscale_error_json("upscaler_output_read_failed", exec_error);
            }

            const int ox0 = tx * native_scale;
            const int oy0 = ty * native_scale;
            for (int y = 0; y < out_tile_h; ++y) {
                const size_t dst_y = static_cast<size_t>(oy0 + y);
                for (int x = 0; x < out_tile_w; ++x) {
                    const size_t dst_x = static_cast<size_t>(ox0 + x);
                    const float w = tile_weight[static_cast<size_t>(y) * out_tile_w + x];
                    const size_t pixel_idx = dst_y * padded_out_w + dst_x;
                    weights[pixel_idx] += w;
                    for (int c = 0; c < 3; ++c) {
                        const float v = out_nchw
                                ? tile_out[(static_cast<size_t>(c) * out_tile_h + y) * out_tile_w + x]
                                : tile_out[(static_cast<size_t>(y) * out_tile_w + x) * 3u + c];
                        accum[pixel_idx * 3u + c] += v * w;
                    }
                }
            }
            ++completed_tiles;
            generation.set_step(static_cast<int>(completed_tiles));
        }
    }

    std::string close_error;
    const bool context_released = graph.close_checked(&close_error);

    std::vector<uint8_t> final_rgb(static_cast<size_t>(out_w) * static_cast<size_t>(out_h) * 3u, 0);
    for (int y = 0; y < out_h; ++y) {
        for (int x = 0; x < out_w; ++x) {
            const size_t src_pix = static_cast<size_t>(y) * padded_out_w + x;
            const float inv_w = 1.0f / std::max(weights[src_pix], 1e-8f);
            const size_t dst_idx = (static_cast<size_t>(y) * out_w + x) * 3u;
            for (int c = 0; c < 3; ++c) {
                const float normalized = std::clamp(accum[src_pix * 3u + c] * inv_w, 0.0f, 1.0f);
                final_rgb[dst_idx + c] = static_cast<uint8_t>(std::round(normalized * 255.0f));
            }
        }
    }

    const std::string tmp_output = output_path + ".part";
    if (stbi_write_png(tmp_output.c_str(), out_w, out_h, 3, final_rgb.data(), out_w * 3) == 0) {
        std::remove(tmp_output.c_str());
        return upscale_error_json("upscaler_png_write_failed", "Failed to write upscaled PNG output.");
    }
    std::string fsync_error;
    if (!fsync_regular_file(tmp_output, &fsync_error, 256ULL * 1024ULL * 1024ULL)) {
        std::remove(tmp_output.c_str());
        return upscale_error_json("upscaler_png_fsync_failed", fsync_error);
    }
    if (std::rename(tmp_output.c_str(), output_path.c_str()) != 0) {
        std::remove(tmp_output.c_str());
        return upscale_error_json("upscaler_png_rename_failed", "Failed to atomically publish upscaled PNG.");
    }

    const long long elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();
    std::string upscaler_sha = graph.context_binary_sha256;
    if (upscaler_sha.empty()) {
        qnn_file_sha256(upscaler_path, &upscaler_sha, &sha_error);
    }

    const auto slash = upscaler_path.find_last_of("/\\");
    const std::string file_name = slash == std::string::npos
            ? upscaler_path
            : upscaler_path.substr(slash + 1u);

    nlohmann::json result = {
        {"ok", true},
        {"backend", "qnn_htp"},
        {"nativeExecution", true},
        {"contextReleased", context_released},
        {"elapsedMs", elapsed_ms},
        {"nativeEffective", {
            {"operation", "QNN_HTP_UPSCALE"},
            {"runtime", "QNN_HTP"},
            {"backendMode", "qnn_htp"},
            {"fallback", false},
            {"upscalerId", upscaler_id},
            {"upscalerFileName", file_name},
            {"upscalerSha256", upscaler_sha},
            {"inputImageSha256", actual_input_sha},
            {"sourceWidth", src_w},
            {"sourceHeight", src_h},
            {"nativeScale", native_scale},
            {"requestedTargetScale", requested_target_scale},
            {"width", out_w},
            {"height", out_h},
            {"tileSize", in_tile_w},
            {"tiledExecution", total_tiles > 1u},
            {"physicalComputeCount", completed_tiles},
            {"physicalComputeSuccessCount", completed_tiles},
            {"physicalTileComputeCount", total_tiles > 1u ? completed_tiles : 0u},
            {"physicalTileComputeSuccessCount", total_tiles > 1u ? completed_tiles : 0u},
            {"graphExecuteMs", total_exec_ms},
            {"executionCompleted", true}
        }}
    };
    return result.dump();
}

#endif  // MCA_QNN_SYSTEM_LOADER_HAS_SDK

}  // namespace qnn
}  // namespace mca
