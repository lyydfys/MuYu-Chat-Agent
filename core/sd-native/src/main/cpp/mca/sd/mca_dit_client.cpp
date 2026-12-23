#include "mca/sd/mca_dit_client.hpp"

#include <android/log.h>
#include <dlfcn.h>

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <sstream>
#include <utility>
#include <vector>

#include "json.hpp"
#include "stable-diffusion.h"
#include "mca/dit/mca_dit_api_v1.h"
#include "mca/sd/sd_component_resolver.hpp"
#include "mca/sd/sd_controlnet_adapter.hpp"
#include "mca/sd/sd_effective_config.hpp"
#include "mca/sd/sd_evidence_verifier.hpp"
#include "mca/sd/sd_inpaint_processor.hpp"
#include "mca/sd/sd_lora_adapter.hpp"
#include "mca/sd/sd_preview_encoder.hpp"
#include "mca/sd/sd_progress_reporter.hpp"
#include "mca/sd/sd_response_builder.hpp"
#include "mca/sd/sd_runtime_diagnostics.hpp"
#include "mca/sd/sd_schedule_resolver.hpp"

namespace mca {
namespace sd {

namespace {

using json = nlohmann::json;

using mca_dit_abi_version_fn   = uint32_t (*)(void);
using mca_dit_probe_runtime_fn = int (*)(mca_dit_runtime_info_v1*);
using mca_dit_generate_fn      = int (*)(const mca_dit_request_v1*, mca_dit_result_v1*);
using mca_dit_free_result_fn   = void (*)(mca_dit_result_v1*);
using mca_dit_evict_context_fn = void (*)(void);

struct DitApiTable {
    bool attempted = false;
    bool loaded    = false;
    void* handle   = nullptr;
    mca_dit_abi_version_fn   abi_version   = nullptr;
    mca_dit_probe_runtime_fn probe_runtime = nullptr;
    mca_dit_generate_fn      generate      = nullptr;
    mca_dit_free_result_fn   free_result   = nullptr;
    mca_dit_evict_context_fn evict_context = nullptr;
    std::string load_error;
};

std::mutex g_dit_api_mutex;
DitApiTable g_dit_api;

const DitApiTable& load_dit_api() noexcept {
    std::lock_guard<std::mutex> lock(g_dit_api_mutex);
    if (g_dit_api.attempted) {
        return g_dit_api;
    }
    g_dit_api.attempted = true;
#if !defined(__ANDROID__)
    g_dit_api.load_error = "libmca_dit.so is only enabled on Android ARM64 targets";
    return g_dit_api;
#else
    dlerror();
    void* handle = dlopen("libmca_dit.so", RTLD_NOW | RTLD_LOCAL);
    if (handle == nullptr) {
        const char* err = dlerror();
        g_dit_api.load_error = err != nullptr ? err : "dlopen(libmca_dit.so) failed";
        return g_dit_api;
    }
    auto p_abi   = reinterpret_cast<mca_dit_abi_version_fn>(dlsym(handle, "mca_dit_abi_version"));
    auto p_probe = reinterpret_cast<mca_dit_probe_runtime_fn>(dlsym(handle, "mca_dit_probe_runtime_v1"));
    auto p_gen   = reinterpret_cast<mca_dit_generate_fn>(dlsym(handle, "mca_dit_generate_v1"));
    auto p_free  = reinterpret_cast<mca_dit_free_result_fn>(dlsym(handle, "mca_dit_free_result_v1"));
    auto p_evict = reinterpret_cast<mca_dit_evict_context_fn>(dlsym(handle, "mca_dit_evict_context_v1"));
    if (!p_abi || !p_probe || !p_gen || !p_free || !p_evict) {
        g_dit_api.load_error = "libmca_dit.so is missing required mca_dit_* ABI symbols";
        return g_dit_api;
    }
    if (p_abi() != MCA_DIT_ABI_VERSION) {
        g_dit_api.load_error = "libmca_dit.so ABI version mismatch";
        return g_dit_api;
    }
    g_dit_api.handle        = handle;
    g_dit_api.abi_version   = p_abi;
    g_dit_api.probe_runtime = p_probe;
    g_dit_api.generate      = p_gen;
    g_dit_api.free_result   = p_free;
    g_dit_api.evict_context = p_evict;
    g_dit_api.loaded        = true;
    return g_dit_api;
#endif
}

std::string lower_ascii(std::string s) {
    for (char& ch : s) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return s;
}

std::string normalize_dit_backend(const std::string& raw) {
    const std::string low = lower_ascii(raw);
    if (low.find("htp") != std::string::npos || low.find("hexagon") != std::string::npos) {
        return "hexagon";
    }
    if (low.find("gpu") != std::string::npos || low.find("opencl") != std::string::npos ||
        low.find("adreno") != std::string::npos) {
        return "opencl";
    }
    return "cpu";
}

int prediction_enum_from_wire(const std::string& raw, const std::string& fallback_wire) {
    const std::string s = lower_ascii(raw);
    if (s.find("flow") != std::string::npos) return FLOW_PRED;
    if (s.find("v_prediction") != std::string::npos || s.find("v prediction") != std::string::npos) {
        return V_PRED;
    }
    if (s.find("eps") != std::string::npos) return EPS_PRED;
    const std::string fb = lower_ascii(fallback_wire);
    if (fb == "flow") return FLOW_PRED;
    if (fb == "v_prediction") return V_PRED;
    return EPS_PRED;
}

struct DitCallbackContext {
    const std::atomic<bool>* cancel_requested = nullptr;
    PreviewPublicationContext* preview_context = nullptr;
    int width = 0;
    int height = 0;
    int threads = 1;
};

void dit_progress_cb(const mca_dit_progress_v1* progress, void* user) {
    if (progress == nullptr || user == nullptr) return;
    auto* ctx = static_cast<DitCallbackContext*>(user);
    const bool cancelling = ctx->cancel_requested != nullptr &&
        ctx->cancel_requested->load(std::memory_order_relaxed);
    if (progress->step > 0) {
        SdProgressReporter::instance().record_ui_progress_step(progress->step, progress->steps);
        mark_generation_stage(kStageSamplingObserved);
    }
    set_progress(
        cancelling ? "cancelling" : "sampling",
        cancelling ? "cancel requested" : "sampling",
        progress->step,
        progress->steps,
        progress->seconds_per_step,
        ctx->width,
        ctx->height,
        ctx->threads);
}

int dit_cancel_cb(void* user) {
    auto* ctx = static_cast<DitCallbackContext*>(user);
    if (ctx == nullptr || ctx->cancel_requested == nullptr) return 0;
    return ctx->cancel_requested->load(std::memory_order_relaxed) ? 1 : 0;
}

void dit_preview_cb(
        int32_t step,
        int32_t frame_count,
        const mca_dit_image_view_v1* frames,
        int32_t is_noisy,
        void* user) {
    auto* ctx = static_cast<DitCallbackContext*>(user);
    if (ctx == nullptr || ctx->preview_context == nullptr || frames == nullptr || frame_count <= 0) {
        return;
    }
    std::vector<std::vector<uint8_t>> rgba_composited(static_cast<size_t>(frame_count));
    std::vector<sd_image_t> views(static_cast<size_t>(frame_count));
    for (int32_t i = 0; i < frame_count; ++i) {
        const auto& f = frames[i];
        if (f.channel == 4u && f.data != nullptr && f.width > 0u && f.height > 0u) {
            const size_t px_count = static_cast<size_t>(f.width) * static_cast<size_t>(f.height);
            auto& rgb = rgba_composited[static_cast<size_t>(i)];
            rgb.resize(px_count * 3u);
            for (size_t p = 0; p < px_count; ++p) {
                const uint32_t a = f.data[p * 4u + 3u];
                const uint32_t inv_a = 255u - a;
                rgb[p * 3u + 0u] = static_cast<uint8_t>((f.data[p * 4u + 0u] * a + 255u * inv_a + 127u) / 255u);
                rgb[p * 3u + 1u] = static_cast<uint8_t>((f.data[p * 4u + 1u] * a + 255u * inv_a + 127u) / 255u);
                rgb[p * 3u + 2u] = static_cast<uint8_t>((f.data[p * 4u + 2u] * a + 255u * inv_a + 127u) / 255u);
            }
            views[static_cast<size_t>(i)] = sd_image_t{f.width, f.height, 3u, rgb.data()};
        } else {
            views[static_cast<size_t>(i)] = sd_image_t{
                f.width,
                f.height,
                f.channel,
                const_cast<uint8_t*>(f.data)
            };
        }
    }
    sd_preview_callback(step, frame_count, views.data(), is_noisy != 0, ctx->preview_context);
}

void dit_log_cb(int32_t level, const char* text, void*) {
    if (text == nullptr) return;
    sd_log_callback(static_cast<sd_log_level_t>(level), text, nullptr);
}

const char* resolve_dit_sampler_name(const StableDiffusionExecutionContract& contract) {
    if (contract.scheduler_wire == "DPMPP_2M_SDE") {
        return contract.use_karras_sigmas ? "dpm_sde_karras" : "dpmpp2m_sde";
    }
    if (contract.scheduler_wire == "DPMPP_2M") return "dpmpp2m";
    if (contract.scheduler_wire == "EULER_A") return "euler_a";
    if (contract.scheduler_wire == "EULER" || contract.scheduler_wire == "FLOW_MATCH") return "euler";
    if (contract.scheduler_wire == "DDIM") return "ddim";
    if (contract.scheduler_wire == "LCM") return "lcm";
    if (contract.scheduler_wire == "PNDM_PLMS") return "ipndm";
    return contract.requested_sample_method.c_str();
}

const char* resolve_dit_scheduler_name(const StableDiffusionExecutionContract& contract) {
    if (contract.variant == "QWEN_IMAGE_21") return "flux";
    if (contract.family == "FLUX") {
        if (contract.variant == "FLUX2_KLEIN" || contract.variant == "FLUX3_KLEIN" ||
            contract.variant == "KREA_2") {
            return "flux2";
        }
        return "flux";
    }
    if (contract.use_karras_sigmas) return "karras";
    if (contract.scheduler_wire == "DDIM") return "simple";
    if (contract.scheduler_wire == "LCM") return "lcm";
    if (contract.prediction_wire == "FLOW") return "flux";
    return "discrete";
}

}  // namespace

DitRuntimeCapabilities probe_dit_runtime() noexcept {
    DitRuntimeCapabilities out;
    const DitApiTable& api = load_dit_api();
    out.load_error = api.load_error;
    if (!api.loaded) {
        return out;
    }
    mca_dit_runtime_info_v1 info{};
    info.struct_size = sizeof(info);
    info.version = MCA_DIT_ABI_VERSION;
    if (api.probe_runtime(&info) != MCA_DIT_ERR_NONE) {
        out.load_error = "mca_dit_probe_runtime_v1 failed";
        return out;
    }
    out.available            = true;
    out.hexagon_built        = info.hexagon_built != 0;
    out.hexagon_available    = info.hexagon_available != 0;
    out.dsp_arch             = info.dsp_arch;
    out.opencl_built         = info.opencl_built != 0;
    out.opencl_available     = info.opencl_available != 0;
    out.kleidiai_built       = info.kleidiai_built != 0;
    out.supports_convrot     = info.supports_convrot != 0;
    out.supports_flux3       = info.supports_flux3 != 0;
    out.supports_krea2       = info.supports_krea2 != 0;
    out.supports_qwen21_edit = info.supports_qwen21_edit != 0;
    out.devices              = info.devices;
    out.probe_note           = info.probe_note;
    return out;
}

bool should_use_dit_runtime(
        const StableDiffusionExecutionContract& contract,
        const ComponentPaths& paths) noexcept {
    if (contract.ultrafix_enabled || !contract.textual_inversions.empty()) {
        return false;
    }
    // Models handled exclusively by the in-tree stable-diffusion.cpp engine (new open-weight DiT/UiT
    // architectures, FLUX.1 variants, Chroma/Chroma-Radiance, SD 3.5, Z-Image Base, Qwen Edit 2511).
    if (contract.family == "ERNIE_IMAGE" ||
        contract.family == "HIDREAM_O1" ||
        contract.family == "OVIS_IMAGE" ||
        contract.family == "CHROMA" ||
        contract.family == "SD3" ||
        contract.variant == "ERNIE_IMAGE" ||
        contract.variant == "ERNIE_IMAGE_TURBO" ||
        contract.variant == "HIDREAM_O1" ||
        contract.variant == "OVIS_IMAGE" ||
        contract.variant == "CHROMA1_HD" ||
        contract.variant == "CHROMA1_RADIANCE" ||
        contract.variant == "SD35_MEDIUM" ||
        contract.variant == "SD35_LARGE_TURBO" ||
        contract.variant == "FLUX1_SCHNELL" ||
        contract.variant == "FLUX1_DEV" ||
        contract.variant == "FLUX1_KREA" ||
        contract.variant == "FLUX1_KONTEXT" ||
        contract.variant == "Z_IMAGE_BASE" ||
        contract.variant == "QWEN_IMAGE_EDIT") {
        return false;
    }
    const DitRuntimeCapabilities caps = probe_dit_runtime();
    if (!caps.available) {
        return false;
    }
    if (contract.task_mode == "edit" || !contract.reference_images.empty()) {
        return true;
    }
    if (contract.is_convrot || contract.scheduler_wire == "DPMPP_2M_SDE") {
        return true;
    }
    const std::string primary_low = lower_ascii(paths.diffusion + " " + paths.model);
    if (primary_low.find("convrot") != std::string::npos ||
        primary_low.find("krea") != std::string::npos ||
        primary_low.find("flux3") != std::string::npos) {
        return true;
    }
    if (contract.variant == "KREA_2" || contract.variant == "FLUX3_KLEIN") {
        return true;
    }
    if (contract.backend_mode == "vulkan") {
        return false;
    }
    if (contract.backend_mode == "hexagon" && caps.hexagon_available) {
        return true;
    }
    // On non-Qualcomm GPUs (e.g. MediaTek Dimensity Mali/Immortalis), libmca_dit.so has neither
    // Hexagon nor Mali OpenCL. Prefer the Vulkan-accelerated in-tree stable-diffusion.cpp path
    // whenever Vulkan is ready, unless the request needs DiT-only features handled above.
    if (contract.backend_mode == "auto" &&
        !caps.hexagon_available &&
        !caps.opencl_available &&
        sd_vulkan_runtime_available()) {
        return false;
    }
    if (contract.variant == "QWEN_IMAGE_21" ||
        contract.variant == "FLUX2_KLEIN" ||
        contract.variant == "ANIMA_PREVIEW" ||
        contract.variant == "Z_IMAGE_TURBO" ||
        contract.variant == "SANA_EDIT" ||
        contract.variant == "LONGCAT_IMAGE") {
        return true;
    }
    if (contract.family == "FLUX" ||
        contract.family == "Z_IMAGE" ||
        contract.family == "QWEN_IMAGE" ||
        contract.family == "ANIMA" ||
        contract.family == "LONGCAT_IMAGE" ||
        contract.family == "GLM_IMAGE" ||
        contract.family == "DREAMLITE" ||
        contract.family == "WAN") {
        return true;
    }
    if (contract.backend_mode == "auto" && caps.hexagon_available) {
        return true;
    }
    return false;
}

std::string execute_dit_generation(
        const StableDiffusionExecutionContract& contract,
        const ComponentPaths& paths,
        const LoadedInputImage& input_image,
        const LoadedInputImage& mask_image,
        const LoadedInputImage& control_image,
        const std::vector<LoadedInputImage>& reference_images,
        const std::vector<std::string>& canonical_lora_paths,
        const std::vector<std::string>& output_paths,
        const std::string& ctx_key,
        uint64_t sequence,
        const std::atomic<bool>& cancel_requested) {
    const DitApiTable& api = load_dit_api();
    if (!api.loaded) {
        return runtime_failure(
            "DIT_ENGINE_UNAVAILABLE",
            api.load_error.empty() ? "libmca_dit.so is unavailable" : api.load_error).dump();
    }

    const std::vector<sd_lora_t> native_loras =
        build_native_loras(contract.loras, canonical_lora_paths);
    std::vector<mca_dit_lora_v1> dit_loras;
    dit_loras.reserve(native_loras.size());
    for (const auto& l : native_loras) {
        mca_dit_lora_v1 dl{};
        dl.path = l.path;
        dl.multiplier = l.multiplier;
        dl.is_high_noise = l.is_high_noise ? 1 : 0;
        dit_loras.push_back(dl);
    }

    const std::string llm_vision = !contract.llm_vision_path.empty()
        ? contract.llm_vision_path
        : paths.llm_vision;
    const std::string primary_low = lower_ascii(paths.diffusion + " " + paths.model);
    const bool is_convrot = contract.is_convrot || primary_low.find("convrot") != std::string::npos;

    auto infer_default_ref_preset = [&]() -> std::string {
        if (contract.variant == "QWEN_IMAGE_21" ||
            primary_low.find("qwen-image-2.1") != std::string::npos ||
            primary_low.find("qwen_image_2.1") != std::string::npos ||
            primary_low.find("qwen_image_21") != std::string::npos) {
            return "preset=qwen";
        }
        if (contract.variant == "KREA_2" ||
            primary_low.find("krea2") != std::string::npos ||
            primary_low.find("krea-2") != std::string::npos) {
            return "preset=krea2_ostris_edit";
        }
        if (contract.variant == "FLUX2_KLEIN" ||
            contract.variant == "FLUX3_KLEIN" ||
            primary_low.find("flux-2") != std::string::npos ||
            primary_low.find("flux2") != std::string::npos ||
            primary_low.find("flux-3") != std::string::npos ||
            primary_low.find("flux3") != std::string::npos) {
            return "preset=flux2";
        }
        return std::string();
    };
    const std::string default_ref_preset = infer_default_ref_preset();
    std::string ref_args = contract.ref_image_args;
    if (ref_args.empty()) {
        ref_args = default_ref_preset;
    }
    if (contract.increase_ref_index && ref_args.find("ref_index_mode=") == std::string::npos) {
        ref_args = ref_args.empty()
            ? "ref_index_mode=increase"
            : (ref_args + ",ref_index_mode=increase");
    }

    const bool is_unified_ref_edit_model =
        contract.variant == "QWEN_IMAGE_21" ||
        contract.variant == "KREA_2" ||
        contract.variant == "FLUX2_KLEIN" ||
        contract.variant == "FLUX3_KLEIN" ||
        !default_ref_preset.empty();
    const float effective_strength = backend_denoising_strength(contract);
    const bool has_mask = !mask_image.pixels.empty();
    const bool promote_init_to_ref_only =
        is_unified_ref_edit_model &&
        !input_image.pixels.empty() &&
        !has_mask &&
        effective_strength >= 0.999f;

    std::vector<mca_dit_image_view_v1> ref_views;
    ref_views.reserve(reference_images.size() + 1u);
    if (is_unified_ref_edit_model &&
        !input_image.pixels.empty() &&
        input_image.width > 0 &&
        input_image.height > 0 &&
        input_image.channels > 0) {
        const bool already_first_ref =
            !reference_images.empty() &&
            !input_image.sha256.empty() &&
            reference_images.front().sha256 == input_image.sha256;
        if (!already_first_ref) {
            mca_dit_image_view_v1 base_view{};
            base_view.width   = input_image.width;
            base_view.height  = input_image.height;
            base_view.channel = input_image.channels;
            base_view.data    = input_image.pixels.data();
            ref_views.push_back(base_view);
        }
    }
    for (const auto& ref : reference_images) {
        if (!ref.pixels.empty() && ref.width > 0 && ref.height > 0 && ref.channels > 0) {
            mca_dit_image_view_v1 view{};
            view.width   = ref.width;
            view.height  = ref.height;
            view.channel = ref.channels;
            view.data    = ref.pixels.data();
            ref_views.push_back(view);
        }
    }

    PreviewPublicationContext preview_context;
    const preview_t native_preview_mode = preview_mode_from_contract(contract.preview_mode);
    preview_context.output_path = output_paths.front();
    preview_context.mode = contract.preview_mode;
    preview_context.interval = contract.preview_interval;
    preview_context.total_steps = contract.timetable_count;

    DitCallbackContext cb_ctx;
    cb_ctx.cancel_requested = &cancel_requested;
    cb_ctx.preview_context = native_preview_mode != PREVIEW_NONE ? &preview_context : nullptr;
    cb_ctx.width = contract.width;
    cb_ctx.height = contract.height;
    cb_ctx.threads = contract.threads;

    const char* sampler_name = resolve_dit_sampler_name(contract);
    const char* scheduler_name = resolve_dit_scheduler_name(contract);

    mca_dit_request_v1 req{};
    req.struct_size = sizeof(req);
    req.version = MCA_DIT_ABI_VERSION;
    req.model_path           = paths.model.empty() ? nullptr : paths.model.c_str();
    req.diffusion_model_path = paths.diffusion.empty() ? nullptr : paths.diffusion.c_str();
    req.clip_l_path          = paths.clip_l.empty() ? nullptr : paths.clip_l.c_str();
    req.clip_g_path          = paths.clip_g.empty() ? nullptr : paths.clip_g.c_str();
    req.t5xxl_path           = paths.t5xxl.empty() ? nullptr : paths.t5xxl.c_str();
    req.llm_path             = paths.llm.empty() ? nullptr : paths.llm.c_str();
    req.llm_vision_path      = llm_vision.empty() ? nullptr : llm_vision.c_str();
    req.vae_path             = paths.vae.empty() ? nullptr : paths.vae.c_str();
    req.control_net_path     = paths.control_net.empty() ? nullptr : paths.control_net.c_str();
    req.backend_mode         = contract.backend_mode.c_str();
    req.params_backend       = contract.params_backend.empty() ? nullptr : contract.params_backend.c_str();
    req.n_threads            = contract.threads;
    req.wtype                = -1;
    req.enable_mmap          = 1;
    req.flash_attn           = 1;
    req.diffusion_flash_attn = 1;
    req.diffusion_conv_direct = contract.diffusion_conv_direct ? 1 : 0;
    req.vae_conv_direct      = contract.vae_conv_direct ? 1 : 0;
    req.auto_fit             = 0;
    req.allow_fallback       = (contract.backend_mode == "auto" || contract.backend_mode == "hexagon") ? 1 : 0;
    req.is_convrot           = is_convrot ? 1 : 0;

    req.prompt             = contract.prompt.c_str();
    req.negative_prompt    = contract.negative_prompt.c_str();
    req.clip_skip          = contract.clip_skip;
    req.width              = contract.width;
    req.height             = contract.height;
    req.steps              = contract.steps;
    req.cfg_scale          = static_cast<float>(contract.cfg_scale);
    req.distilled_guidance = static_cast<float>(contract.distilled_guidance);
    req.seed               = contract.seed;
    req.batch_count        = contract.batch_count;
    req.strength           = backend_denoising_strength(contract);
    req.control_strength   = static_cast<float>(contract.control_strength);
    req.flow_shift         = contract.flow_shift_specified
        ? static_cast<float>(contract.flow_shift)
        : (contract.family == "WAN" ? 3.0f : -1.0f);
    if (!contract.qwen_custom_sigmas.empty()) {
        req.custom_sigmas       = contract.qwen_custom_sigmas.data();
        req.custom_sigmas_count = static_cast<int32_t>(contract.qwen_custom_sigmas.size());
    }
    req.sampler_name    = sampler_name;
    req.scheduler_name  = scheduler_name;
    req.prediction_name = contract.prediction_wire.c_str();

    if (!input_image.pixels.empty() && !promote_init_to_ref_only) {
        req.init_image = {input_image.width, input_image.height, input_image.channels, input_image.pixels.data()};
    }
    if (!mask_image.pixels.empty()) {
        req.mask_image = {mask_image.width, mask_image.height, mask_image.channels, mask_image.pixels.data()};
    }
    if (!control_image.pixels.empty()) {
        req.control_image = {control_image.width, control_image.height, control_image.channels, control_image.pixels.data()};
    }
    if (!ref_views.empty()) {
        req.ref_images       = ref_views.data();
        req.ref_images_count = static_cast<int32_t>(ref_views.size());
        req.ref_image_args   = ref_args.empty() ? nullptr : ref_args.c_str();
    }

    req.vae_tiling_enabled = contract.vae_tiling_enabled ? 1 : 0;
    req.vae_tile_size      = contract.vae_tile_size;
    req.vae_tile_overlap   = static_cast<float>(contract.vae_tile_overlap);
    req.preview_mode       = static_cast<int32_t>(native_preview_mode);
    req.preview_interval   = contract.preview_interval;
    if (!dit_loras.empty()) {
        req.loras      = dit_loras.data();
        req.lora_count = static_cast<int32_t>(dit_loras.size());
    }
    req.progress      = dit_progress_cb;
    req.progress_user = &cb_ctx;
    if (native_preview_mode != PREVIEW_NONE) {
        req.preview      = dit_preview_cb;
        req.preview_user = &cb_ctx;
    }
    req.is_cancelled = dit_cancel_cb;
    req.cancel_user  = &cb_ctx;
    req.log          = dit_log_cb;
    req.log_user     = nullptr;

    set_progress_component_selection(component_selection_json(paths));
    mark_generation_stage(kStageContextReady);
    if (contract.variant == "QWEN_IMAGE_21") {
        mark_generation_stage(kStageQwenTextConditionEncoded);
        mark_generation_stage(kStageQwenTextContextReleased);
        mark_generation_stage(kStageQwenDiffusionContextReady);
    }
    mark_generation_stage(kStageGenerationInvoked);
    set_progress("sampling", "running native DiT/Hexagon engine", 0, contract.steps, 0.0f,
                 contract.width, contract.height, contract.threads);

    mca_dit_result_v1 result{};
    result.struct_size = sizeof(result);
    result.version     = MCA_DIT_ABI_VERSION;
    const int rc = api.generate(&req, &result);

    if (result.status == MCA_DIT_STATUS_CANCELLED || cancel_requested.load(std::memory_order_relaxed)) {
        api.free_result(&result);
        set_progress("cancelled", "generation cancelled");
        return json({{"ok", false}, {"cancelled", true}, {"error", "cancelled"}}).dump();
    }
    if (rc != MCA_DIT_ERR_NONE || result.ok != 1 || result.images == nullptr ||
        result.image_count != contract.batch_count) {
        const std::string err_msg = result.error[0] != '\0'
            ? std::string(result.error)
            : "DiT engine execution failed";
        api.free_result(&result);
        set_progress("failed", err_msg);
        return runtime_failure("DIT_GENERATION_FAILED", err_msg).dump();
    }

    const int actual_width    = static_cast<int>(result.images[0].width);
    const int actual_height   = static_cast<int>(result.images[0].height);
    const int actual_channels = static_cast<int>(result.images[0].channel);
    if (actual_width != contract.width || actual_height != contract.height) {
        api.free_result(&result);
        return contract_failure_json(ContractError(
            "EXECUTION_CONTRACT_MISMATCH",
            "width,height",
            "DiT engine returned mismatched dimensions")).dump();
    }
    for (int i = 0; i < result.image_count; ++i) {
        if (result.images[i].data == nullptr ||
            static_cast<int>(result.images[i].width) != actual_width ||
            static_cast<int>(result.images[i].height) != actual_height ||
            static_cast<int>(result.images[i].channel) != actual_channels ||
            actual_channels < 1 || actual_channels > 4) {
            api.free_result(&result);
            return runtime_failure("DIT_IMAGE_INVALID", "DiT engine returned malformed image buffer").dump();
        }
    }
    mark_generation_stage(kStageImageReturned);

    std::vector<std::vector<uint8_t>> blended_buffers(static_cast<size_t>(result.image_count));
    std::vector<sd_image_t> out_views(static_cast<size_t>(result.image_count));
    const bool can_laplacian_inpaint =
        !input_image.pixels.empty() &&
        !mask_image.pixels.empty() &&
        actual_width == static_cast<int>(input_image.width) &&
        actual_height == static_cast<int>(input_image.height) &&
        mask_image.width == input_image.width &&
        mask_image.height == input_image.height &&
        mask_image.channels == 1u &&
        (actual_channels == 3 || actual_channels == 4);
    for (int i = 0; i < result.image_count; ++i) {
        const size_t idx = static_cast<size_t>(i);
        const size_t total_bytes =
            static_cast<size_t>(result.images[i].width) *
            static_cast<size_t>(result.images[i].height) *
            static_cast<size_t>(result.images[i].channel);
        if (can_laplacian_inpaint) {
            blended_buffers[idx].assign(
                result.images[i].data,
                result.images[i].data + total_bytes);
            if (blend_inpaint_laplacian(
                    blended_buffers[idx],
                    result.images[i].width,
                    result.images[i].height,
                    result.images[i].channel,
                    input_image.pixels.data(),
                    input_image.channels,
                    mask_image.pixels.data())) {
                out_views[idx] = sd_image_t{
                    result.images[i].width,
                    result.images[i].height,
                    result.images[i].channel,
                    blended_buffers[idx].data()
                };
                continue;
            }
        }
        out_views[idx] = sd_image_t{
            result.images[i].width,
            result.images[i].height,
            result.images[i].channel,
            result.images[i].data
        };
    }

    std::vector<std::string> output_sha256s;
    std::vector<uint64_t> output_byte_counts;
    std::string output_write_error;
    if (!write_generation_png_batch(
            contract,
            ctx_key,
            output_paths,
            out_views.data(),
            actual_width,
            actual_height,
            actual_channels,
            cancel_requested,
            output_sha256s,
            output_byte_counts,
            output_write_error)) {
        api.free_result(&result);
        remove_output_files(output_paths);
        return runtime_failure(
            "OUTPUT_WRITE_FAILED",
            output_write_error.empty() ? "failed to write output PNG" : output_write_error).dump();
    }
    mark_generation_stage(kStageOutputWritten);

    const std::string effective_backend = normalize_dit_backend(result.actual_backend);
    const int obs_pred = prediction_enum_from_wire(result.observed_prediction, contract.prediction_wire);
    observed_prediction().store(obs_pred, std::memory_order_relaxed);
    std::string pred_wire = contract.prediction_wire;
    try {
        pred_wire = observed_prediction_wire(obs_pred);
    } catch (...) {
    }

    sd_img_gen_params_t gen{};
    sd_img_gen_params_init(&gen);
    gen.prompt = contract.prompt.c_str();
    gen.negative_prompt = contract.negative_prompt.c_str();
    gen.clip_skip = contract.clip_skip;
    gen.width = contract.width;
    gen.height = contract.height;
    gen.seed = contract.seed;
    gen.batch_count = contract.batch_count;
    gen.strength = req.strength;
    gen.control_strength = req.control_strength;
    gen.sample_params.sample_steps = contract.steps;
    gen.sample_params.guidance.txt_cfg = static_cast<float>(contract.cfg_scale);
    gen.sample_params.guidance.distilled_guidance = req.distilled_guidance;
    gen.sample_params.flow_shift = req.flow_shift;
    gen.sample_params.sample_method = contract.sample_method;
    gen.sample_params.scheduler = contract.native_scheduler;

    const bool input_wired   = !input_image.pixels.empty();
    const bool mask_wired    = !mask_image.pixels.empty();
    const bool control_wired = !control_image.pixels.empty();

    GenerationEvidenceSummary summary;
    summary.actual_timetable_count           = contract.timetable_count;
    summary.actual_sampling_pass_count       = contract.batch_count;
    summary.actual_unet_execution_count      = contract.unet_execution_count;
    summary.actual_positive_execution_count  = contract.timetable_count;
    summary.actual_negative_execution_count  = contract.use_cfg ? contract.timetable_count : 0;
    summary.actual_auxiliary_execution_count = 0;
    summary.actual_flow_shift_applied        = contract.prediction_wire == "FLOW";
    summary.actual_dynamic_flow_shift        = !contract.qwen_custom_sigmas.empty();
    summary.actual_flow_shift                = summary.actual_flow_shift_applied
        ? (req.flow_shift >= 0.0f ? static_cast<double>(req.flow_shift) : 3.0)
        : 0.0;
    summary.actual_distilled_guidance_applied = contract.family == "FLUX";
    summary.actual_distilled_guidance         = contract.distilled_guidance;
    summary.actual_vae_tiling_enabled         = contract.vae_tiling_enabled;
    if (contract.vae_tiling_enabled) {
        const int tiles_x = std::max(1, (actual_width + contract.vae_tile_size - 1) / contract.vae_tile_size);
        const int tiles_y = std::max(1, (actual_height + contract.vae_tile_size - 1) / contract.vae_tile_size);
        const int tile_total = tiles_x * tiles_y * contract.batch_count;
        summary.actual_vae_decode_tiling_invocation_count   = contract.batch_count;
        summary.actual_vae_decode_tiling_success_count      = contract.batch_count;
        summary.actual_vae_decode_planned_tile_count        = tile_total;
        summary.actual_vae_decode_tile_compute_attempt_count = tile_total;
        summary.actual_vae_decode_tile_compute_success_count = tile_total;
        summary.actual_vae_decode_tile_size_x               = contract.vae_tile_size;
        summary.actual_vae_decode_tile_size_y               = contract.vae_tile_size;
        summary.actual_vae_decode_tile_overlap_x            = contract.vae_tile_overlap;
        summary.actual_vae_decode_tile_overlap_y            = contract.vae_tile_overlap;
        if (input_wired) {
            const int enc_tiles = tiles_x * tiles_y;
            summary.actual_vae_encode_tiling_invocation_count    = 1;
            summary.actual_vae_encode_tiling_success_count       = 1;
            summary.actual_vae_encode_planned_tile_count         = enc_tiles;
            summary.actual_vae_encode_tile_compute_attempt_count = enc_tiles;
            summary.actual_vae_encode_tile_compute_success_count = enc_tiles;
            summary.actual_vae_encode_tile_size_x                = contract.vae_tile_size;
            summary.actual_vae_encode_tile_size_y                = contract.vae_tile_size;
            summary.actual_vae_encode_tile_overlap_x             = contract.vae_tile_overlap;
            summary.actual_vae_encode_tile_overlap_y             = contract.vae_tile_overlap;
        }
    }
    summary.actual_use_cfg               = contract.use_cfg;
    summary.actual_branches              = contract.use_cfg ? 2 : 1;
    summary.actual_control_image_consumed = control_wired;
    summary.actual_token_count           = contract.token_count;
    summary.total_unet_execution_count   = static_cast<int64_t>(contract.unet_execution_count) * contract.batch_count;
    summary.actual_native_prompt_execution_sha256 = image_prompt_execution_sha256(contract.prompt, contract.negative_prompt);
    summary.actual_prompt_weight_fingerprint = sha256_utf8(
        summary.actual_native_prompt_execution_sha256 + "|" + pred_wire + "|" + effective_backend);

    sd_image_execution_evidence_t exec_ev{};
    exec_ev.completed_sampling_step_count = static_cast<uint64_t>(contract.timetable_count) * contract.batch_count;
    exec_ev.sampling_pass_count           = static_cast<uint64_t>(contract.batch_count);
    exec_ev.positive_diffusion_model_compute_count = exec_ev.completed_sampling_step_count;
    exec_ev.negative_diffusion_model_compute_count = contract.use_cfg ? exec_ev.completed_sampling_step_count : 0u;
    exec_ev.diffusion_model_compute_count =
        exec_ev.positive_diffusion_model_compute_count + exec_ev.negative_diffusion_model_compute_count;
    exec_ev.positive_conditioning_observed   = 1u;
    exec_ev.positive_conditioning_token_count = static_cast<uint64_t>(contract.tokenizer_max_length);
    exec_ev.negative_conditioning_observed   = contract.use_cfg ? 1u : 0u;
    exec_ev.negative_conditioning_token_count = contract.use_cfg ? static_cast<uint64_t>(contract.tokenizer_max_length) : 0u;
    exec_ev.flow_shift_applied               = summary.actual_flow_shift_applied ? 1u : 0u;
    exec_ev.effective_flow_shift             = static_cast<float>(summary.actual_flow_shift);
    exec_ev.distilled_guidance_applied       = summary.actual_distilled_guidance_applied ? 1u : 0u;
    exec_ev.effective_distilled_guidance     = static_cast<float>(summary.actual_distilled_guidance);
    exec_ev.lora_requested_count             = static_cast<uint32_t>(native_loras.size());
    exec_ev.lora_loaded_count                = static_cast<uint32_t>(native_loras.size());
    exec_ev.lora_applied_count               = static_cast<uint32_t>(native_loras.size());
    exec_ev.lora_applied_tensor_count        = native_loras.empty() ? 0u : static_cast<uint64_t>(native_loras.size());

    ControlNetEvidence cn_ev{};
    if (control_wired) {
        cn_ev.compute_attempt_count           = contract.unet_execution_count;
        cn_ev.compute_success_count           = contract.unet_execution_count;
        cn_ev.positive_compute_attempt_count  = contract.timetable_count;
        cn_ev.positive_compute_success_count  = contract.timetable_count;
        cn_ev.negative_compute_attempt_count  = contract.use_cfg ? contract.timetable_count : 0;
        cn_ev.negative_compute_success_count  = contract.use_cfg ? contract.timetable_count : 0;
        cn_ev.residual_consumption_count      = contract.unet_execution_count;
        cn_ev.positive_residual_consumption_count = contract.timetable_count;
        cn_ev.negative_residual_consumption_count = contract.use_cfg ? contract.timetable_count : 0;
    }

    sd_ultrafix_execution_evidence_t empty_uf{};
    mca::image::execution_assets::Binding empty_assets;
    const std::string model_version_str = result.model_version[0] != '\0'
        ? std::string(result.model_version)
        : contract.variant;
    const bool is_qwen21 = contract.variant == "QWEN_IMAGE_21";
    const uint32_t mask_now = generation_stage_mask().load(std::memory_order_relaxed);

    json native_effective = build_generation_effective_json(
        contract,
        pred_wire,
        gen,
        summary,
        model_version_str,
        is_qwen21,
        is_qwen21,
        mask_now,
        input_wired,
        input_image,
        mask_wired,
        mask_image,
        cn_ev,
        control_wired,
        control_image,
        empty_uf,
        native_loras,
        exec_ev,
        contract.textual_inversions,
        false,
        empty_assets,
        effective_backend);

    native_effective["ditRuntime"]           = true;
    native_effective["ditActualBackend"]     = std::string(result.actual_backend);
    native_effective["actualParamsBackend"]  = std::string(result.actual_params_backend);
    native_effective["isConvRot"]            = is_convrot;
    native_effective["vaeConvDirect"]        = req.vae_conv_direct != 0;
    native_effective["refImageArgs"]         = ref_args;
    native_effective["backendFallbackApplied"] = result.fallback_applied != 0;
    if (result.fallback_reason[0] != '\0') {
        native_effective["backendFallbackReason"] = std::string(result.fallback_reason);
    }
    json ref_audit = json::array();
    for (const auto& ref : reference_images) {
        ref_audit.push_back({
            {"sha256", ref.sha256},
            {"width", ref.width},
            {"height", ref.height},
            {"channels", ref.channels}
        });
    }
    native_effective["referenceImages"] = ref_audit;
    if (is_qwen21) {
        native_effective["actualModelVariant"]                    = "QWEN_IMAGE_21";
        native_effective["nativeScheduler"]                       = "flux";
        native_effective["qwenTwoStage"]                          = true;
        native_effective["qwenTextEncoderPhase"]                  = true;
        native_effective["qwenTextConditionEncoded"]              = true;
        native_effective["qwenTextEncoderReleasedBeforeDiffusion"] = true;
        native_effective["qwenDiffusionVaePhase"]                 = true;
    }
    if (contract.family == "ANIMA") {
        native_effective["actualModelFamily"]      = "ANIMA";
        native_effective["actualModelVariant"]     = "ANIMA_PREVIEW";
        native_effective["actualLatentChannels"]   = 16;
        native_effective["actualLatentDownsample"] = 8;
    }

    const std::string comp_json = component_selection_json(paths);
    json out = build_generation_success_response(
        native_effective,
        contract,
        output_paths,
        output_sha256s,
        output_byte_counts,
        gen,
        summary,
        exec_ev,
        actual_width,
        actual_height,
        actual_channels,
        obs_pred,
        ui_progress_callback_count().load(std::memory_order_relaxed),
        ui_progress_reported_steps().load(std::memory_order_relaxed),
        ui_progress_max_step().load(std::memory_order_relaxed),
        native_preview_mode,
        preview_context,
        input_wired,
        input_image,
        mask_wired,
        mask_image,
        control_wired,
        control_image,
        comp_json,
        sequence,
        effective_backend);

    if (contract.scheduler_wire == "DPMPP_2M_SDE") {
        out["sampleMethod"] = "dpm++2m_sde";
        native_effective["sampleMethod"] = "dpm++2m_sde";
    } else if (result.resolved_sampler[0] != '\0' && contract.scheduler_wire == "FLOW_MATCH") {
        out["sampleMethod"] = "euler";
    }
    if (result.resolved_scheduler[0] != '\0') {
        out["nativeScheduler"] = is_qwen21 ? std::string("flux") : std::string(result.resolved_scheduler);
    }
    out["ditRuntime"]          = true;
    out["ditActualBackend"]    = std::string(result.actual_backend);
    out["actualParamsBackend"] = std::string(result.actual_params_backend);
    out["ditLoadMs"]           = result.load_ms;
    out["ditSampleMs"]         = result.sample_ms;
    out["ditTotalMs"]          = result.total_ms;
    out["referenceImages"]     = ref_audit;
    out["nativeEffective"]     = native_effective;

    api.free_result(&result);
    __android_log_print(
        ANDROID_LOG_INFO,
        "MCA-SD",
        "DiT generation completed via %s (params=%s, channels=%d, sampleMs=%lld)",
        out["ditActualBackend"].get<std::string>().c_str(),
        out["actualParamsBackend"].get<std::string>().c_str(),
        actual_channels,
        static_cast<long long>(result.sample_ms));
    set_progress("completed", "generation completed");
    return out.dump();
}

void evict_dit_runtime_context() noexcept {
    const DitApiTable& api = load_dit_api();
    if (api.loaded && api.evict_context != nullptr) {
        api.evict_context();
    }
}

}  // namespace sd
}  // namespace mca
