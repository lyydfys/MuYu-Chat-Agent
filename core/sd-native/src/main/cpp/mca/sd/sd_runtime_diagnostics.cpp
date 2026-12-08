#include "mca/sd/sd_runtime_diagnostics.hpp"

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <sstream>

#if (defined(MCA_SD_OPENCL) && MCA_SD_OPENCL) || (defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON)
#include "ggml-backend.h"
#endif

#if defined(__ANDROID__)
#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>
#if defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON
#include <AEEStdErr.h>
#include <remote.h>
#ifndef CDSP_DOMAIN_ID
#define CDSP_DOMAIN_ID 3
#endif
#endif
#endif

namespace mca {
namespace sd {

namespace {

std::atomic<bool> g_generation_active{false};
std::atomic<bool> g_cancel_requested{false};
std::mutex g_sd_error_mutex;
std::string g_last_sd_error_storage;
std::string g_hexagon_probe_note;

#if defined(__ANDROID__) && defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON
void ensure_hexagon_environment_and_preflight() noexcept {
    static std::once_flag preflight_once;
    std::call_once(preflight_once, []() {
        std::string native_dir;
        Dl_info info{};
        if (dladdr(reinterpret_cast<const void *>(&sd_hexagon_runtime_available), &info) != 0 &&
            info.dli_fname != nullptr) {
            std::string path(info.dli_fname);
            const size_t slash = path.find_last_of('/');
            if (slash != std::string::npos && slash > 0) {
                native_dir = path.substr(0, slash);
                std::string adsp = native_dir;
                const char *existing = std::getenv("ADSP_LIBRARY_PATH");
                if (existing != nullptr && existing[0] != '\0') {
                    if (std::string(existing).find(native_dir) == std::string::npos) {
                        adsp += ";";
                        adsp += existing;
                    } else {
                        adsp = existing;
                    }
                } else {
                    adsp += ";/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp";
                }
                setenv("ADSP_LIBRARY_PATH", adsp.c_str(), 1);
                setenv("CDSP_LIBRARY_PATH", adsp.c_str(), 1);
            }
        }

        // Preflight FastRPC CDSP skel loading before ggml_backend_registry initializes.
        // If libcdsprpc.so is absent or refuses Unsigned PD / skel open, set GGML_HEXAGON_NDEV=0
        // so upstream ggml-hexagon registers zero devices instead of a nullptr device pointer.
        void *rpc = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_LOCAL);
        if (rpc == nullptr) {
            g_hexagon_probe_note = "libcdsprpc.so unavailable";
            setenv("GGML_HEXAGON_NDEV", "0", 1);
            return;
        }
        using control_fn_t = int (*)(uint32_t, void *, uint32_t);
        using open_fn_t = int (*)(const char *, remote_handle64 *);
        using close_fn_t = int (*)(remote_handle64);
        auto p_handle_control = reinterpret_cast<control_fn_t>(dlsym(rpc, "remote_handle_control"));
        auto p_session_control = reinterpret_cast<control_fn_t>(dlsym(rpc, "remote_session_control"));
        auto p_open = reinterpret_cast<open_fn_t>(dlsym(rpc, "remote_handle64_open"));
        auto p_close = reinterpret_cast<close_fn_t>(dlsym(rpc, "remote_handle64_close"));
        if (!p_handle_control || !p_session_control || !p_open || !p_close) {
            g_hexagon_probe_note = "libcdsprpc.so missing required FastRPC symbols";
            setenv("GGML_HEXAGON_NDEV", "0", 1);
            dlclose(rpc);
            return;
        }

        int arch = 73;
        struct remote_dsp_capability cap{};
        cap.domain = CDSP_DOMAIN_ID;
        cap.attribute_ID = ARCH_VER;
        cap.capability = 0;
        if (p_handle_control(DSPRPC_GET_DSP_INFO, &cap, sizeof(cap)) == AEE_SUCCESS) {
            switch (cap.capability & 0xffu) {
                case 0x68: arch = 68; break;
                case 0x69: arch = 69; break;
                case 0x73: arch = 73; break;
                case 0x75: arch = 75; break;
                case 0x79: arch = 79; break;
                case 0x81: arch = 81; break;
                default: break;
            }
        }

        struct remote_rpc_control_unsigned_module unsign{};
        unsign.domain = CDSP_DOMAIN_ID;
        unsign.enable = 1;
        const int unsign_err = p_session_control(DSPRPC_CONTROL_UNSIGNED_MODULE, &unsign, sizeof(unsign));
        if (unsign_err != AEE_SUCCESS) {
            char buf[96];
            std::snprintf(buf, sizeof(buf), "Hexagon CDSP v%d unsigned PD denied (0x%08x)", arch, static_cast<unsigned>(unsign_err));
            g_hexagon_probe_note = buf;
            setenv("GGML_HEXAGON_NDEV", "0", 1);
            dlclose(rpc);
            return;
        }

        char uri[256];
        std::snprintf(
                uri,
                sizeof(uri),
                "file:///libggml-htp-sd-v%d.so?htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp",
                arch);
        remote_handle64 handle = 0;
        int open_err = p_open(uri, &handle);
        if (open_err != AEE_SUCCESS && !native_dir.empty()) {
            char cwd[256] = {};
            if (getcwd(cwd, sizeof(cwd)) != nullptr && std::string(cwd) == "/") {
                if (chdir(native_dir.c_str()) == 0) {
                    open_err = p_open(uri, &handle);
                }
            }
        }
        if (open_err == AEE_SUCCESS) {
            p_close(handle);
            char buf[96];
            std::snprintf(buf, sizeof(buf), "Hexagon CDSP v%d skel verified", arch);
            g_hexagon_probe_note = buf;
        } else {
            char buf[128];
            std::snprintf(buf, sizeof(buf), "Hexagon CDSP v%d skel open failed (0x%08x)", arch, static_cast<unsigned>(open_err));
            g_hexagon_probe_note = buf;
            setenv("GGML_HEXAGON_NDEV", "0", 1);
        }
        dlclose(rpc);
    });
}
#else
void ensure_hexagon_environment_and_preflight() noexcept {}
#endif

inline const char* json_bool(bool value) {
    return value ? "true" : "false";
}

std::string escape_json(const std::string& value) {
    std::string out;
    out.reserve(value.size() + 8);
    for (const char c : value) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out.push_back(c); break;
        }
    }
    return out;
}

std::string lower_copy(std::string value) {
    std::transform(value.begin(), value.end(), value.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    return value;
}

bool contains(const std::string& value, const std::string& needle) {
    return value.find(needle) != std::string::npos;
}

} // namespace

std::atomic<bool>& generation_active() noexcept {
    return g_generation_active;
}

std::atomic<bool>& cancel_requested() noexcept {
    return g_cancel_requested;
}

std::string get_last_sd_error() {
    std::lock_guard<std::mutex> lock(g_sd_error_mutex);
    return g_last_sd_error_storage;
}

std::string& last_sd_error_storage() noexcept {
    return g_last_sd_error_storage;
}

void set_last_sd_error(const std::string& error) {
    std::lock_guard<std::mutex> lock(g_sd_error_mutex);
    g_last_sd_error_storage = error;
}

void clear_last_sd_error() {
    std::lock_guard<std::mutex> lock(g_sd_error_mutex);
    g_last_sd_error_storage.clear();
}

bool sd_opencl_runtime_available() noexcept {
#if defined(MCA_SD_OPENCL) && MCA_SD_OPENCL
    static std::once_flag probe_once;
    static bool available = false;
    std::call_once(probe_once, []() {
        ensure_hexagon_environment_and_preflight();
        try {
            const size_t count = ggml_backend_dev_count();
            for (size_t i = 0; i < count; ++i) {
                ggml_backend_dev_t dev = ggml_backend_dev_get(i);
                if (dev == nullptr) continue;
                const enum ggml_backend_dev_type type = ggml_backend_dev_type(dev);
                if (type != GGML_BACKEND_DEVICE_TYPE_GPU &&
                    type != GGML_BACKEND_DEVICE_TYPE_IGPU) {
                    continue;
                }
                const char* name = ggml_backend_dev_name(dev);
                if (name != nullptr && lower_copy(std::string(name)).rfind("opencl", 0) == 0) {
                    available = true;
                    break;
                }
            }
        } catch (...) {
            available = false;
        }
    });
    return available;
#else
    return false;
#endif
}

bool sd_hexagon_runtime_available() noexcept {
#if defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON
    static std::once_flag probe_once;
    static bool available = false;
    std::call_once(probe_once, []() {
        ensure_hexagon_environment_and_preflight();
        try {
            const size_t count = ggml_backend_dev_count();
            for (size_t i = 0; i < count; ++i) {
                ggml_backend_dev_t dev = ggml_backend_dev_get(i);
                if (dev == nullptr) continue;
                const char* name = ggml_backend_dev_name(dev);
                if (name == nullptr) continue;
                const std::string lower = lower_copy(std::string(name));
                if (lower.rfind("htp", 0) == 0 || lower.find("hexagon") != std::string::npos) {
                    available = true;
                    break;
                }
            }
        } catch (...) {
            available = false;
        }
    });
    return available;
#else
    return false;
#endif
}

const char* sd_runtime_backend_label() noexcept {
    if (sd_hexagon_runtime_available()) return "hexagon";
    return sd_opencl_runtime_available() ? "opencl" : "cpu";
}

std::string progress_to_json(bool active, bool cancelled) {
    const ProgressState snapshot = get_progress_snapshot();
    const long long current_ms = progress_now_ms();
    const long long elapsed_ms = snapshot.started_ms > 0 ? std::max(0LL, current_ms - snapshot.started_ms) : 0LL;
    std::ostringstream out;
    out << "{\"active\":" << json_bool(active) << ","
        << "\"cancelRequested\":" << json_bool(cancelled) << ","
        << "\"phase\":\"" << escape_json(snapshot.phase) << "\","
        << "\"message\":\"" << escape_json(snapshot.message) << "\","
        << "\"step\":" << snapshot.step << ","
        << "\"steps\":" << snapshot.steps << ","
        << "\"elapsedMs\":" << elapsed_ms << ","
        << "\"secondsPerStep\":" << snapshot.seconds_per_step << ","
        << "\"width\":" << snapshot.width << ","
        << "\"height\":" << snapshot.height << ","
        << "\"threads\":" << snapshot.threads << ","
        << "\"previewPath\":\"" << escape_json(snapshot.preview_path) << "\","
        << "\"previewMimeType\":\"" << escape_json(snapshot.preview_mime_type) << "\","
        << "\"previewMode\":\"" << escape_json(snapshot.preview_mode) << "\","
        << "\"previewStep\":" << snapshot.preview_step << ","
        << "\"previewRevision\":" << snapshot.preview_revision << ","
        << "\"previewWidth\":" << snapshot.preview_width << ","
        << "\"previewHeight\":" << snapshot.preview_height << ","
        << "\"previewFrameCount\":" << snapshot.preview_frame_count << ","
        << "\"previewNoisy\":" << json_bool(snapshot.preview_noisy) << ","
        << "\"componentSelection\":" << snapshot.component_selection_json << "}";
    return out.str();
}

std::string progress_to_json() {
    return progress_to_json(
            g_generation_active.load(std::memory_order_relaxed),
            g_cancel_requested.load(std::memory_order_relaxed));
}

std::string runtime_config_json() {
#if defined(__aarch64__) || defined(_M_ARM64)
    const char *arch = "arm64";
#elif defined(__arm__) || defined(_M_ARM)
    const char *arch = "arm";
#elif defined(__x86_64__) || defined(_M_X64)
    const char *arch = "x86_64";
#else
    const char *arch = "unknown";
#endif
#if defined(__ARM_NEON) || defined(__aarch64__)
    const bool neon = true;
#else
    const bool neon = false;
#endif
#if defined(_OPENMP) || defined(MCA_SD_OPENMP)
    const bool openmp = true;
#else
    const bool openmp = false;
#endif
#if defined(GGML_USE_CPU_KLEIDIAI) || defined(MCA_SD_CPU_KLEIDIAI)
    const bool kleidiai = true;
#else
    const bool kleidiai = false;
#endif
    const bool opencl_available = sd_opencl_runtime_available();
    const bool hexagon_available = sd_hexagon_runtime_available();
#if defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON
    const bool hexagon_built = true;
#else
    const bool hexagon_built = false;
#endif
    const int cores = std::max(1, sd_get_num_physical_cores());
    std::ostringstream out;
    out << "{\"ok\":true,"
        << "\"arch\":\"" << arch << "\","
        << "\"physicalCores\":" << cores << ","
        << "\"recommendedThreads\":" << std::max(1, std::min(cores, 6)) << ","
        << "\"neon\":" << json_bool(neon) << ","
        << "\"openMp\":" << json_bool(openmp) << ","
        << "\"kleidiAi\":" << json_bool(kleidiai) << ","
        << "\"gpu\":" << json_bool(opencl_available) << ","
        << "\"hexagonBuilt\":" << json_bool(hexagon_built) << ","
        << "\"hexagonAvailable\":" << json_bool(hexagon_available) << ","
        << "\"hexagonProbeNote\":\"" << escape_json(g_hexagon_probe_note) << "\","
        << "\"gpuBackend\":\"" << (hexagon_available ? "Hexagon-HTP" : (opencl_available ? "OpenCL" : "CPU-only")) << "\","
        << "\"gpuRuntimeEnabled\":" << json_bool(opencl_available || hexagon_available) << ","
        << "\"runtimeBackend\":\"" << sd_runtime_backend_label() << "\","
        << "\"gpuRuntimeNote\":\"" << (hexagon_available ? "Qualcomm Hexagon HTP active" : (opencl_available ? "Adreno/OpenCL runtime active" : "")) << "\","
        << "\"systemInfo\":\"" << escape_json(sd_get_system_info()) << "\"}";
    return out.str();
}

void set_progress_from_sd_log(const char *text) {
    if (text == nullptr || text[0] == '\0') {
        return;
    }

    const std::string message(text);
    const std::string lower = lower_copy(message);
    if (contains(lower, "running in v-prediction edm mode")) {
        observed_prediction().store(EDM_V_PRED, std::memory_order_relaxed);
    } else if (contains(lower, "running in v-prediction mode")) {
        observed_prediction().store(V_PRED, std::memory_order_relaxed);
    } else if (contains(lower, "running in eps-prediction mode")) {
        observed_prediction().store(EPS_PRED, std::memory_order_relaxed);
    } else if (contains(lower, "running in flux2 flow mode")) {
        observed_prediction().store(FLUX2_FLOW_PRED, std::memory_order_relaxed);
    } else if (contains(lower, "running in flux flow mode")) {
        observed_prediction().store(FLUX_FLOW_PRED, std::memory_order_relaxed);
    } else if (contains(lower, "running in qwen image 2.1 flow mode") ||
               contains(lower, "running in flow mode") ||
               contains(lower, "running in ltxav flow mode")) {
        observed_prediction().store(FLOW_PRED, std::memory_order_relaxed);
    }
    if (!g_generation_active.load(std::memory_order_relaxed)) return;
    if (contains(lower, "get_learned_condition")) {
        set_progress_stage("conditioning", "running native text conditioning");
    } else if (contains(lower, "encode_first_stage")) {
        set_progress_stage("encoding", "encoding the native input latent");
    } else if (contains(lower, "decode_first_stage") ||
               contains(lower, "decode image") ||
               contains(lower, "decoding")) {
        set_progress_stage("decoding", "decoding the native image output");
    } else if (contains(lower, "generating image") ||
               contains(lower, "denoise") ||
               contains(lower, "sample")) {
        set_progress_stage("sampling", "running native diffusion sampling");
    } else if (contains(lower, "generate_image")) {
        set_progress_stage("preparing", "preparing native image generation");
    } else if (contains(lower, "loading") ||
               contains(lower, "load ") ||
               contains(lower, "model") ||
               contains(lower, "vae") ||
               contains(lower, "clip") ||
               contains(lower, "t5") ||
               contains(lower, "llm")) {
        set_progress_stage("loading", "loading native model components");
    }
}

std::string safe_sd_runtime_message(sd_log_level_t level, const char *text) {
    const std::string lower = lower_copy(text == nullptr ? "" : text);
    const char *severity = level == SD_LOG_ERROR ? "error" : "warning";
    if (contains(lower, "cancel")) {
        return std::string("native runtime ") + severity + ": operation cancelled";
    }
    if (contains(lower, "out of memory") || contains(lower, "alloc") ||
        contains(lower, "buffer")) {
        return std::string("native runtime ") + severity + ": memory allocation failed";
    }
    if (contains(lower, "backend") || contains(lower, "vulkan") ||
        contains(lower, "opencl")) {
        return std::string("native runtime ") + severity + ": backend initialization failed";
    }
    if (contains(lower, "token") || contains(lower, "condition") ||
        contains(lower, "clip") || contains(lower, "t5") || contains(lower, "llm")) {
        return std::string("native runtime ") + severity + ": text conditioning failed";
    }
    if (contains(lower, "vae") || contains(lower, "decode") ||
        contains(lower, "encode_first_stage")) {
        return std::string("native runtime ") + severity + ": image codec stage failed";
    }
    if (contains(lower, "lora")) {
        return std::string("native runtime ") + severity + ": LoRA application failed";
    }
    if (contains(lower, "control")) {
        return std::string("native runtime ") + severity + ": control conditioning failed";
    }
    if (contains(lower, "model") || contains(lower, "load") ||
        contains(lower, "file") || contains(lower, "mmap")) {
        return std::string("native runtime ") + severity + ": model loading failed";
    }
    if (contains(lower, "compute") || contains(lower, "sample") ||
        contains(lower, "denois")) {
        return std::string("native runtime ") + severity + ": model execution failed";
    }
    return std::string("native runtime reported a ") + severity;
}

void sd_log_callback(sd_log_level_t level, const char *text, void *) {
    set_progress_from_sd_log(text);
    if ((level == SD_LOG_ERROR || level == SD_LOG_WARN) && text != nullptr && text[0] != '\0') {
        const std::string message = safe_sd_runtime_message(level, text);
        set_last_sd_error(message);
#if defined(__ANDROID__)
        __android_log_print(
                level == SD_LOG_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN,
                "MCA-SD",
                "%s",
                message.c_str());
#else
        fprintf(stderr, "[MCA-SD] %s\n", message.c_str());
#endif
    }
}

} // namespace sd
} // namespace mca
