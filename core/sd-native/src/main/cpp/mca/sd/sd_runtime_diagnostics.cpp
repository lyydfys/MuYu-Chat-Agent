#include "mca/sd/sd_runtime_diagnostics.hpp"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <sstream>
#include <vector>

#if (defined(MCA_SD_OPENCL) && MCA_SD_OPENCL) || (defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON)
#include "ggml.h"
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

std::string sd_opencl_device_name() noexcept {
#if defined(MCA_SD_OPENCL) && MCA_SD_OPENCL
    static std::once_flag probe_once;
    static std::string resolved_name;
    std::call_once(probe_once, []() {
        ensure_hexagon_environment_and_preflight();
        // Upstream ggml_opencl_op_rms_norm_fused uses src0->view_offs for src1
        // (scale), corrupting RMSNorm on sliced QKV views (e.g., FLUX key_norm).
        setenv("GGML_OPENCL_DISABLE_FUSION", "1", 0);
        try {
            const size_t count = ggml_backend_dev_count();
            std::string device_list;
            for (size_t i = 0; i < count; ++i) {
                ggml_backend_dev_t dev = ggml_backend_dev_get(i);
                if (dev == nullptr) continue;
                const char* name = ggml_backend_dev_name(dev);
                if (name == nullptr) continue;
                if (!device_list.empty()) device_list += ",";
                device_list += name;
                const enum ggml_backend_dev_type type = ggml_backend_dev_type(dev);
                if (type != GGML_BACKEND_DEVICE_TYPE_GPU &&
                    type != GGML_BACKEND_DEVICE_TYPE_IGPU) {
                    continue;
                }
                if (resolved_name.empty() &&
                    lower_copy(std::string(name)).find("opencl") != std::string::npos) {
                    const char* desc = ggml_backend_dev_description(dev);
                    const std::string lower_desc = desc != nullptr ? lower_copy(std::string(desc)) : std::string();
                    const bool is_supported_opencl_vendor =
                        lower_desc.empty() ||
                        lower_desc.find("adreno") != std::string::npos ||
                        lower_desc.find("qualcomm") != std::string::npos ||
                        lower_desc.find("intel") != std::string::npos;
                    if (is_supported_opencl_vendor) {
                        resolved_name = name;
                    }
                }
            }
#if defined(__ANDROID__)
            __android_log_print(
                    ANDROID_LOG_INFO,
                    "MCA-SD",
                    "ggml backend probe devices=[%s] resolved_opencl=[%s]",
                    device_list.c_str(),
                    resolved_name.c_str());
#endif
        } catch (...) {
            resolved_name.clear();
        }
    });
    return resolved_name;
#else
    return {};
#endif
}

bool sd_opencl_runtime_available() noexcept {
    return !sd_opencl_device_name().empty();
}

std::string sd_vulkan_device_name() noexcept {
#if defined(MCA_SD_VULKAN) && MCA_SD_VULKAN
    static std::once_flag probe_once;
    static std::string resolved_name;
    std::call_once(probe_once, []() {
        try {
            const size_t count = ggml_backend_dev_count();
            std::string device_list;
            for (size_t i = 0; i < count; ++i) {
                ggml_backend_dev_t dev = ggml_backend_dev_get(i);
                if (dev == nullptr) continue;
                const char* name = ggml_backend_dev_name(dev);
                if (name == nullptr) continue;
                if (!device_list.empty()) device_list += ",";
                device_list += name;
                const enum ggml_backend_dev_type type = ggml_backend_dev_type(dev);
                if (type != GGML_BACKEND_DEVICE_TYPE_GPU &&
                    type != GGML_BACKEND_DEVICE_TYPE_IGPU) {
                    continue;
                }
                const std::string lower = lower_copy(std::string(name));
                if (lower.rfind("vulkan", 0) == 0 || lower.find("vulkan") != std::string::npos) {
                    ggml_backend_t vk = ggml_backend_dev_init(dev, nullptr);
                    if (vk != nullptr) {
                        resolved_name = name;
                        ggml_backend_free(vk);
                        break;
                    }
                }
            }
#if defined(__ANDROID__)
            __android_log_print(
                    ANDROID_LOG_INFO,
                    "MCA-SD",
                    "ggml vulkan probe devices=[%s] resolved_vulkan=[%s]",
                    device_list.c_str(),
                    resolved_name.c_str());
#endif
        } catch (...) {
            resolved_name.clear();
        }
    });
    return resolved_name;
#else
    return {};
#endif
}

bool sd_vulkan_runtime_available() noexcept {
    return !sd_vulkan_device_name().empty();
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

bool sd_hexagon_supports_diffusion_ops(std::string* missing_op_out) noexcept {
#if defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON
    if (!sd_hexagon_runtime_available()) {
        if (missing_op_out != nullptr) {
            *missing_op_out = "hexagon_unavailable";
        }
        return false;
    }
    static std::once_flag probe_once;
    static bool supported = false;
    static std::string missing_op;
    std::call_once(probe_once, []() {
        try {
            ggml_backend_dev_t htp_dev = nullptr;
            const size_t count = ggml_backend_dev_count();
            for (size_t i = 0; i < count; ++i) {
                ggml_backend_dev_t dev = ggml_backend_dev_get(i);
                if (dev == nullptr) continue;
                const char* name = ggml_backend_dev_name(dev);
                if (name == nullptr) continue;
                const std::string lower = lower_copy(std::string(name));
                if (lower.rfind("htp", 0) == 0 || lower.find("hexagon") != std::string::npos) {
                    htp_dev = dev;
                    break;
                }
            }
            if (htp_dev == nullptr) {
                missing_op = "hexagon_device_missing";
                return;
            }
            struct ggml_init_params init_params{};
            init_params.mem_size = 64u * ggml_tensor_overhead() + 4096u;
            init_params.mem_buffer = nullptr;
            init_params.no_alloc = true;
            ggml_context* ctx = ggml_init(init_params);
            if (ctx == nullptr) {
                missing_op = "ggml_init_failed";
                return;
            }
            ggml_tensor* a = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 64, 64, 4, 1);
            ggml_tensor* b = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 64, 64, 4, 1);
            ggml_tensor* probes[] = {
                ggml_concat(ctx, a, b, 2),
                ggml_pad(ctx, a, 1, 0, 0, 0),
                ggml_norm(ctx, a, 1e-6f),
            };
            supported = true;
            for (ggml_tensor* probe : probes) {
                if (probe != nullptr && !ggml_backend_dev_supports_op(htp_dev, probe)) {
                    supported = false;
                    const char* op_name = ggml_op_name(probe->op);
                    missing_op = op_name != nullptr ? op_name : "unknown";
                    break;
                }
            }
            ggml_free(ctx);
        } catch (...) {
            supported = false;
            missing_op = "probe_exception";
        }
    });
    if (!supported && missing_op_out != nullptr) {
        *missing_op_out = missing_op;
    }
    return supported;
#else
    if (missing_op_out != nullptr) {
        *missing_op_out = "hexagon_not_built";
    }
    return false;
#endif
}

bool sd_opencl_supports_esrgan_ops(std::string* missing_op_out) noexcept {
#if defined(MCA_SD_OPENCL) && MCA_SD_OPENCL
    if (!sd_opencl_runtime_available()) {
        if (missing_op_out != nullptr) {
            *missing_op_out = "opencl_unavailable";
        }
        return false;
    }
    static std::once_flag probe_once;
    static bool supported = false;
    static std::string missing_op;
    std::call_once(probe_once, []() {
        try {
            const std::string device_name = sd_opencl_device_name();
            ggml_backend_dev_t ocl_dev = ggml_backend_dev_by_name(device_name.c_str());
            if (ocl_dev == nullptr) {
                missing_op = "opencl_device_missing";
                return;
            }
            struct ggml_init_params init_params{};
            init_params.mem_size = 128u * ggml_tensor_overhead() + 4096u;
            init_params.mem_buffer = nullptr;
            init_params.no_alloc = true;
            ggml_context* ctx = ggml_init(init_params);
            if (ctx == nullptr) {
                missing_op = "ggml_init_failed";
                return;
            }
            ggml_tensor* x = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 16, 16, 4, 1);
            ggml_tensor* x2 = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 16, 16, 4, 1);
            ggml_tensor* w_f16 = ggml_new_tensor_4d(ctx, GGML_TYPE_F16, 3, 3, 4, 4);
            ggml_tensor* m_a_f16 = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 36, 16);
            ggml_tensor* m_b_f16 = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 36, 4);
            ggml_tensor* probes[] = {
                ggml_leaky_relu(ctx, x, 0.2f, true),
                ggml_concat(ctx, x, x2, 2),
                ggml_scale(ctx, x, 0.2f),
                ggml_add(ctx, x, x2),
                ggml_upscale(ctx, x, 2, GGML_SCALE_MODE_NEAREST),
                ggml_im2col(ctx, w_f16, x, 1, 1, 1, 1, 1, 1, true, GGML_TYPE_F16),
                ggml_mul_mat(ctx, m_a_f16, m_b_f16),
            };
            supported = true;
            for (ggml_tensor* probe : probes) {
                if (probe != nullptr && !ggml_backend_dev_supports_op(ocl_dev, probe)) {
                    supported = false;
                    const char* op_name = ggml_op_name(probe->op);
                    missing_op = op_name != nullptr ? op_name : "unknown";
                    break;
                }
            }
#if defined(__ANDROID__)
            __android_log_print(
                    ANDROID_LOG_INFO,
                    "MCA-SD",
                    "opencl esrgan op probe supported=%d missing=[%s]",
                    supported ? 1 : 0,
                    missing_op.c_str());
#endif
            ggml_free(ctx);
        } catch (...) {
            supported = false;
            missing_op = "probe_exception";
        }
    });
    if (!supported && missing_op_out != nullptr) {
        *missing_op_out = missing_op;
    }
    return supported;
#else
    if (missing_op_out != nullptr) {
        *missing_op_out = "opencl_not_built";
    }
    return false;
#endif
}

bool sd_vulkan_supports_esrgan_ops(std::string* missing_op_out) noexcept {
#if defined(MCA_SD_VULKAN) && MCA_SD_VULKAN
    if (!sd_vulkan_runtime_available()) {
        if (missing_op_out != nullptr) {
            *missing_op_out = "vulkan_unavailable";
        }
        return false;
    }
    static std::once_flag probe_once;
    static bool supported = false;
    static std::string missing_op;
    std::call_once(probe_once, []() {
        try {
            const std::string device_name = sd_vulkan_device_name();
            ggml_backend_dev_t vk_dev = ggml_backend_dev_by_name(device_name.c_str());
            if (vk_dev == nullptr) {
                missing_op = "vulkan_device_missing";
                return;
            }
            struct ggml_init_params init_params{};
            init_params.mem_size = 128u * ggml_tensor_overhead() + 4096u;
            init_params.mem_buffer = nullptr;
            init_params.no_alloc = true;
            ggml_context* ctx = ggml_init(init_params);
            if (ctx == nullptr) {
                missing_op = "ggml_init_failed";
                return;
            }
            ggml_tensor* x = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 16, 16, 4, 1);
            ggml_tensor* x2 = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 16, 16, 4, 1);
            ggml_tensor* w_f16 = ggml_new_tensor_4d(ctx, GGML_TYPE_F16, 3, 3, 4, 4);
            ggml_tensor* m_a_f16 = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 36, 16);
            ggml_tensor* m_b_f16 = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 36, 4);
            ggml_tensor* probes[] = {
                ggml_leaky_relu(ctx, x, 0.2f, true),
                ggml_concat(ctx, x, x2, 2),
                ggml_scale(ctx, x, 0.2f),
                ggml_add(ctx, x, x2),
                ggml_upscale(ctx, x, 2, GGML_SCALE_MODE_NEAREST),
                ggml_im2col(ctx, w_f16, x, 1, 1, 1, 1, 1, 1, true, GGML_TYPE_F16),
                ggml_mul_mat(ctx, m_a_f16, m_b_f16),
            };
            supported = true;
            for (ggml_tensor* probe : probes) {
                if (probe != nullptr && !ggml_backend_dev_supports_op(vk_dev, probe)) {
                    supported = false;
                    const char* op_name = ggml_op_name(probe->op);
                    missing_op = op_name != nullptr ? op_name : "unknown";
                    break;
                }
            }
#if defined(__ANDROID__)
            __android_log_print(
                    ANDROID_LOG_INFO,
                    "MCA-SD",
                    "vulkan esrgan op probe supported=%d missing=[%s]",
                    supported ? 1 : 0,
                    missing_op.c_str());
#endif
            ggml_free(ctx);
        } catch (...) {
            supported = false;
            missing_op = "probe_exception";
        }
    });
    if (!supported && missing_op_out != nullptr) {
        *missing_op_out = missing_op;
    }
    return supported;
#else
    if (missing_op_out != nullptr) {
        *missing_op_out = "vulkan_not_built";
    }
    return false;
#endif
}

#if defined(MCA_SD_OPENCL) && MCA_SD_OPENCL
namespace {
std::string probe_opencl_vs_cpu_parity_json(const std::string& opencl_name) noexcept {
    if (opencl_name.empty()) {
        return "{\"error\":\"no_opencl_device\"}";
    }
    try {
        ggml_backend_dev_t ocl_dev = ggml_backend_dev_by_name(opencl_name.c_str());
        ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        if (ocl_dev == nullptr || cpu_dev == nullptr) {
            return "{\"error\":\"missing_backend_dev\"}";
        }
        ggml_backend_t ocl = ggml_backend_dev_init(ocl_dev, nullptr);
        ggml_backend_t cpu = ggml_backend_dev_init(cpu_dev, nullptr);
        if (ocl == nullptr || cpu == nullptr) {
            if (ocl) ggml_backend_free(ocl);
            if (cpu) ggml_backend_free(cpu);
            return "{\"error\":\"backend_init_failed\"}";
        }

        auto run_probe = [&](const char* label, auto&& build_fn) -> std::string {
            auto run_one = [&](ggml_backend_t bk, std::vector<float>& out_vals, bool offload_q4_weights) -> bool {
                ggml_init_params p{512u * 1024u, nullptr, true};
                ggml_context* ctx = ggml_init(p);
                std::vector<std::pair<ggml_tensor*, std::vector<uint8_t>>> init_data;
                std::vector<std::pair<ggml_tensor*, std::vector<uint8_t>>> weight_data;
                ggml_tensor* out = build_fn(ctx, init_data, weight_data);
                ggml_cgraph* gf = ggml_new_graph(ctx);
                ggml_build_forward_expand(gf, out);
                ggml_backend_buffer_t buf = ggml_backend_alloc_ctx_tensors(ctx, bk);
                if (buf == nullptr) {
                    ggml_free(ctx);
                    return false;
                }
                ggml_backend_buffer_set_usage(buf, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
                if (offload_q4_weights && bk == ocl && !weight_data.empty()) {
                    // Also allocate staging params on CPU then copy to OpenCL like GGMLRunner::offload_all_params
                    ggml_init_params cp{64u * 1024u, nullptr, true};
                    ggml_context* cctx = ggml_init(cp);
                    std::vector<std::pair<ggml_tensor*, ggml_tensor*>> copies;
                    for (auto& wd : weight_data) {
                        ggml_tensor* ct = ggml_dup_tensor(cctx, wd.first);
                        copies.push_back({ct, wd.first});
                    }
                    ggml_backend_buffer_t cbuf = ggml_backend_alloc_ctx_tensors(cctx, cpu);
                    for (size_t i = 0; i < copies.size(); ++i) {
                        ggml_backend_tensor_set(copies[i].first, weight_data[i].second.data(), 0, weight_data[i].second.size());
                        ggml_backend_tensor_copy(copies[i].first, copies[i].second);
                    }
                    ggml_backend_buffer_free(cbuf);
                    ggml_free(cctx);
                } else {
                    for (auto& wd : weight_data) {
                        ggml_backend_tensor_set(wd.first, wd.second.data(), 0, wd.second.size());
                    }
                }
                for (auto& id : init_data) {
                    ggml_backend_tensor_set(id.first, id.second.data(), 0, id.second.size());
                }
                const ggml_status st = ggml_backend_graph_compute(bk, gf);
                if (st == GGML_STATUS_SUCCESS) {
                    out_vals.resize(ggml_nelements(out));
                    ggml_backend_tensor_get(out, out_vals.data(), 0, out_vals.size() * sizeof(float));
                }
                ggml_backend_buffer_free(buf);
                ggml_free(ctx);
                return st == GGML_STATUS_SUCCESS;
            };

            std::vector<float> cpu_v, ocl_v;
            const bool ok_c = run_one(cpu, cpu_v, false);
            const bool ok_o = run_one(ocl, ocl_v, true);
            double max_err = -1.0;
            size_t nan_count = 0;
            if (ok_c && ok_o && cpu_v.size() == ocl_v.size()) {
                max_err = 0.0;
                for (size_t i = 0; i < cpu_v.size(); ++i) {
                    if (!std::isfinite(ocl_v[i])) {
                        ++nan_count;
                        continue;
                    }
                    double d = std::abs(static_cast<double>(cpu_v[i]) - static_cast<double>(ocl_v[i]));
                    if (d > max_err) max_err = d;
                }
            }
            __android_log_print(ANDROID_LOG_INFO, "MCA-SD",
                                "opencl_parity probe=%s ok_c=%d ok_o=%d max_err=%.6f nan=%zu",
                                label, ok_c ? 1 : 0, ok_o ? 1 : 0, max_err, nan_count);
            std::ostringstream s;
            s << "\"" << label << "\":{\"okC\":" << (ok_c ? "true" : "false")
              << ",\"okO\":" << (ok_o ? "true" : "false")
              << ",\"maxErr\":" << max_err
              << ",\"nan\":" << nan_count << "}";
            return s.str();
        };

        auto make_f32 = [](int n, float scale, float phase) {
            std::vector<uint8_t> b(n * sizeof(float));
            float* f = reinterpret_cast<float*>(b.data());
            for (int i = 0; i < n; ++i) {
                f[i] = scale * std::sin((i + 1) * 0.137f + phase);
            }
            return b;
        };
        auto make_f16 = [](int n, float scale, float phase) {
            std::vector<float> tmp(n);
            for (int i = 0; i < n; ++i) tmp[i] = scale * std::cos((i + 1) * 0.091f + phase);
            std::vector<uint8_t> b(n * sizeof(ggml_fp16_t));
            ggml_fp32_to_fp16_row(tmp.data(), reinterpret_cast<ggml_fp16_t*>(b.data()), n);
            return b;
        };
        auto make_q4_0 = [](int k, int m) {
            std::vector<float> tmp(k * m);
            for (int i = 0; i < k * m; ++i) tmp[i] = 0.05f * std::sin((i + 1) * 0.073f);
            std::vector<uint8_t> b(ggml_row_size(GGML_TYPE_Q4_0, k) * m);
            std::vector<float> im(k, 1.0f);
            ggml_quantize_chunk(GGML_TYPE_Q4_0, tmp.data(), b.data(), 0, m, k, im.data());
            return b;
        };

        std::ostringstream res;
        res << "{";
        res << run_probe("q4_512x64", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, 512, 512);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 512, 64);
            w.push_back({a, make_q4_0(512, 512)});
            in.push_back({b, make_f32(512 * 64, 0.5f, 0.3f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("q4_256x64", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, 256, 256);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 256, 64);
            w.push_back({a, make_q4_0(256, 256)});
            in.push_back({b, make_f32(256 * 64, 0.5f, 0.7f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("f16_128x64", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 128, 64);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 128, 64);
            w.push_back({a, make_f16(128 * 64, 0.4f, 0.2f)});
            in.push_back({b, make_f32(128 * 64, 0.5f, 0.9f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("rms_view4d", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* qkv = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 3072 * 3, 64, 1);
            ggml_tensor* scale = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 128);
            in.push_back({qkv, make_f32(3072 * 3 * 64, 0.5f, 0.1f)});
            w.push_back({scale, make_f32(128, 1.0f, 0.4f)});
            ggml_tensor* k = ggml_view_4d(ctx, qkv, 128, 24, 64, 1,
                                          qkv->nb[0] * 128, qkv->nb[1], qkv->nb[2], qkv->nb[0] * 3072);
            ggml_tensor* kn = ggml_rms_norm(ctx, k, 1e-6f);
            return ggml_mul(ctx, kn, scale);
        }) << ",";
        res << run_probe("attn_f32_24h", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* q = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 64, 24);
            ggml_tensor* k = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 64, 24);
            ggml_tensor* v = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 64, 128, 24);
            in.push_back({q, make_f32(128 * 64 * 24, 0.2f, 0.1f)});
            in.push_back({k, make_f32(128 * 64 * 24, 0.2f, 0.5f)});
            in.push_back({v, make_f32(64 * 128 * 24, 0.2f, 0.8f)});
            ggml_tensor* kq = ggml_mul_mat(ctx, k, q);
            ggml_mul_mat_set_prec(kq, GGML_PREC_F32);
            kq = ggml_scale_inplace(ctx, kq, 1.0f / std::sqrt(128.0f));
            kq = ggml_soft_max_inplace(ctx, kq);
            return ggml_mul_mat(ctx, v, kq);
        }) << ",";
        res << run_probe("norm_modulate", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* x = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 512, 64, 1);
            ggml_tensor* sc = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 512, 1, 1);
            ggml_tensor* sh = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 512, 1, 1);
            in.push_back({x, make_f32(512 * 64, 0.6f, 0.2f)});
            in.push_back({sc, make_f32(512, 0.3f, 0.5f)});
            in.push_back({sh, make_f32(512, 0.1f, 0.9f)});
            ggml_tensor* n = ggml_norm(ctx, x, 1e-6f);
            return ggml_add(ctx, ggml_mul(ctx, n, sc), sh);
        }) << ",";
        res << run_probe("rope_flux", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            // Mirrors Rope::apply_rope in third_party/stable-diffusion.cpp/src/rope.hpp
            ggml_tensor* x = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 128, 4, 16, 1);
            ggml_tensor* pe = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 2, 2, 64, 16);
            in.push_back({x, make_f32(128 * 4 * 16, 0.5f, 0.2f)});
            in.push_back({pe, make_f32(2 * 2 * 64 * 16, 0.7f, 0.4f)});
            ggml_tensor* xp = ggml_cont(ctx, ggml_permute(ctx, x, 0, 2, 1, 3));
            xp = ggml_reshape_4d(ctx, xp, 2, 64, 16, 4);
            xp = ggml_cont(ctx, ggml_permute(ctx, xp, 3, 0, 1, 2));
            const int64_t off = xp->nb[2] * xp->ne[2];
            ggml_tensor* x0 = ggml_view_3d(ctx, xp, xp->ne[0], xp->ne[1], xp->ne[2], xp->nb[1], xp->nb[2], 0);
            ggml_tensor* x1 = ggml_view_3d(ctx, xp, xp->ne[0], xp->ne[1], xp->ne[2], xp->nb[1], xp->nb[2], off);
            x0 = ggml_reshape_4d(ctx, x0, 1, x0->ne[0], x0->ne[1], x0->ne[2]);
            x1 = ggml_reshape_4d(ctx, x1, 1, x1->ne[0], x1->ne[1], x1->ne[2]);
            ggml_tensor* tx = ggml_new_tensor_4d(ctx, x0->type, 2, x0->ne[1], x0->ne[2], x0->ne[3]);
            x0 = ggml_repeat(ctx, x0, tx);
            x1 = ggml_repeat(ctx, x1, tx);
            ggml_tensor* pep = ggml_cont(ctx, ggml_permute(ctx, pe, 3, 0, 1, 2));
            const int64_t poff = pep->nb[2] * pep->ne[2];
            ggml_tensor* p0 = ggml_view_3d(ctx, pep, pep->ne[0], pep->ne[1], pep->ne[2], pep->nb[1], pep->nb[2], 0);
            ggml_tensor* p1 = ggml_view_3d(ctx, pep, pep->ne[0], pep->ne[1], pep->ne[2], pep->nb[1], pep->nb[2], poff);
            ggml_tensor* xo = ggml_add_inplace(ctx, ggml_mul(ctx, x0, p0), ggml_mul(ctx, x1, p1));
            return ggml_reshape_3d(ctx, xo, 128, 16, 4);
        }) << ",";
        res << run_probe("swiglu_concat", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* qkv_mlp = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128 + 256, 16, 1);
            in.push_back({qkv_mlp, make_f32((128 + 256) * 16, 0.8f, 0.3f)});
            ggml_tensor* attn = ggml_view_3d(ctx, qkv_mlp, 128, 16, 1, qkv_mlp->nb[1], qkv_mlp->nb[2], 0);
            ggml_tensor* mlp = ggml_view_3d(ctx, qkv_mlp, 256, 16, 1, qkv_mlp->nb[1], qkv_mlp->nb[2], 128 * qkv_mlp->nb[0]);
            ggml_tensor* gate = ggml_view_3d(ctx, mlp, 128, 16, 1, mlp->nb[1], mlp->nb[2], 0);
            ggml_tensor* up = ggml_view_3d(ctx, mlp, 128, 16, 1, mlp->nb[1], mlp->nb[2], 128 * mlp->nb[0]);
            gate = ggml_silu_inplace(ctx, ggml_cont(ctx, gate));
            ggml_tensor* act = ggml_mul(ctx, up, gate);
            return ggml_concat(ctx, ggml_cont(ctx, attn), act, 0);
        }) << ",";
        res << run_probe("q4_3072x1024", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, 3072, 3072);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1024);
            w.push_back({a, make_q4_0(3072, 3072)});
            in.push_back({b, make_f32(3072 * 1024, 0.35f, 0.3f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("q4_3072x1", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, 3072, 3072);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1);
            w.push_back({a, make_q4_0(3072, 3072)});
            in.push_back({b, make_f32(3072, 0.4f, 0.7f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("q4_9216x3072", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, 3072, 9216);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1024);
            w.push_back({a, make_q4_0(3072, 9216)});
            in.push_back({b, make_f32(3072 * 1024, 0.3f, 0.2f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("q4_12288x64", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, 12288, 3072);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 12288, 64);
            w.push_back({a, make_q4_0(12288, 3072)});
            in.push_back({b, make_f32(12288 * 64, 0.25f, 0.5f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("f16_3072x1", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 3072, 3072);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1);
            w.push_back({a, make_f16(3072 * 3072, 0.35f, 0.4f)});
            in.push_back({b, make_f32(3072, 0.4f, 0.9f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("f16_64x1024", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 64, 3072);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 64, 1024);
            w.push_back({a, make_f16(64 * 3072, 0.4f, 0.1f)});
            in.push_back({b, make_f32(64 * 1024, 0.5f, 0.6f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("f16_3072x1024", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* a = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 3072, 128);
            ggml_tensor* b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1024);
            w.push_back({a, make_f16(3072 * 128, 0.4f, 0.3f)});
            in.push_back({b, make_f32(3072 * 1024, 0.5f, 0.8f)});
            return ggml_mul_mat(ctx, a, b);
        }) << ",";
        res << run_probe("attn_1536_h4", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* q = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 1536, 4);
            ggml_tensor* k = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 1536, 4);
            ggml_tensor* v = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 1536, 128, 4);
            in.push_back({q, make_f32(128 * 1536 * 4, 0.2f, 0.1f)});
            in.push_back({k, make_f32(128 * 1536 * 4, 0.2f, 0.5f)});
            in.push_back({v, make_f32(1536 * 128 * 4, 0.2f, 0.8f)});
            ggml_tensor* kq = ggml_mul_mat(ctx, k, q);
            kq = ggml_soft_max_ext(ctx, kq, nullptr, 1.0f / std::sqrt(128.0f), 0.0f);
            return ggml_mul_mat(ctx, v, kq);
        }) << ",";
        res << run_probe("attn_768_h24", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* q = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 768, 24);
            ggml_tensor* k = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 768, 24);
            ggml_tensor* v = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 768, 128, 24);
            in.push_back({q, make_f32(128 * 768 * 24, 0.2f, 0.2f)});
            in.push_back({k, make_f32(128 * 768 * 24, 0.2f, 0.6f)});
            in.push_back({v, make_f32(768 * 128 * 24, 0.2f, 0.9f)});
            ggml_tensor* kq = ggml_mul_mat(ctx, k, q);
            kq = ggml_soft_max_ext(ctx, kq, nullptr, 1.0f / std::sqrt(128.0f), 0.0f);
            return ggml_mul_mat(ctx, v, kq);
        }) << ",";
        res << run_probe("norm_3072x1024", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* x = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1024);
            ggml_tensor* sc = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1);
            ggml_tensor* sh = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1);
            in.push_back({x, make_f32(3072 * 1024, 0.7f, 0.2f)});
            in.push_back({sc, make_f32(3072, 0.3f, 0.5f)});
            in.push_back({sh, make_f32(3072, 0.1f, 0.9f)});
            ggml_tensor* n = ggml_norm(ctx, x, 1e-6f);
            return ggml_add(ctx, ggml_mul(ctx, n, sc), sh);
        }) << ",";
        res << run_probe("rms_3072_view", [&](ggml_context* ctx, auto& in, auto& w) {
            ggml_tensor* qkv = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 9216, 1536, 1);
            ggml_tensor* scale = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 128);
            in.push_back({qkv, make_f32(9216 * 1536, 0.5f, 0.1f)});
            w.push_back({scale, make_f32(128, 1.0f, 0.4f)});
            ggml_tensor* q = ggml_view_4d(ctx, qkv, 128, 24, 1536, 1,
                128 * qkv->nb[0], 3072 * qkv->nb[0], qkv->nb[2], 0);
            ggml_tensor* k = ggml_view_4d(ctx, qkv, 128, 24, 1536, 1,
                128 * qkv->nb[0], 3072 * qkv->nb[0], qkv->nb[2], 3072 * qkv->nb[0]);
            ggml_tensor* kn = ggml_mul(ctx, ggml_rms_norm(ctx, k, 1e-6f), scale);
            return ggml_add(ctx, q, kn);
        }) << ",";
        res << run_probe("concat_slice_1536", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* txt = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 512);
            ggml_tensor* img = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 3072, 1024);
            in.push_back({txt, make_f32(3072 * 512, 0.5f, 0.1f)});
            in.push_back({img, make_f32(3072 * 1024, 0.6f, 0.7f)});
            ggml_tensor* cat = ggml_concat(ctx, txt, img, 1);
            ggml_tensor* sl = ggml_view_2d(ctx, cat, 3072, 1024, cat->nb[1], 512 * cat->nb[1]);
            return ggml_cont(ctx, sl);
        }) << ",";
        res << run_probe("flash_attn_1536_f32", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* q = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 1536, 24);
            ggml_tensor* k = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 1536, 24);
            ggml_tensor* v = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 1536, 24);
            in.push_back({q, make_f32(128 * 1536 * 24, 0.25f, 0.1f)});
            in.push_back({k, make_f32(128 * 1536 * 24, 0.25f, 0.5f)});
            in.push_back({v, make_f32(128 * 1536 * 24, 0.25f, 0.8f)});
            ggml_tensor* qp = ggml_permute(ctx, q, 0, 2, 1, 3);
            ggml_tensor* kp = ggml_permute(ctx, k, 0, 2, 1, 3);
            ggml_tensor* vp = ggml_permute(ctx, v, 0, 2, 1, 3);
            // ggml_flash_attn_ext expects [D, N, H, B]
            ggml_tensor* out = ggml_flash_attn_ext(ctx,
                ggml_cont(ctx, ggml_permute(ctx, qp, 0, 2, 1, 3)),
                ggml_cont(ctx, ggml_permute(ctx, kp, 0, 2, 1, 3)),
                ggml_cont(ctx, ggml_permute(ctx, vp, 0, 2, 1, 3)),
                nullptr, 1.0f / std::sqrt(128.0f), 0.0f, 0.0f);
            ggml_flash_attn_ext_set_prec(out, GGML_PREC_F32);
            return out;
        }) << ",";
        res << run_probe("flash_attn_1536_f16", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* q = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 24, 1536);
            ggml_tensor* k = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 24, 1536);
            ggml_tensor* v = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 128, 24, 1536);
            in.push_back({q, make_f32(128 * 24 * 1536, 0.25f, 0.2f)});
            in.push_back({k, make_f32(128 * 24 * 1536, 0.25f, 0.6f)});
            in.push_back({v, make_f32(128 * 24 * 1536, 0.25f, 0.9f)});
            ggml_tensor* qp = ggml_permute(ctx, q, 0, 2, 1, 3);
            ggml_tensor* kp = ggml_cast(ctx, ggml_permute(ctx, k, 0, 2, 1, 3), GGML_TYPE_F16);
            ggml_tensor* vp = ggml_cast(ctx, ggml_permute(ctx, v, 0, 2, 1, 3), GGML_TYPE_F16);
            ggml_tensor* out = ggml_flash_attn_ext(ctx, qp, kp, vp, nullptr, 1.0f / std::sqrt(128.0f), 0.0f, 0.0f);
            ggml_flash_attn_ext_set_prec(out, GGML_PREC_F32);
            return out;
        }) << ",";
        res << run_probe("timestep_gelu_silu", [&](ggml_context* ctx, auto& in, auto& w) {
            (void)w;
            ggml_tensor* t = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 1);
            ggml_tensor* x = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 256, 64);
            in.push_back({t, make_f32(1, 500.0f, 0.1f)});
            in.push_back({x, make_f32(256 * 64, 0.7f, 0.3f)});
            ggml_tensor* te = ggml_timestep_embedding(ctx, t, 256, 10000);
            ggml_tensor* s = ggml_silu(ctx, ggml_add(ctx, x, te));
            return ggml_gelu(ctx, s);
        });
        res << "}";
        ggml_backend_free(ocl);
        ggml_backend_free(cpu);
        return res.str();
    } catch (...) {
        return "{\"error\":\"probe_exception\"}";
    }
}
} // namespace
#endif

const char* sd_runtime_backend_label() noexcept {
    if (sd_hexagon_runtime_available()) return "hexagon";
    if (sd_opencl_runtime_available()) return "opencl";
    if (sd_vulkan_runtime_available()) return "vulkan";
    return "cpu";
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
    const bool vulkan_available = sd_vulkan_runtime_available();
#if defined(MCA_SD_VULKAN) && MCA_SD_VULKAN
    const bool vulkan_built = true;
#else
    const bool vulkan_built = false;
#endif
    const bool hexagon_available = sd_hexagon_runtime_available();
#if defined(MCA_SD_HEXAGON) && MCA_SD_HEXAGON
    const bool hexagon_built = true;
#else
    const bool hexagon_built = false;
#endif
    const int cores = std::max(1, sd_get_num_physical_cores());
    const char* gpu_backend = hexagon_available
            ? "Hexagon-HTP"
            : (opencl_available ? "OpenCL" : (vulkan_available ? "Vulkan" : "CPU-only"));
    const char* gpu_note = hexagon_available
            ? "Qualcomm Hexagon HTP active"
            : (opencl_available ? "Adreno/OpenCL runtime active"
                                : (vulkan_available ? "Vulkan GPU runtime active" : ""));
    std::ostringstream out;
    out << "{\"ok\":true,"
        << "\"arch\":\"" << arch << "\","
        << "\"physicalCores\":" << cores << ","
        << "\"recommendedThreads\":" << std::max(1, std::min(cores, 6)) << ","
        << "\"neon\":" << json_bool(neon) << ","
        << "\"openMp\":" << json_bool(openmp) << ","
        << "\"kleidiAi\":" << json_bool(kleidiai) << ","
        << "\"gpu\":" << json_bool(opencl_available || vulkan_available) << ","
        << "\"vulkanBuilt\":" << json_bool(vulkan_built) << ","
        << "\"vulkanAvailable\":" << json_bool(vulkan_available) << ","
        << "\"hexagonBuilt\":" << json_bool(hexagon_built) << ","
        << "\"hexagonAvailable\":" << json_bool(hexagon_available) << ","
        << "\"hexagonProbeNote\":\"" << escape_json(g_hexagon_probe_note) << "\","
        << "\"gpuBackend\":\"" << gpu_backend << "\","
        << "\"gpuRuntimeEnabled\":" << json_bool(opencl_available || vulkan_available || hexagon_available) << ","
        << "\"runtimeBackend\":\"" << sd_runtime_backend_label() << "\","
        << "\"gpuRuntimeNote\":\"" << gpu_note << "\","
#if defined(MCA_SD_OPENCL) && MCA_SD_OPENCL
        << "\"openclParity\":" << (std::getenv("MCA_PROBE_OPENCL_PARITY") != nullptr ? probe_opencl_vs_cpu_parity_json(sd_opencl_device_name()) : "null") << ","
#endif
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
    const bool indicates_failure =
        level == SD_LOG_ERROR ||
        contains(lower, "fail") ||
        contains(lower, "error") ||
        contains(lower, "out of memory") ||
        contains(lower, "oom") ||
        contains(lower, "cannot") ||
        contains(lower, "unable") ||
        contains(lower, "invalid") ||
        contains(lower, "abort");
    const char *severity = level == SD_LOG_ERROR ? "error" : "warning";
    if (contains(lower, "cancel")) {
        return std::string("native runtime ") + severity + ": operation cancelled";
    }
    if (contains(lower, "out of memory") || contains(lower, "alloc") ||
        contains(lower, "buffer")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": memory allocation failed" : ": buffer lifecycle notice");
    }
    if (contains(lower, "backend") || contains(lower, "vulkan") ||
        contains(lower, "opencl")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": backend initialization failed" : ": backend status notice");
    }
    if (contains(lower, "token") || contains(lower, "condition") ||
        contains(lower, "clip") || contains(lower, "t5") || contains(lower, "llm")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": text conditioning failed" : ": text conditioning notice");
    }
    if (contains(lower, "vae") || contains(lower, "decode") ||
        contains(lower, "encode_first_stage")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": image codec stage failed" : ": image codec notice");
    }
    if (contains(lower, "lora")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": LoRA application failed" : ": LoRA notice");
    }
    if (contains(lower, "control")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": control conditioning failed" : ": control conditioning notice");
    }
    if (contains(lower, "model") || contains(lower, "load") ||
        contains(lower, "file") || contains(lower, "mmap")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": model loading failed" : ": model loading notice");
    }
    if (contains(lower, "compute") || contains(lower, "sample") ||
        contains(lower, "denois")) {
        return std::string("native runtime ") + severity +
            (indicates_failure ? ": model execution failed" : ": model execution notice");
    }
    return std::string("native runtime reported a ") + severity;
}

void sd_log_callback(sd_log_level_t level, const char *text, void *) {
    set_progress_from_sd_log(text);
    if ((level == SD_LOG_ERROR || level == SD_LOG_WARN) && text != nullptr && text[0] != '\0') {
        const std::string lower = lower_copy(text);
        const bool indicates_failure =
            level == SD_LOG_ERROR ||
            contains(lower, "fail") ||
            contains(lower, "error") ||
            contains(lower, "out of memory") ||
            contains(lower, "oom") ||
            contains(lower, "cannot") ||
            contains(lower, "unable") ||
            contains(lower, "invalid") ||
            contains(lower, "abort");
        const std::string message = safe_sd_runtime_message(level, text);
        if (indicates_failure) {
            set_last_sd_error(message);
        }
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
