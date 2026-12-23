#ifndef MCA_SD_RUNTIME_DIAGNOSTICS_HPP
#define MCA_SD_RUNTIME_DIAGNOSTICS_HPP

#include <atomic>
#include <string>

#include "mca/sd/sd_progress_reporter.hpp"
#include "stable-diffusion.h"

namespace mca {
namespace sd {

/**
 * References to active generation and cancellation atomic flags.
 */
[[nodiscard]] std::atomic<bool>& generation_active() noexcept;
[[nodiscard]] std::atomic<bool>& cancel_requested() noexcept;

/**
 * Stable diffusion runtime error tracking accessors.
 */
[[nodiscard]] std::string get_last_sd_error();
[[nodiscard]] std::string& last_sd_error_storage() noexcept;
void set_last_sd_error(const std::string& error);
void clear_last_sd_error();

/**
 * Returns the registered ggml OpenCL GPU device name (e.g. "GPUOpenCL"), or empty if unavailable.
 */
[[nodiscard]] std::string sd_opencl_device_name() noexcept;

/**
 * Returns true if the compiled OpenCL GPU backend discovered a usable OpenCL device at runtime.
 */
[[nodiscard]] bool sd_opencl_runtime_available() noexcept;
[[nodiscard]] std::string sd_vulkan_device_name() noexcept;
[[nodiscard]] bool sd_vulkan_runtime_available() noexcept;
[[nodiscard]] bool sd_hexagon_runtime_available() noexcept;

/**
 * Returns true if the discovered Hexagon HTP backend supports the core ggml graph ops
 * required by stable-diffusion.cpp diffusion runners without aborting inside graph_compute.
 * When returning false, optionally populates missing_op_out with the first unsupported op name.
 */
[[nodiscard]] bool sd_hexagon_supports_diffusion_ops(std::string* missing_op_out = nullptr) noexcept;

/**
 * Returns true if the discovered OpenCL GPU backend supports every ggml op required
 * by RRDBNet ESRGAN upscalers without aborting inside graph_compute.
 * When returning false, optionally populates missing_op_out with the first unsupported op name.
 */
[[nodiscard]] bool sd_opencl_supports_esrgan_ops(std::string* missing_op_out = nullptr) noexcept;

/**
 * Returns true if the discovered Vulkan GPU backend supports every ggml op required
 * by RRDBNet ESRGAN upscalers without aborting inside graph_compute.
 */
[[nodiscard]] bool sd_vulkan_supports_esrgan_ops(std::string* missing_op_out = nullptr) noexcept;

/**
 * Returns canonical default execution backend label ("opencl" when available, else "cpu").
 */
[[nodiscard]] const char* sd_runtime_backend_label() noexcept;

/**
 * Formats generation progress snapshot as a JSON payload.
 */
[[nodiscard]] std::string progress_to_json();
[[nodiscard]] std::string progress_to_json(bool active, bool cancelled);

/**
 * Formats native runtime platform capabilities and hardware configuration as JSON.
 */
[[nodiscard]] std::string runtime_config_json();

/**
 * Analyzes log text emitted by stable-diffusion.cpp and updates prediction
 * mode and progress stages accordingly.
 */
void set_progress_from_sd_log(const char* text);

/**
 * Maps raw stable-diffusion errors and warnings to sanitized safe messages.
 */
[[nodiscard]] std::string safe_sd_runtime_message(sd_log_level_t level, const char* text);

/**
 * Native log callback compatible with stable-diffusion.cpp sd_log_cb_t.
 */
void sd_log_callback(sd_log_level_t level, const char* text, void* data = nullptr);

} // namespace sd
} // namespace mca

#endif // MCA_SD_RUNTIME_DIAGNOSTICS_HPP
