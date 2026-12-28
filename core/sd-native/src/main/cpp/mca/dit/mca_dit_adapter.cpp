#include "mca_dit_api_v1.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <sstream>
#include <string>
#include <sys/utsname.h>
#include <vector>

#include "stable-diffusion.h"

#if defined(MCA_DIT_HAS_HEXAGON_INCS)
#include <AEEStdErr.h>
#include <remote.h>
#ifndef CDSP_DOMAIN_ID
#define CDSP_DOMAIN_ID 3
#endif
#endif

namespace {

using Clock = std::chrono::steady_clock;

template <size_t N>
void copy_str(char (&dst)[N], const std::string& src) {
    if (N == 0) return;
    const size_t n = std::min(N - 1, src.size());
    std::memcpy(dst, src.data(), n);
    dst[n] = '\0';
}

std::string safe_cstr(const char* p) {
    return p == nullptr ? std::string() : std::string(p);
}

std::string lower_ascii(std::string s) {
    for (char& ch : s) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return s;
}

bool contains_ci(const std::string& haystack, const std::string& needle) {
    return lower_ascii(haystack).find(lower_ascii(needle)) != std::string::npos;
}

struct RuntimeProbeState {
    bool probed = false;
    bool hexagon_built = false;
    bool hexagon_available = false;
    int32_t dsp_arch = 0;
    bool opencl_built = false;
    bool opencl_available = false;
    bool kleidiai_built = false;
    std::string htp_device_name;
    std::string opencl_device_name;
    std::string devices_csv;
    std::string probe_note;
};

RuntimeProbeState g_runtime_probe;
std::once_flag g_preflight_once;

void ensure_preflight_locked() {
#if defined(GGML_USE_HEXAGON)
    g_runtime_probe.hexagon_built = true;
#endif
#if defined(SD_USE_OPENCL) || defined(GGML_USE_OPENCL)
    g_runtime_probe.opencl_built = true;
#endif
#if defined(GGML_USE_CPU_KLEIDIAI)
    g_runtime_probe.kleidiai_built = true;
#endif

    // Ensure FastRPC points to our extracted nativeLibraryDir containing libggml-htp-mca-v*.so.
    Dl_info info{};
    if (dladdr(reinterpret_cast<const void*>(&mca_dit_abi_version), &info) != 0 &&
        info.dli_fname != nullptr) {
        std::string full_path(info.dli_fname);
        const size_t slash = full_path.find_last_of('/');
        if (slash != std::string::npos && slash > 0) {
            const std::string native_dir = full_path.substr(0, slash);
            auto prepend_env = [&](const char* env_name, const char* fallback_tail) {
                const char* existing = std::getenv(env_name);
                std::string next = native_dir;
                if (existing != nullptr && existing[0] != '\0') {
                    if (std::string(existing).find(native_dir) == std::string::npos) {
                        next += ";";
                        next += existing;
                    } else {
                        next = existing;
                    }
                } else if (fallback_tail != nullptr) {
                    next += ";";
                    next += fallback_tail;
                }
                setenv(env_name, next.c_str(), 1);
            };
            prepend_env("ADSP_LIBRARY_PATH", "/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp");
            prepend_env("CDSP_LIBRARY_PATH", "/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/dsp");
        }
    }

    if (std::getenv("MCA_HTP_SKEL_NAME") == nullptr || std::getenv("MCA_HTP_SKEL_NAME")[0] == '\0') {
        setenv("MCA_HTP_SKEL_NAME", "libggml-htp-mca", 1);
    }

#if defined(__ANDROID__) && defined(MCA_DIT_HAS_HEXAGON_INCS)
    void* rpc = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_LOCAL);
    if (rpc == nullptr) {
        g_runtime_probe.probe_note = "libcdsprpc.so unavailable";
        setenv("GGML_HEXAGON_NDEV", "0", 1);
    } else {
        using control_fn_t = int (*)(uint32_t, void*, uint32_t);
        using open_fn_t    = int (*)(const char*, remote_handle64*);
        using close_fn_t   = int (*)(remote_handle64);
        auto p_handle_ctrl = reinterpret_cast<control_fn_t>(dlsym(rpc, "remote_handle_control"));
        auto p_sess_ctrl   = reinterpret_cast<control_fn_t>(dlsym(rpc, "remote_session_control"));
        auto p_open        = reinterpret_cast<open_fn_t>(dlsym(rpc, "remote_handle64_open"));
        auto p_close       = reinterpret_cast<close_fn_t>(dlsym(rpc, "remote_handle64_close"));
        if (!p_handle_ctrl || !p_sess_ctrl || !p_open || !p_close) {
            g_runtime_probe.probe_note = "libcdsprpc.so missing FastRPC symbols";
            setenv("GGML_HEXAGON_NDEV", "0", 1);
        } else {
            int arch = 73;
            struct remote_dsp_capability cap{};
            cap.domain       = CDSP_DOMAIN_ID;
            cap.attribute_ID = ARCH_VER;
            cap.capability   = 0;
            if (p_handle_ctrl(DSPRPC_GET_DSP_INFO, &cap, sizeof(cap)) == AEE_SUCCESS) {
                const uint32_t bcd = cap.capability & 0xffu;
                arch = static_cast<int>((bcd >> 4) * 10u + (bcd & 0x0fu));
            }
            g_runtime_probe.dsp_arch = arch;

            struct remote_rpc_control_unsigned_module unsign{};
            unsign.domain = CDSP_DOMAIN_ID;
            unsign.enable = 1;
            const int unsigned_err =
                p_sess_ctrl(DSPRPC_CONTROL_UNSIGNED_MODULE, &unsign, sizeof(unsign));
            if (unsigned_err != AEE_SUCCESS) {
                g_runtime_probe.probe_note =
                    "DSPRPC_CONTROL_UNSIGNED_MODULE refused (" + std::to_string(unsigned_err) + ")";
                setenv("GGML_HEXAGON_NDEV", "0", 1);
            } else {
                const char* skel_base = std::getenv("MCA_HTP_SKEL_NAME");
                if (skel_base == nullptr || skel_base[0] == '\0') skel_base = "libggml-htp-mca";
                if (arch < 73) {
                    g_runtime_probe.probe_note =
                        "Hexagon v" + std::to_string(arch) +
                        " is below minimum packaged mca HTP skel (v73); using fallback backend";
                    setenv("GGML_HEXAGON_NDEV", "0", 1);
                } else {
                    const int capped_arch = std::min(arch, 85);
                    std::string uri = std::string("file:///") + skel_base + "-v" +
                        std::to_string(capped_arch) + ".so?htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp&_session=0";
                    remote_handle64 handle = 0;
                    const int open_err = p_open(uri.c_str(), &handle);
                    if (open_err != AEE_SUCCESS || handle == 0) {
                        g_runtime_probe.probe_note =
                            "FastRPC skel probe failed for v" + std::to_string(capped_arch) +
                            " (" + std::to_string(open_err) + ")";
                        setenv("GGML_HEXAGON_NDEV", "0", 1);
                    } else {
                        p_close(handle);
                        g_runtime_probe.probe_note =
                            "CDSP unsigned PD verified on v" + std::to_string(arch);
                    }
                }
            }
        }
        dlclose(rpc);
    }
#endif

    // Inspect registered ggml devices from stable-diffusion.cpp
    const size_t req_bytes = sd_list_devices(nullptr, 0);
    std::string raw_devices;
    if (req_bytes > 0) {
        std::vector<char> buf(req_bytes + 1, '\0');
        sd_list_devices(buf.data(), buf.size());
        raw_devices.assign(buf.data());
    }
    std::istringstream lines(raw_devices);
    std::string line;
    std::string joined;
    while (std::getline(lines, line)) {
        if (line.empty()) continue;
        const size_t tab = line.find('\t');
        const std::string name = tab == std::string::npos ? line : line.substr(0, tab);
        const std::string desc = tab == std::string::npos ? std::string() : line.substr(tab + 1);
        if (!joined.empty()) joined += ", ";
        joined += name;
        if (!desc.empty()) {
            joined += "(" + desc + ")";
        }
        if (name.rfind("HTP", 0) == 0 && g_runtime_probe.htp_device_name.empty()) {
            g_runtime_probe.htp_device_name = name;
            g_runtime_probe.hexagon_available = true;
        }
        if ((contains_ci(name, "GPU") || contains_ci(name, "OpenCL") || contains_ci(desc, "Adreno")) &&
            g_runtime_probe.opencl_device_name.empty()) {
            g_runtime_probe.opencl_device_name = name;
            g_runtime_probe.opencl_available = true;
        }
    }
    g_runtime_probe.devices_csv = joined;
    g_runtime_probe.probed = true;
}

const RuntimeProbeState& get_runtime_probe() {
    std::call_once(g_preflight_once, ensure_preflight_locked);
    return g_runtime_probe;
}

struct ContextKey {
    std::string model_path;
    std::string diffusion_model_path;
    std::string clip_l_path;
    std::string clip_g_path;
    std::string t5xxl_path;
    std::string llm_path;
    std::string llm_vision_path;
    std::string vae_path;
    std::string taesd_path;
    std::string control_net_path;
    std::string tensor_type_rules;
    std::string backend;
    std::string params_backend;
    std::string max_vram;
    int32_t n_threads = 4;
    int32_t wtype = -1;
    bool enable_mmap = true;
    bool flash_attn = true;
    bool diffusion_flash_attn = true;
    bool diffusion_conv_direct = true;
    bool vae_conv_direct = true;
    bool auto_fit = false;
    bool disable_prefetch = false;

    bool operator==(const ContextKey& o) const {
        return model_path == o.model_path &&
               diffusion_model_path == o.diffusion_model_path &&
               clip_l_path == o.clip_l_path &&
               clip_g_path == o.clip_g_path &&
               t5xxl_path == o.t5xxl_path &&
               llm_path == o.llm_path &&
               llm_vision_path == o.llm_vision_path &&
               vae_path == o.vae_path &&
               taesd_path == o.taesd_path &&
               control_net_path == o.control_net_path &&
               tensor_type_rules == o.tensor_type_rules &&
               backend == o.backend &&
               params_backend == o.params_backend &&
               max_vram == o.max_vram &&
               n_threads == o.n_threads &&
               wtype == o.wtype &&
               enable_mmap == o.enable_mmap &&
               flash_attn == o.flash_attn &&
               diffusion_flash_attn == o.diffusion_flash_attn &&
               diffusion_conv_direct == o.diffusion_conv_direct &&
               vae_conv_direct == o.vae_conv_direct &&
               auto_fit == o.auto_fit &&
               disable_prefetch == o.disable_prefetch;
    }
};

std::mutex g_engine_mutex;
sd_ctx_t* g_cached_ctx = nullptr;
ContextKey g_cached_key;

void clear_cached_ctx_locked() {
    if (g_cached_ctx != nullptr) {
        free_sd_ctx(g_cached_ctx);
        g_cached_ctx = nullptr;
    }
    g_cached_key = ContextKey{};
}

struct ActiveCallbacks {
    const mca_dit_request_v1* req = nullptr;
    sd_ctx_t* ctx = nullptr;
    std::atomic<bool> cancel_sent{false};
    std::string last_error;
    std::string last_prediction;
    std::mutex log_mutex;
};

void engine_log_cb(enum sd_log_level_t level, const char* text, void* data) {
    auto* state = static_cast<ActiveCallbacks*>(data);
    if (text == nullptr) return;
    if (state != nullptr) {
        std::string msg(text);
        std::lock_guard<std::mutex> lock(state->log_mutex);
        if (level == SD_LOG_ERROR) {
            state->last_error = msg;
        }
        const std::string low = lower_ascii(msg);
        if (low.find("running in ") != std::string::npos) {
            state->last_prediction = msg;
        }
        if (state->req != nullptr && state->req->log != nullptr) {
            state->req->log(static_cast<int32_t>(level), text, state->req->log_user);
        }
    }
}

void engine_progress_cb(int step, int steps, float time, void* data) {
    auto* state = static_cast<ActiveCallbacks*>(data);
    if (state == nullptr || state->req == nullptr) return;
    if (!state->cancel_sent.load(std::memory_order_relaxed) &&
        state->req->is_cancelled != nullptr &&
        state->req->is_cancelled(state->req->cancel_user) != 0) {
        state->cancel_sent.store(true, std::memory_order_relaxed);
        if (state->ctx != nullptr) {
            sd_cancel_generation(state->ctx, SD_CANCEL_ALL);
        }
    }
    if (state->req->progress != nullptr) {
        mca_dit_progress_v1 prog{};
        prog.struct_size = sizeof(prog);
        prog.version = MCA_DIT_ABI_VERSION;
        prog.phase = 1;
        prog.step = step;
        prog.steps = steps;
        prog.seconds_per_step = time;
        state->req->progress(&prog, state->req->progress_user);
    }
}

void engine_preview_cb(int step, int frame_count, sd_image_t* frames, bool is_noisy, void* data) {
    auto* state = static_cast<ActiveCallbacks*>(data);
    if (state == nullptr || state->req == nullptr || state->req->preview == nullptr) return;
    if (frames == nullptr || frame_count <= 0) return;
    std::vector<mca_dit_image_view_v1> views(static_cast<size_t>(frame_count));
    for (int i = 0; i < frame_count; ++i) {
        views[static_cast<size_t>(i)] = {
            frames[i].width,
            frames[i].height,
            frames[i].channel,
            frames[i].data
        };
    }
    state->req->preview(
        step,
        frame_count,
        views.data(),
        is_noisy ? 1 : 0,
        state->req->preview_user);
}

struct ScopedCallbackReset {
    ~ScopedCallbackReset() {
        sd_set_preview_callback(nullptr, PREVIEW_NONE, 0, false, false, nullptr);
        sd_set_progress_callback(nullptr, nullptr);
        sd_set_log_callback(nullptr, nullptr);
    }
};

enum sample_method_t resolve_sampler(sd_ctx_t* ctx, const std::string& raw) {
    const std::string s = lower_ascii(raw);
    if (s.empty() || s == "default" || s == "auto") {
        return sd_get_default_sample_method(ctx);
    }
    if (s == "euler" || s == "euler_discrete") return EULER_SAMPLE_METHOD;
    if (s == "euler_a" || s == "euler_ancestral") return EULER_A_SAMPLE_METHOD;
    if (s == "heun") return HEUN_SAMPLE_METHOD;
    if (s == "dpm2") return DPM2_SAMPLE_METHOD;
    if (s == "dpmpp2s_a" || s == "dpm++2s_a") return DPMPP2S_A_SAMPLE_METHOD;
    if (s == "dpmpp2m" || s == "dpmpp_2m" || s == "dpm++2m" || s == "dpm++_2m") return DPMPP2M_SAMPLE_METHOD;
    if (s == "dpmpp2mv2") return DPMPP2Mv2_SAMPLE_METHOD;
    if (s == "dpm_sde" || s == "dpm_sde_karras" || s == "dpmpp2m_sde" || s == "dpmpp_2m_sde" || s == "sde-dpmsolver++") {
        return DPMPP2M_SDE_SAMPLE_METHOD;
    }
    if (s == "dpmpp2m_sde_bt") return DPMPP2M_SDE_BT_SAMPLE_METHOD;
    if (s == "lcm") return LCM_SAMPLE_METHOD;
    if (s == "ddim" || s == "ddim_trailing") return DDIM_TRAILING_SAMPLE_METHOD;
    if (s == "ipndm" || s == "pndm" || s == "pndm_plms") return IPNDM_SAMPLE_METHOD;
    if (s == "ipndm_v") return IPNDM_V_SAMPLE_METHOD;
    if (s == "tcd") return TCD_SAMPLE_METHOD;
    if (s == "er_sde") return ER_SDE_SAMPLE_METHOD;
    if (s == "lms") return LMS_SAMPLE_METHOD;
    enum sample_method_t parsed = str_to_sample_method(s.c_str());
    return parsed < SAMPLE_METHOD_COUNT ? parsed : sd_get_default_sample_method(ctx);
}

enum scheduler_t resolve_scheduler(sd_ctx_t* ctx, enum sample_method_t method, const std::string& raw_sched, const std::string& raw_sampler) {
    const std::string s = lower_ascii(raw_sched);
    const std::string smp = lower_ascii(raw_sampler);
    if (smp.find("karras") != std::string::npos) return KARRAS_SCHEDULER;
    if (s.empty() || s == "default" || s == "auto") return sd_get_default_scheduler(ctx, method);
    if (s == "karras") return KARRAS_SCHEDULER;
    if (s == "discrete") return DISCRETE_SCHEDULER;
    if (s == "exponential") return EXPONENTIAL_SCHEDULER;
    if (s == "ays") return AYS_SCHEDULER;
    if (s == "gits") return GITS_SCHEDULER;
    if (s == "sgm_uniform") return SGM_UNIFORM_SCHEDULER;
    if (s == "simple") return SIMPLE_SCHEDULER;
    if (s == "smoothstep") return SMOOTHSTEP_SCHEDULER;
    if (s == "kl_optimal") return KL_OPTIMAL_SCHEDULER;
    if (s == "lcm") return LCM_SCHEDULER;
    if (s == "flux") return FLUX_SCHEDULER;
    if (s == "flux2") return FLUX2_SCHEDULER;
    enum scheduler_t parsed = str_to_scheduler(s.c_str());
    return parsed < SCHEDULER_COUNT ? parsed : sd_get_default_scheduler(ctx, method);
}

struct BackendPlan {
    std::string label;
    std::string backend;
    std::string params_backend;
    bool vae_conv_direct = true;
    bool diffusion_conv_direct = true;
    bool auto_fit = false;
    std::string max_vram;
    bool disable_prefetch = false;
};

bool is_non_htp_quant_filename(const std::string& lower_path) {
    return lower_path.find("q2_k") != std::string::npos ||
           lower_path.find("q3_k") != std::string::npos ||
           lower_path.find("q4_k") != std::string::npos ||
           lower_path.find("q5_k") != std::string::npos ||
           lower_path.find("q6_k") != std::string::npos ||
           lower_path.find("iq2_") != std::string::npos ||
           lower_path.find("iq3_") != std::string::npos ||
           lower_path.find("iq4_xs") != std::string::npos;
}

// OS kernel FastRPC capability check (no device/chipset allowlist):
// Android Linux 5.x FastRPC sessions enforce a low per-session DMA handle limit (~43-45 buffers)
// where a 69-block resident DiT aborts inside weight preparation, whereas Linux 6.1+ kernels
// handle resident DiT (te=disk) cleanly without reloading layers per step (~2x faster).
bool kernel_supports_large_fastrpc() {
    struct utsname u{};
    if (uname(&u) != 0) return false;
    int major = 0;
    int minor = 0;
    if (std::sscanf(u.release, "%d.%d", &major, &minor) != 2) return false;
    return major > 6 || (major == 6 && minor >= 1);
}

std::vector<BackendPlan> build_backend_plans(const mca_dit_request_v1* req, const RuntimeProbeState& probe) {
    std::vector<BackendPlan> plans;
    const std::string mode = lower_ascii(safe_cstr(req->backend_mode));
    const std::string explicit_params_backend = safe_cstr(req->params_backend);
    const std::string diff_path = lower_ascii(safe_cstr(req->diffusion_model_path) + safe_cstr(req->model_path));
    const std::string llm_path = lower_ascii(safe_cstr(req->llm_path));
    const bool is_convrot = req->is_convrot != 0 || diff_path.find("convrot") != std::string::npos;
    const bool dit_is_kquant = is_non_htp_quant_filename(diff_path);
    const bool te_is_kquant = is_non_htp_quant_filename(llm_path);

    auto resolve_params_spec = [&](const char* fallback_spec) -> std::string {
        const std::string lower_explicit = lower_ascii(explicit_params_backend);
        if (!lower_explicit.empty() && lower_explicit != "auto" && lower_explicit != "ram") {
            return explicit_params_backend;
        }
        return std::string(fallback_spec);
    };

    const bool is_qwen21 =
        diff_path.find("qwen-image-2.1") != std::string::npos ||
        diff_path.find("qwen_image_2.1") != std::string::npos ||
        diff_path.find("qwen_image_21") != std::string::npos;

    const bool req_htp = mode.find("=") != std::string::npos || mode == "hexagon" || mode == "htp" || mode == "htp0";
    const bool req_ocl = mode == "opencl" || mode == "gpu";
    const bool req_cpu = mode == "cpu";
    const bool auto_mode = mode.empty() || mode == "auto";
    const bool prefer_te_disk =
        lower_ascii(explicit_params_backend) == "te=disk" ||
        (kernel_supports_large_fastrpc() && lower_ascii(explicit_params_backend) != "all=disk");

    if (mode.find("=") != std::string::npos) {
        plans.push_back({
            "custom",
            safe_cstr(req->backend_mode),
            resolve_params_spec(is_convrot ? "te=disk" : "all=disk"),
            req->vae_conv_direct != 0,
            req->diffusion_conv_direct != 0,
            req->auto_fit != 0,
            "",
            false
        });
    } else if (is_qwen21 && !is_convrot) {
        // Distinguish HTP-compatible Qwen-Image-2.1 weights (e.g. Q4_0, Q4_1, Q8_0, IQ4_NL, MXFP4)
        // from mixed K-quant / IQ4_XS GGUFs that lack ggml-hexagon repack kernels and would abort
        // during weight preparation (conditioner.hpp:2014). Pure runtime format check, no device allowlist.
        if (dit_is_kquant) {
            if (req_htp && probe.hexagon_available) {
                const std::string& htp = probe.htp_device_name;
                plans.push_back({
                    "hexagon_qwen21_dit_only_te_cpu",
                    "default=" + htp + ",te=CPU,vae=CPU,controlnet=CPU",
                    resolve_params_spec("all=disk"),
                    false,
                    req->diffusion_conv_direct != 0,
                    false,
                    htp + "=2.0",
                    false
                });
            }
        } else if ((req_htp || auto_mode) && probe.hexagon_available) {
            const std::string& htp = probe.htp_device_name;
            const std::string full_htp_spec =
                "diffusion=" + htp + ",te=" + htp + ",vae=" + htp + ",controlnet=CPU";
            const std::string dit_vae_htp_te_cpu_spec =
                "diffusion=" + htp + ",te=CPU,vae=" + htp + ",controlnet=CPU";
            if (!te_is_kquant) {
                if (prefer_te_disk) {
                    plans.push_back({
                        "hexagon_qwen21_full_htp_te_disk",
                        full_htp_spec,
                        "te=disk",
                        req->vae_conv_direct != 0,
                        req->diffusion_conv_direct != 0,
                        false,
                        "",
                        false
                    });
                }
                plans.push_back({
                    "hexagon_qwen21_full_htp_seg_2g",
                    full_htp_spec,
                    "all=disk",
                    req->vae_conv_direct != 0,
                    req->diffusion_conv_direct != 0,
                    false,
                    htp + "=2.0",
                    false
                });
                plans.push_back({
                    "hexagon_qwen21_full_htp_seg_1g",
                    full_htp_spec,
                    "all=disk",
                    req->vae_conv_direct != 0,
                    req->diffusion_conv_direct != 0,
                    false,
                    htp + "=1.2",
                    true
                });
            } else {
                plans.push_back({
                    "hexagon_qwen21_dit_vae_htp_te_cpu_seg_2g",
                    dit_vae_htp_te_cpu_spec,
                    "all=disk",
                    req->vae_conv_direct != 0,
                    req->diffusion_conv_direct != 0,
                    false,
                    htp + "=2.0",
                    false
                });
            }
        }
        if ((req_ocl || auto_mode || (req_htp && req->allow_fallback != 0)) && probe.opencl_available) {
            const std::string& ocl = probe.opencl_device_name;
            plans.push_back({
                "opencl_qwen21_dit_vae_te_cpu",
                "diffusion=" + ocl + ",te=CPU,vae=" + ocl + ",controlnet=CPU",
                "",
                req->vae_conv_direct != 0,
                req->diffusion_conv_direct != 0,
                req->auto_fit != 0,
                "",
                false
            });
            if (req->allow_fallback != 0 || auto_mode) {
                plans.push_back({
                    "opencl_qwen21_dit_only_te_cpu",
                    "diffusion=" + ocl + ",te=CPU,vae=CPU,controlnet=CPU",
                    "",
                    false,
                    req->diffusion_conv_direct != 0,
                    req->auto_fit != 0,
                    "",
                    false
                });
            }
        }
    } else if ((req_htp || auto_mode) && probe.hexagon_available) {
        const std::string& htp = probe.htp_device_name;
        const std::string full_htp_spec =
            "diffusion=" + htp + ",te=" + htp + ",vae=" + htp + ",controlnet=CPU";
        const std::string hybrid_htp_spec =
            "diffusion=" + htp + ",te=" + htp + ",vae=CPU,controlnet=CPU";
        const std::string dit_only_htp_spec =
            "default=" + htp + ",te=CPU,vae=CPU,controlnet=CPU";

        if (is_convrot) {
            const std::string convrot_primary_spec = (is_qwen21 && te_is_kquant)
                ? ("diffusion=" + htp + ",te=CPU,vae=" + htp + ",controlnet=CPU")
                : full_htp_spec;
            if (prefer_te_disk) {
                plans.push_back({
                    (is_qwen21 && te_is_kquant)
                        ? "hexagon_convrot_dit_vae_htp_te_cpu_te_disk"
                        : "hexagon_convrot_full_htp_te_disk",
                    convrot_primary_spec,
                    "te=disk",
                    req->vae_conv_direct != 0,
                    req->diffusion_conv_direct != 0,
                    false,
                    "",
                    false
                });
            }
            // Default to segmented all=disk + HTP=2.0 so constrained FastRPC sessions never
            // abort inside qwen3vl weight preparation; keep K-quant Qwen3-VL TE on CPU so
            // single-weight ConvRot swaps inside Q4_K_M bundles avoid HTP/OpenCL TE crashes.
            plans.push_back({
                (is_qwen21 && te_is_kquant)
                    ? "hexagon_convrot_dit_vae_htp_te_cpu_seg_2g"
                    : "hexagon_convrot_full_htp_seg_2g",
                convrot_primary_spec,
                "all=disk",
                req->vae_conv_direct != 0,
                req->diffusion_conv_direct != 0,
                false,
                htp + "=2.0",
                false
            });
            plans.push_back({
                (is_qwen21 && te_is_kquant)
                    ? "hexagon_convrot_dit_vae_htp_te_cpu_seg_1g"
                    : "hexagon_convrot_full_htp_seg_1g",
                convrot_primary_spec,
                "all=disk",
                req->vae_conv_direct != 0,
                req->diffusion_conv_direct != 0,
                false,
                htp + "=1.2",
                true
            });
            if (req->allow_fallback != 0) {
                if (!(is_qwen21 && te_is_kquant)) {
                    plans.push_back({
                        "hexagon_convrot_te_htp_all_disk",
                        hybrid_htp_spec,
                        "all=disk",
                        false,
                        req->diffusion_conv_direct != 0,
                        false,
                        htp + "=2.0",
                        false
                    });
                }
                plans.push_back({
                    "hexagon_convrot_dit_only_all_disk",
                    dit_only_htp_spec,
                    "all=disk",
                    false,
                    req->diffusion_conv_direct != 0,
                    false,
                    htp + "=2.0",
                    false
                });
            }
        } else {
            plans.push_back({
                "hexagon_full_htp_all_disk",
                full_htp_spec,
                resolve_params_spec("all=disk"),
                req->vae_conv_direct != 0,
                req->diffusion_conv_direct != 0,
                false,
                "",
                false
            });
            if (req->allow_fallback != 0) {
                plans.push_back({
                    "hexagon_te_htp_vae_cpu_all_disk",
                    hybrid_htp_spec,
                    resolve_params_spec("all=disk"),
                    false,
                    req->diffusion_conv_direct != 0,
                    false,
                    "",
                    false
                });
                plans.push_back({
                    "hexagon_dit_only_all_disk",
                    dit_only_htp_spec,
                    resolve_params_spec("all=disk"),
                    false,
                    req->diffusion_conv_direct != 0,
                    false,
                    "",
                    false
                });
            }
        }
    }

    // Never fall back Qwen-Image-2.1 (even ConvRot) onto all-OpenCL: Qwen3-VL TE asserts inside
    // ggml_cl_compute_forward (ggml-opencl.cpp:14367).
    if (!is_qwen21 &&
        (req_ocl || (auto_mode && req->allow_fallback != 0) || (req_htp && req->allow_fallback != 0)) &&
        probe.opencl_available) {
        plans.push_back({
            "opencl_gpu",
            probe.opencl_device_name,
            "",
            false,
            false,
            req->auto_fit != 0,
            "",
            false
        });
    }

    if (!is_convrot && (req_cpu || auto_mode || req->allow_fallback != 0 || plans.empty())) {
        plans.push_back({
            "cpu",
            "CPU",
            "",
            false,
            false,
            false,
            "",
            false
        });
    }
    return plans;
}

sd_image_t to_sd_image(const mca_dit_image_view_v1& view) {
    sd_image_t img{};
    img.width   = view.width;
    img.height  = view.height;
    img.channel = view.channel;
    img.data    = const_cast<uint8_t*>(view.data);
    return img;
}

}  // namespace

extern "C" {

MCA_DIT_EXPORT uint32_t mca_dit_abi_version(void) {
    return MCA_DIT_ABI_VERSION;
}

MCA_DIT_EXPORT int mca_dit_probe_runtime_v1(mca_dit_runtime_info_v1* info) {
    if (info == nullptr ||
        info->struct_size != sizeof(mca_dit_runtime_info_v1) ||
        info->version != MCA_DIT_ABI_VERSION) {
        return MCA_DIT_ERR_ABI_MISMATCH;
    }
    const RuntimeProbeState& probe = get_runtime_probe();
    info->hexagon_built        = probe.hexagon_built ? 1 : 0;
    info->hexagon_available    = probe.hexagon_available ? 1 : 0;
    info->dsp_arch             = probe.dsp_arch;
    info->opencl_built         = probe.opencl_built ? 1 : 0;
    info->opencl_available     = probe.opencl_available ? 1 : 0;
    info->kleidiai_built       = probe.kleidiai_built ? 1 : 0;
    info->supports_convrot     = 1;
    info->supports_flux3       = 1;
    info->supports_krea2       = 1;
    info->supports_qwen21_edit = 1;
    copy_str(info->devices, probe.devices_csv);
    copy_str(info->probe_note, probe.probe_note);
    return MCA_DIT_ERR_NONE;
}

MCA_DIT_EXPORT int mca_dit_generate_v1(const mca_dit_request_v1* request, mca_dit_result_v1* result) {
    if (result == nullptr ||
        result->struct_size != sizeof(mca_dit_result_v1) ||
        result->version != MCA_DIT_ABI_VERSION) {
        return MCA_DIT_ERR_ABI_MISMATCH;
    }
    auto reset_result_keeping_header = [&]() {
        const uint32_t sz = result->struct_size;
        const uint32_t ver = result->version;
        std::memset(result, 0, sizeof(*result));
        result->struct_size = sz;
        result->version = ver;
    };
    reset_result_keeping_header();

    if (request == nullptr ||
        request->struct_size != sizeof(mca_dit_request_v1) ||
        request->version != MCA_DIT_ABI_VERSION) {
        result->status = MCA_DIT_STATUS_FAILED;
        result->error_code = MCA_DIT_ERR_ABI_MISMATCH;
        copy_str(result->error, "mca_dit request struct_size or version mismatch");
        return MCA_DIT_ERR_ABI_MISMATCH;
    }

    if (request->width <= 0 || request->height <= 0 || request->steps <= 0 || request->batch_count <= 0) {
        result->status = MCA_DIT_STATUS_FAILED;
        result->error_code = MCA_DIT_ERR_INVALID_ARGUMENT;
        copy_str(result->error, "width, height, steps, and batch_count must be positive");
        return MCA_DIT_ERR_INVALID_ARGUMENT;
    }

    const auto total_start = Clock::now();
    std::lock_guard<std::mutex> lock(g_engine_mutex);

    const RuntimeProbeState& probe = get_runtime_probe();
    const std::vector<BackendPlan> plans = build_backend_plans(request, probe);

    ActiveCallbacks cb_state;
    cb_state.req = request;
    sd_set_log_callback(engine_log_cb, &cb_state);
    sd_set_progress_callback(engine_progress_cb, &cb_state);
    if (request->preview != nullptr && request->preview_mode > 0 && request->preview_interval != 0) {
        const enum preview_t pm = static_cast<enum preview_t>(
            std::clamp(request->preview_mode, 0, static_cast<int32_t>(PREVIEW_VAE)));
        sd_set_preview_callback(engine_preview_cb, pm, request->preview_interval, true, false, &cb_state);
    }
    ScopedCallbackReset cb_guard;

    std::string last_failure_reason;
    for (size_t attempt_idx = 0; attempt_idx < plans.size(); ++attempt_idx) {
        if (request->is_cancelled != nullptr && request->is_cancelled(request->cancel_user) != 0) {
            result->status = MCA_DIT_STATUS_CANCELLED;
            result->error_code = MCA_DIT_ERR_CANCELLED;
            copy_str(result->error, "cancelled before model load");
            return MCA_DIT_ERR_CANCELLED;
        }

        const BackendPlan& plan = plans[attempt_idx];
        ContextKey key;
        key.model_path            = safe_cstr(request->model_path);
        key.diffusion_model_path  = safe_cstr(request->diffusion_model_path);
        key.clip_l_path           = safe_cstr(request->clip_l_path);
        key.clip_g_path           = safe_cstr(request->clip_g_path);
        key.t5xxl_path            = safe_cstr(request->t5xxl_path);
        const bool needs_vision_projector =
            request->ref_images != nullptr && request->ref_images_count > 0 &&
            !safe_cstr(request->llm_vision_path).empty();
        key.llm_path              = safe_cstr(request->llm_path);
        key.llm_vision_path       = needs_vision_projector ? safe_cstr(request->llm_vision_path) : std::string();
        key.vae_path              = safe_cstr(request->vae_path);
        key.taesd_path            = safe_cstr(request->taesd_path);
        key.control_net_path      = safe_cstr(request->control_net_path);
        key.tensor_type_rules     = safe_cstr(request->tensor_type_rules);
        key.backend               = plan.backend;
        key.params_backend        = plan.params_backend;
        key.max_vram              = plan.max_vram;
        key.n_threads             = std::max<int32_t>(1, request->n_threads);
        key.wtype                 = request->wtype;
        key.enable_mmap           = request->enable_mmap != 0;
        key.flash_attn            = request->flash_attn != 0;
        key.diffusion_flash_attn  = request->diffusion_flash_attn != 0;
        key.diffusion_conv_direct = plan.diffusion_conv_direct;
        key.vae_conv_direct       = plan.vae_conv_direct;
        key.auto_fit              = plan.auto_fit;
        key.disable_prefetch      = plan.disable_prefetch;

        const auto load_start = Clock::now();
        if (g_cached_ctx == nullptr || !(g_cached_key == key)) {
            clear_cached_ctx_locked();
            sd_ctx_params_t p;
            sd_ctx_params_init(&p);
            if (!key.model_path.empty()) p.model_path = key.model_path.c_str();
            if (!key.diffusion_model_path.empty()) p.diffusion_model_path = key.diffusion_model_path.c_str();
            if (!key.clip_l_path.empty()) p.clip_l_path = key.clip_l_path.c_str();
            if (!key.clip_g_path.empty()) p.clip_g_path = key.clip_g_path.c_str();
            if (!key.t5xxl_path.empty()) p.t5xxl_path = key.t5xxl_path.c_str();
            if (!key.llm_path.empty()) p.llm_path = key.llm_path.c_str();
            if (!key.llm_vision_path.empty()) p.llm_vision_path = key.llm_vision_path.c_str();
            if (!key.vae_path.empty()) p.vae_path = key.vae_path.c_str();
            if (!key.taesd_path.empty()) p.taesd_path = key.taesd_path.c_str();
            if (!key.control_net_path.empty()) p.control_net_path = key.control_net_path.c_str();
            if (!key.tensor_type_rules.empty()) p.tensor_type_rules = key.tensor_type_rules.c_str();
            p.n_threads             = key.n_threads;
            p.wtype                 = key.wtype >= 0 ? static_cast<enum sd_type_t>(key.wtype) : SD_TYPE_COUNT;
            p.enable_mmap           = key.enable_mmap;
            p.flash_attn            = key.flash_attn;
            p.diffusion_flash_attn  = key.diffusion_flash_attn;
            p.diffusion_conv_direct = key.diffusion_conv_direct;
            p.vae_conv_direct       = key.vae_conv_direct;
            p.auto_fit              = key.auto_fit;
            p.disable_prefetch      = key.disable_prefetch;
            if (!key.backend.empty()) p.backend = key.backend.c_str();
            if (!key.params_backend.empty()) p.params_backend = key.params_backend.c_str();
            if (!key.max_vram.empty()) p.max_vram = key.max_vram.c_str();

            std::vector<sd_embedding_t> emb_vec;
            if (request->embeddings != nullptr && request->embedding_count > 0) {
                emb_vec.resize(static_cast<size_t>(request->embedding_count));
                for (int32_t i = 0; i < request->embedding_count; ++i) {
                    emb_vec[static_cast<size_t>(i)].name = request->embeddings[i].name;
                    emb_vec[static_cast<size_t>(i)].path = request->embeddings[i].path;
                }
                p.embeddings = emb_vec.data();
                p.embedding_count = static_cast<uint32_t>(emb_vec.size());
            }

            {
                std::lock_guard<std::mutex> log_lock(cb_state.log_mutex);
                cb_state.last_error.clear();
            }
            g_cached_ctx = new_sd_ctx(&p);
            if (g_cached_ctx != nullptr) {
                g_cached_key = key;
            }
        }
        result->load_ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - load_start).count();

        if (g_cached_ctx == nullptr) {
            std::lock_guard<std::mutex> log_lock(cb_state.log_mutex);
            last_failure_reason = plan.label + ": context creation failed" +
                (cb_state.last_error.empty() ? "" : " (" + cb_state.last_error + ")");
            continue;
        }

        cb_state.ctx = g_cached_ctx;
        sd_cancel_generation(g_cached_ctx, SD_CANCEL_RESET);

        sd_img_gen_params_t gen;
        sd_img_gen_params_init(&gen);
        gen.prompt = request->prompt != nullptr ? request->prompt : "";
        if (request->negative_prompt != nullptr) {
            gen.negative_prompt = request->negative_prompt;
        }
        gen.clip_skip   = request->clip_skip;
        gen.width       = request->width;
        gen.height      = request->height;
        gen.seed        = request->seed;
        gen.batch_count = request->batch_count;
        gen.strength    = request->strength;
        gen.control_strength = request->control_strength;

        if (request->init_image.data != nullptr && request->init_image.width > 0 && request->init_image.height > 0) {
            gen.init_image = to_sd_image(request->init_image);
        }
        if (request->mask_image.data != nullptr && request->mask_image.width > 0 && request->mask_image.height > 0) {
            gen.mask_image = to_sd_image(request->mask_image);
        }
        if (request->control_image.data != nullptr && request->control_image.width > 0 && request->control_image.height > 0) {
            gen.control_image = to_sd_image(request->control_image);
        }

        std::vector<sd_image_t> ref_views;
        if (request->ref_images != nullptr && request->ref_images_count > 0) {
            ref_views.reserve(static_cast<size_t>(request->ref_images_count));
            for (int32_t i = 0; i < request->ref_images_count; ++i) {
                const auto& rv = request->ref_images[i];
                if (rv.data != nullptr && rv.width > 0 && rv.height > 0) {
                    ref_views.push_back(to_sd_image(rv));
                }
            }
            if (!ref_views.empty()) {
                gen.ref_images = ref_views.data();
                gen.ref_images_count = static_cast<int>(ref_views.size());
                if (request->ref_image_args != nullptr && request->ref_image_args[0] != '\0') {
                    gen.ref_image_args = request->ref_image_args;
                }
            }
        }

        std::vector<sd_lora_t> lora_vec;
        if (request->loras != nullptr && request->lora_count > 0) {
            lora_vec.resize(static_cast<size_t>(request->lora_count));
            for (int32_t i = 0; i < request->lora_count; ++i) {
                lora_vec[static_cast<size_t>(i)].path = request->loras[i].path;
                lora_vec[static_cast<size_t>(i)].multiplier = request->loras[i].multiplier;
                lora_vec[static_cast<size_t>(i)].is_high_noise = request->loras[i].is_high_noise != 0;
            }
            gen.loras = lora_vec.data();
            gen.lora_count = static_cast<uint32_t>(lora_vec.size());
        }

        gen.vae_tiling_params.enabled = request->vae_tiling_enabled != 0;
        if (gen.vae_tiling_params.enabled) {
            gen.vae_tiling_params.tile_size_x = request->vae_tile_size;
            gen.vae_tiling_params.tile_size_y = request->vae_tile_size;
            gen.vae_tiling_params.target_overlap = request->vae_tile_overlap;
            gen.vae_tiling_params.rel_size_x = std::min(1.0f, static_cast<float>(request->vae_tile_size) / static_cast<float>(request->width));
            gen.vae_tiling_params.rel_size_y = std::min(1.0f, static_cast<float>(request->vae_tile_size) / static_cast<float>(request->height));
        }

        gen.sample_params.sample_steps = request->steps;
        gen.sample_params.guidance.txt_cfg = request->cfg_scale;
        gen.sample_params.guidance.distilled_guidance = request->distilled_guidance;
        if (request->flow_shift >= 0.0f) {
            gen.sample_params.flow_shift = request->flow_shift;
        }
        if (request->custom_sigmas != nullptr && request->custom_sigmas_count >= 2) {
            gen.sample_params.custom_sigmas = const_cast<float*>(request->custom_sigmas);
            gen.sample_params.custom_sigmas_count = request->custom_sigmas_count;
        }
        const enum sample_method_t method = resolve_sampler(g_cached_ctx, safe_cstr(request->sampler_name));
        const enum scheduler_t sched = resolve_scheduler(
            g_cached_ctx, method, safe_cstr(request->scheduler_name), safe_cstr(request->sampler_name));
        gen.sample_params.sample_method = method;
        gen.sample_params.scheduler = sched;

        const auto sample_start = Clock::now();
        sd_image_t* raw_images = nullptr;
        int num_images = 0;
        {
            std::lock_guard<std::mutex> log_lock(cb_state.log_mutex);
            cb_state.last_error.clear();
        }
        const bool gen_ok = generate_image(g_cached_ctx, &gen, &raw_images, &num_images);
        result->sample_ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - sample_start).count();

        const bool cancelled = cb_state.cancel_sent.load(std::memory_order_relaxed) ||
            (request->is_cancelled != nullptr && request->is_cancelled(request->cancel_user) != 0);
        if (cancelled) {
            if (raw_images != nullptr) free_sd_images(raw_images, num_images);
            result->status = MCA_DIT_STATUS_CANCELLED;
            result->error_code = MCA_DIT_ERR_CANCELLED;
            copy_str(result->error, "cancelled during DiT generation");
            return MCA_DIT_ERR_CANCELLED;
        }

        if (!gen_ok || raw_images == nullptr || num_images <= 0) {
            if (raw_images != nullptr) free_sd_images(raw_images, num_images);
            clear_cached_ctx_locked();
            std::lock_guard<std::mutex> log_lock(cb_state.log_mutex);
            last_failure_reason = plan.label + ": generation failed" +
                (cb_state.last_error.empty() ? "" : " (" + cb_state.last_error + ")");
            continue;
        }

        bool valid_batch = true;
        for (int i = 0; i < num_images; ++i) {
            if (raw_images[i].data == nullptr || raw_images[i].width == 0 ||
                raw_images[i].height == 0 || raw_images[i].channel < 1 || raw_images[i].channel > 4) {
                valid_batch = false;
                break;
            }
        }
        if (!valid_batch) {
            free_sd_images(raw_images, num_images);
            clear_cached_ctx_locked();
            last_failure_reason = plan.label + ": returned empty or malformed image buffers";
            continue;
        }

        result->images = static_cast<mca_dit_image_out_v1*>(
            std::calloc(static_cast<size_t>(num_images), sizeof(mca_dit_image_out_v1)));
        if (result->images == nullptr) {
            free_sd_images(raw_images, num_images);
            result->status = MCA_DIT_STATUS_FAILED;
            result->error_code = MCA_DIT_ERR_GENERATE;
            copy_str(result->error, "out of memory allocating mca_dit output descriptors");
            return MCA_DIT_ERR_GENERATE;
        }
        for (int i = 0; i < num_images; ++i) {
            const size_t bytes = static_cast<size_t>(raw_images[i].width) *
                static_cast<size_t>(raw_images[i].height) *
                static_cast<size_t>(raw_images[i].channel);
            uint8_t* copy_buf = static_cast<uint8_t*>(std::malloc(bytes));
            if (copy_buf == nullptr) {
                result->image_count = i;
                mca_dit_free_result_v1(result);
                free_sd_images(raw_images, num_images);
                result->status = MCA_DIT_STATUS_FAILED;
                result->error_code = MCA_DIT_ERR_GENERATE;
                copy_str(result->error, "out of memory copying output pixels");
                return MCA_DIT_ERR_GENERATE;
            }
            std::memcpy(copy_buf, raw_images[i].data, bytes);
            result->images[i].width   = raw_images[i].width;
            result->images[i].height  = raw_images[i].height;
            result->images[i].channel = raw_images[i].channel;
            result->images[i].data    = copy_buf;
        }
        free_sd_images(raw_images, num_images);

        result->image_count = num_images;
        result->ok = 1;
        result->status = MCA_DIT_STATUS_OK;
        result->error_code = MCA_DIT_ERR_NONE;
        const char* mv = sd_get_model_version_name(g_cached_ctx);
        copy_str(result->model_version, mv != nullptr ? mv : "Unknown");
        copy_str(result->actual_backend, key.backend);
        copy_str(result->actual_params_backend, key.params_backend);
        {
            std::lock_guard<std::mutex> log_lock(cb_state.log_mutex);
            copy_str(result->observed_prediction, cb_state.last_prediction);
        }
        const char* mname = sd_sample_method_name(method);
        const char* sname = sd_scheduler_name(sched);
        copy_str(result->resolved_sampler, mname != nullptr ? mname : "");
        copy_str(result->resolved_scheduler, sname != nullptr ? sname : "");
        if (attempt_idx > 0 && !last_failure_reason.empty()) {
            result->fallback_applied = 1;
            copy_str(result->fallback_reason, last_failure_reason);
        }
        result->total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - total_start).count();
        return MCA_DIT_ERR_NONE;
    }

    result->status = MCA_DIT_STATUS_FAILED;
    result->error_code = MCA_DIT_ERR_GENERATE;
    result->total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - total_start).count();
    if (plans.empty() &&
        (request->is_convrot != 0 ||
         lower_ascii(safe_cstr(request->diffusion_model_path) + safe_cstr(request->model_path)).find("convrot") != std::string::npos)) {
        copy_str(
            result->error,
            "ConvRot W4A4 requires an available Hexagon HTP NPU session; CPU/OpenCL fallback disabled.");
    } else {
        copy_str(result->error, last_failure_reason.empty() ? "all DiT backend plans failed" : last_failure_reason);
    }
    return MCA_DIT_ERR_GENERATE;
}

MCA_DIT_EXPORT void mca_dit_free_result_v1(mca_dit_result_v1* result) {
    if (result == nullptr || result->images == nullptr) return;
    for (int32_t i = 0; i < result->image_count; ++i) {
        std::free(result->images[i].data);
        result->images[i].data = nullptr;
    }
    std::free(result->images);
    result->images = nullptr;
    result->image_count = 0;
}

MCA_DIT_EXPORT void mca_dit_evict_context_v1(void) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    clear_cached_ctx_locked();
}

}  // extern "C"
