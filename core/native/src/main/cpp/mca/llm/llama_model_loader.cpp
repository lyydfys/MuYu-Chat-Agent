#include "mca/llm/llama_model_loader.hpp"

#include <algorithm>
#include <fstream>
#include <list>
#include <memory>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#if MCA_WITH_LLAMA_CPP
#include <dlfcn.h>
#include "ggml-backend.h"
#include "llama.h"
#include "common.h"
#include "chat.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "sampling.h"
#include "src/llama-ext.h"
#include "llama_load_failure_policy.hpp"
#include "llama_model_device_policy.hpp"
#include "llama_model_memory_policy.hpp"
#include "mca/llm/llama_expert_prefetch.hpp"
#include "mca/llm/llama_dflash.hpp"
#include "mca/llm/moe_expert_mapping.hpp"
#include "mca/llm/moe_cache_budget.hpp"
#ifdef MCA_HTP_SLIDE_LAB
#include "mca/llm/moe_lco_window.hpp"
#include "mca/llm/minicpm_lco.hpp"
#include <sys/system_properties.h>
#endif
#include "mca/llm/llama_resident_pin.hpp"
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif
#endif

#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "mca/llm/llm_backend_loader.hpp"
#include "mca/request/llama_request_parser.hpp"

#if MCA_WITH_LLAMA_CPP
extern "C" void mca_llama_set_model_mmap_prefetch_enabled(bool enabled) noexcept;
#endif

namespace mca {
namespace llm {

std::uint64_t regular_file_size_bytes(const std::string &path) {
    struct stat st{};
    if (stat(path.c_str(), &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0) {
        return 0;
    }
    return static_cast<std::uint64_t>(st.st_size);
}

GgufHeaderProbe probe_gguf_header(const std::string &path) {
    std::ifstream input(path, std::ios::binary);
    if (!input.is_open()) return GgufHeaderProbe::UNREADABLE;

    char header[24] = {};
    input.read(header, static_cast<std::streamsize>(sizeof(header)));
    const std::streamsize bytes_read = input.gcount();
    if (bytes_read < 4) return GgufHeaderProbe::TRUNCATED;
    if (header[0] != 'G' || header[1] != 'G' || header[2] != 'U' || header[3] != 'F') {
        return GgufHeaderProbe::INVALID_MAGIC;
    }
    return bytes_read == static_cast<std::streamsize>(sizeof(header))
           ? GgufHeaderProbe::VALID
           : GgufHeaderProbe::TRUNCATED;
}

bool LlamaModelLoader::ensure_backends_loaded(
        const std::string &native_lib_dir,
        void *&android_opencl_handle,
        void *&mca_opencl_dispatch_handle,
        bool &backend_initialized,
        size_t &backend_device_count,
        size_t &backend_gpu_device_count,
        bool &gpu_offload_supported,
        std::string &backend_load_diagnostic,
        std::string &last_error) {
    backend_load_diagnostic.clear();
    const bool android_opencl_available =
            load_android_opencl_runtime_if_available_locked(android_opencl_handle, backend_load_diagnostic);
    load_mca_hexagon_backend(native_lib_dir, backend_load_diagnostic);
    load_mca_ggml_backends(native_lib_dir, backend_load_diagnostic);

    if (!native_lib_dir.empty()) {
        const std::string mca_opencl = join_path(native_lib_dir, "libggml-opencl-mca.so");
        if (file_exists(mca_opencl) && android_opencl_available) {
#if MCA_WITH_LLAMA_CPP
            if (ggml_backend_load(mca_opencl.c_str()) == nullptr) {
                backend_load_diagnostic += " MCA OpenCL backend failed to register: " + mca_opencl + ".";
            } else {
                backend_load_diagnostic += " MCA OpenCL backend registered: " + mca_opencl + ".";
#if defined(__ANDROID__) && defined(__aarch64__)
                if (mca_opencl_dispatch_handle == nullptr) {
                    mca_opencl_dispatch_handle = dlopen(mca_opencl.c_str(), RTLD_NOW | RTLD_LOCAL);
                }
#endif
            }
#endif
        }
    }
#if MCA_WITH_LLAMA_CPP
    if (!backend_initialized) {
        llama_backend_init();
        backend_initialized = true;
    }
    backend_device_count = ggml_backend_dev_count();
    backend_gpu_device_count = 0;
    for (size_t i = 0; i < backend_device_count; ++i) {
        if (ggml_backend_dev_type(ggml_backend_dev_get(i)) != GGML_BACKEND_DEVICE_TYPE_CPU) {
            backend_gpu_device_count++;
        }
    }
    gpu_offload_supported = llama_supports_gpu_offload() && backend_gpu_device_count > 0;
    if (backend_device_count > 0) return true;
#endif

    last_error += "No llama.cpp ggml backend devices are registered. ";
    last_error += "nativeLibDir=" + native_lib_dir + ". ";
    last_error += "Backend files: " + list_ggml_backend_files(native_lib_dir) + ". ";
    last_error += "On Android, dynamic GGML backends require extracted native libraries; keep android:extractNativeLibs=\"true\" / jniLibs.useLegacyPackaging=true.";
    return false;
}

bool LlamaModelLoader::resolve_backend_config(
        const RuntimeConfig &requested,
        RuntimeConfig &effective,
        bool allow_cpu_fallback,
        bool gpu_offload_supported,
        size_t backend_gpu_device_count,
        const std::string &backend_load_diagnostic,
        std::string &error) {
    effective = requested;
    const bool force_gpu = requested.n_gpu_layers == -2 || requested.n_gpu_layers > 0;
    if (force_gpu && !gpu_offload_supported && !allow_cpu_fallback) {
        error = "n_gpu_layers requests GPU offload, but this APK has no usable non-CPU llama.cpp backend.";
        if (!backend_load_diagnostic.empty()) {
            error += " Backend diagnostics: " + backend_load_diagnostic;
        }
        return false;
    }

    if (requested.n_cpu_moe > 0 && (!gpu_offload_supported || requested.moe_cache_mib > 0)) {
        effective.n_cpu_moe = 0;
    } else if (requested.n_cpu_moe > 0 && requested.n_gpu_layers == 0) {
        error = "n_cpu_moe requires GPU offload; n_gpu_layers is 0.";
        return false;
    }
    if (backend_gpu_device_count > 0 && requested.main_gpu >= (int) backend_gpu_device_count &&
        requested.n_gpu_layers != 0) {
        error = "main_gpu exceeds the registered non-CPU backend device count.";
        return false;
    }
    if (!gpu_offload_supported) {
        effective.moe_cache_mib = 0;
        if (requested.main_gpu != 0 && force_gpu && !allow_cpu_fallback) {
            error = "main_gpu must be 0 when no GPU backend is registered.";
            return false;
        }
        if (requested.n_gpu_layers == -1 || allow_cpu_fallback) {
            effective.n_gpu_layers = 0;
        }
        effective.main_gpu = 0;
        effective.split_mode = "none";
    } else if (requested.n_gpu_layers == 0) {
        effective.main_gpu = 0;
        effective.split_mode = "none";
    }
    if (requested.spec_type != "none" && !paired_prefix_enabled(effective)) {
        effective.cache_reuse = 0;
    }
    if (effective.moe_cache_mib > 0 &&
        (effective.n_ubatch > 32 || effective.n_batch % effective.n_ubatch != 0)) {
        effective.n_ubatch = std::min(effective.n_batch, 32);
        while (effective.n_batch % effective.n_ubatch != 0) --effective.n_ubatch;
    }
    return true;
}

bool LlamaModelLoader::configure_sampler(
        llama_model *model,
        const std::string &params_json,
        const RuntimeConfig &effective_config,
        common_sampler *&sampler,
        float &sampling_temp,
        int &sampling_top_k,
        float &sampling_top_p,
        float &sampling_min_p,
        float &sampling_repeat_penalty,
        float &sampling_presence_penalty,
        float &sampling_frequency_penalty,
        int &sampling_repeat_last_n,
        std::string &last_error) {
#if MCA_WITH_LLAMA_CPP
    if (sampler != nullptr) {
        common_sampler_free(sampler);
        sampler = nullptr;
    }
    common_params_sampling params;
    params.no_perf = !effective_config.perf;
    params.temp = mca::request::parse_float(params_json, "temperature", params.temp);
    params.top_k = mca::request::parse_int(params_json, "top_k", params.top_k);
    params.top_p = mca::request::parse_float(params_json, "top_p", params.top_p);
    params.min_p = mca::request::parse_float(params_json, "min_p", params.min_p);
    params.penalty_repeat = mca::request::parse_float_any(params_json, {"repeat_penalty", "repetition_penalty"}, params.penalty_repeat);
    params.penalty_present = mca::request::parse_float(params_json, "presence_penalty", params.penalty_present);
    params.penalty_freq = mca::request::parse_float(params_json, "frequency_penalty", params.penalty_freq);
    params.penalty_last_n = mca::request::parse_int_any(params_json, {"repeat_last_n", "penalty_last_n"}, params.penalty_last_n);
    const int seed = mca::request::parse_int(params_json, "seed", -1);
    if (seed >= 0) {
        params.seed = (uint32_t) seed;
    }

    sampling_temp = params.temp;
    sampling_top_k = params.top_k;
    sampling_top_p = params.top_p;
    sampling_min_p = params.min_p;
    sampling_repeat_penalty = params.penalty_repeat;
    sampling_presence_penalty = params.penalty_present;
    sampling_frequency_penalty = params.penalty_freq;
    sampling_repeat_last_n = params.penalty_last_n;

    sampler = common_sampler_init(model, params);
    if (sampler == nullptr) {
        last_error += "\ncommon_sampler_init returned null.";
        return false;
    }
    return true;
#else
    (void) model; (void) params_json; (void) effective_config; (void) sampler;
    (void) sampling_temp; (void) sampling_top_k; (void) sampling_top_p; (void) sampling_min_p;
    (void) sampling_repeat_penalty; (void) sampling_presence_penalty; (void) sampling_frequency_penalty;
    (void) sampling_repeat_last_n; (void) last_error;
    return true;
#endif
}

void LlamaModelLoader::free_llama_resources(
        llama_model *&model,
        llama_context *&context,
        llama_context *&mtp_context,
        llama_batch &batch,
        bool &batch_ready,
        common_chat_templates_ptr &chat_templates,
        common_sampler *&sampler,
        mtmd_context *&mtmd_context) {
#if MCA_WITH_LLAMA_CPP
    if (mtp_context != nullptr) {
        mca::llama::release_expert_prefetch(mtp_context);
        llama_free(mtp_context);
        mtp_context = nullptr;
    }
    if (mtmd_context != nullptr) {
        mtmd_free(mtmd_context);
        mtmd_context = nullptr;
    }
    if (sampler != nullptr) {
        common_sampler_free(sampler);
        sampler = nullptr;
    }
    chat_templates.reset();
    if (batch_ready) {
        llama_batch_free(batch);
        batch_ready = false;
    }
    if (context != nullptr) {
        mca::llama::release_expert_prefetch(context);
        llama_free(context);
        context = nullptr;
    }
    if (model != nullptr) {
        mca::llama::release_resident_pin(model);
        llama_model_free(model);
        model = nullptr;
    }
#else
    (void) model; (void) context; (void) mtp_context; (void) batch;
    (void) batch_ready; (void) chat_templates; (void) sampler; (void) mtmd_context;
#endif
}

#if MCA_WITH_LLAMA_CPP
// Experimental switch. The runtime profile schema has no field for it yet, so a
// sidecar file next to the model (or the legacy debug property) enables A/B runs
// without rewriting persisted settings. The sidecar works because the app can
// always read its own model directory; debug.* property reads are restricted for
// untrusted app domains on newer Android builds.
static bool expert_prefetch_requested(const RuntimeConfig &config, const std::string &model_path) {
    if (config.expert_prefetch) return true;
    const auto slash = model_path.find_last_of('/');
    if (slash != std::string::npos && slash > 0) {
        const std::string sidecar = model_path.substr(0, slash) + "/mca_expert_prefetch.on";
        if (access(sidecar.c_str(), F_OK) == 0) return true;
    }
#ifdef __ANDROID__
    char value[PROP_VALUE_MAX] = {0};
    if (__system_property_get("debug.mca.expert_prefetch", value) <= 0) return false;
    return value[0] == '1';
#else
    return false;
#endif
}
#endif

int LlamaModelLoader::load_model(
        const ModelLoadRequest &request,
        ModelLoadResult &result) {
#if MCA_WITH_LLAMA_CPP
    RuntimeConfig requested;
    std::string config_error;
    if (!parse_runtime_config(request.params_json, default_runtime_config(), requested, config_error)) {
        result.error_message = "Invalid llama runtime config: " + config_error;
        result.failure_code = "MCA_LOAD_RUNTIME_CONFIG_INVALID";
        return 12;
    }
    if (request.params_json.find("\"n_threads\"") != std::string::npos &&
        request.params_json.find("\"n_threads_batch\"") == std::string::npos) {
        requested.n_threads_batch = requested.n_threads;
        if (!validate_runtime_config(requested, config_error)) {
            result.error_message = "Invalid llama runtime config: " + config_error;
            result.failure_code = "MCA_LOAD_RUNTIME_CONFIG_INVALID";
            return 12;
        }
    }
    result.requested_config = requested;

    const std::string fallback_policy = mca::request::parse_string(
            request.params_json, "fallback_policy",
            requested.n_gpu_layers == -1 ? "allow_cpu" : "require_requested_backend");
    if (fallback_policy != "allow_cpu" && fallback_policy != "require_requested_backend") {
        result.failure_code = "MCA_BACKEND_FALLBACK_POLICY_INVALID";
        result.error_message = "Unsupported fallback_policy: " + fallback_policy;
        return 11;
    }

    RuntimeConfig effective;
    if (!resolve_backend_config(requested, effective, fallback_policy == "allow_cpu",
                               request.gpu_offload_supported,
                               request.backend_gpu_device_count,
                               request.backend_load_diagnostic,
                               config_error)) {
        result.error_message = "Unsupported llama runtime config: " + config_error;
        result.failure_code = "MCA_LOAD_RUNTIME_CONFIG_UNSUPPORTED";
        return 13;
    }
    result.effective_config = effective;
    result.spec_requested = effective.spec_type != "none";
    if (effective.moe_cache_mib > 0 && requested.n_cpu_moe != 0) {
        result.warning_message += "Expert cache maps all trunk experts. Ignoring partial n_cpu_moe.\n";
    }

    {
        std::ifstream input(request.model_path, std::ios::binary);
        if (!input.good()) {
            result.error_message = "Model file is not readable: " + request.model_path;
            result.failure_code = "MCA_LOAD_FILE_UNREADABLE";
            return 10;
        }
    }

    switch (probe_gguf_header(request.model_path)) {
        case GgufHeaderProbe::VALID:
            break;
        case GgufHeaderProbe::UNREADABLE:
            result.failure_code = "MCA_LOAD_FILE_UNREADABLE";
            result.error_message = "Model file became unreadable before GGUF header validation: " + request.model_path;
            return 10;
        case GgufHeaderProbe::INVALID_MAGIC:
            result.failure_code = "MCA_LOAD_GGUF_CORRUPT_OR_TRUNCATED";
            result.error_message = "Invalid GGUF magic in model file: " + request.model_path;
            return 1;
        case GgufHeaderProbe::TRUNCATED:
            result.failure_code = "MCA_LOAD_GGUF_CORRUPT_OR_TRUNCATED";
            result.error_message = "GGUF header is truncated: " + request.model_path;
            return 1;
    }

    if (fallback_policy == "require_requested_backend" && requested.n_gpu_layers != 0 &&
        (effective.n_gpu_layers == 0 || request.backend_gpu_device_count == 0)) {
        result.failure_code = "MCA_REQUESTED_BACKEND_UNAVAILABLE";
        result.error_message = "Requested GPU backend has no registered usable device. " + request.backend_load_diagnostic;
        return 11;
    }

    // A cache of mapped experts must use one HTP session. Generic layer
    // splitting can also select OpenCL and allocate a second set of buffers.
    ggml_backend_dev_t cache_devices[] = {nullptr, nullptr};
    mca::llama::ExpertLayoutCheck cache_layout = nullptr;
    mca::llama::ExpertMappingScope::SetLimit mapping_limit = nullptr;
    size_t mapping_window_mib = 0;
    bool page_backend = false;
    if (effective.moe_cache_mib > 0) {
        auto *reg = ggml_backend_reg_by_name("HTP");
        if (reg && ggml_backend_reg_dev_count(reg) > 0) {
            cache_devices[0] = ggml_backend_reg_dev_get(reg, 0);
            auto window = reinterpret_cast<size_t (*)()>(
                    ggml_backend_reg_get_proc_address(reg, "mca_htp_mapping_window_v1"));
            if (window) mapping_window_mib = window() >> 20;
            page_backend = ggml_backend_reg_get_proc_address(reg, "mca_htp_pages_v1") != nullptr;
            cache_layout = reinterpret_cast<mca::llama::ExpertLayoutCheck>(
                    ggml_backend_reg_get_proc_address(reg, "mca_htp_expert_layout_v1"));
            mapping_limit = reinterpret_cast<mca::llama::ExpertMappingScope::SetLimit>(
                    ggml_backend_reg_get_proc_address(reg, "mca_htp_moe_mapping_limit_v1"));
        }
        if (!cache_devices[0] && fallback_policy != "allow_cpu") {
            result.failure_code = "MCA_REQUESTED_BACKEND_UNAVAILABLE";
            result.error_message = "No registered HTP session for the expert cache. " + request.backend_load_diagnostic;
            return 11;
        }
    }
    const bool auto_gpu_cpu_fallback_allowed =
            fallback_policy == "allow_cpu" &&
            effective.n_gpu_layers != 0 &&
            effective.n_cpu_moe == 0;
    result.gpu_auto_fallback_applied = fallback_policy == "allow_cpu" &&
            requested.n_gpu_layers != 0 && effective.n_gpu_layers == 0;
    result.gpu_auto_fallback_reason = result.gpu_auto_fallback_applied
            ? "gpu_backend_unavailable: " + request.backend_load_diagnostic
            : (auto_gpu_cpu_fallback_allowed ? "pending" : "not_requested");

    result.model_file_size_bytes = regular_file_size_bytes(request.model_path);

    if (effective.n_gpu_layers != 0 && effective.moe_cache_mib == 0 &&
        effective.split_mode == "none" && effective.main_gpu == 0) {
        cache_devices[0] = nanbeige_preferred_device(request.model_path, result.model_file_size_bytes);
    }

    auto restore_load_state_for_attempt = [&]() {
        result.spec_requested = effective.spec_type != "none";
        result.spec_context_ready = false;
        result.model_architecture.clear();
        result.model_mtp_layers = 0;
        result.model_hybrid = false;
        result.model_recurrent = false;
    };

#ifdef MCA_MINICPM_LCO
    const auto placement = [&] {
        return mca::llama::lco_placement(request.model_path, result.model_file_size_bytes,
                effective.n_gpu_layers, effective.n_cpu_moe, effective.n_ubatch, effective.moe_cache_mib,
                effective.moe_cache_elastic, effective.spec_type);
    };
#endif
    auto load_model_for_effective_config = [&]() -> bool {
        mca::llama::ExpertMappingScope mapping(mapping_limit, effective.moe_cache_mib);
        llama_model_params model_params = llama_model_default_params();
        model_params.load_mode = load_mode_from_flags(effective.mmap, effective.mlock);
        model_params.load_mtp = effective.spec_type == "draft-mtp";
        model_params.n_gpu_layers = effective.n_gpu_layers;
        model_params.main_gpu = mca::llama::modelMainGpuForLoad(
                request.gpu_offload_supported,
                effective.n_gpu_layers,
                effective.main_gpu);
        model_params.split_mode = split_mode_from_name(effective.split_mode);
        // The CPU backend's repack extra buffer types duplicate every mmap'd Q4_K weight
        // into anonymous memory when the best CPU variant is active (q4_K_8x8). On a
        // 12 GB device the 7.9 GB MiniCPM5 model plus the repacked experts exceeds RAM
        // and the lowmemorykiller kills the load worker, so keep the plain CPU kernels.
        // Extra CPU bufts are the only extra bufts in this build; HTP tiling is part of
        // the HTP buffer type and is not affected.
        model_params.use_extra_bufts = false;

        std::list<std::string> moe_patterns;
        std::vector<llama_model_tensor_buft_override> tensor_overrides;
        if (effective.moe_cache_mib == 0 && cache_devices[0] && effective.n_gpu_layers != 0) {
            model_params.devices = cache_devices;
            model_params.no_host = true;
        }
        int mapped_layers = effective.n_cpu_moe;
        if (effective.moe_cache_mib > 0) {
            model_params.devices = cache_devices;
            model_params.no_host = true;
            model_params.use_extra_bufts = false;
            model_params.lazy_mode = LLAMA_LAZY_MODE_ON;
            // A partial CPU prefix would allocate full expert tensors for the
            // remaining layers before the cache is built. Only exempt MTP heads.
            mapped_layers = model_params.load_mtp
                    ? mca::llama::expert_cache_trunk_layers(request.model_path) : 0;
            if (mapped_layers == 0) {
                tensor_overrides.push_back({LLM_FFN_EXPS_REGEX, ggml_backend_cpu_buffer_type()});
            }
        }
        for (int i = 0; i < mapped_layers; ++i) {
            moe_patterns.push_back(llm_ffn_block_regex(i, LLM_FFN_EXPS_REGEX));
            tensor_overrides.push_back({moe_patterns.back().c_str(), ggml_backend_cpu_buffer_type()});
        }
        if (!tensor_overrides.empty()) {
            tensor_overrides.push_back({nullptr, nullptr});
            model_params.tensor_buft_overrides = tensor_overrides.data();
        }

        result.mmap_fallback_allowed = requested.moe_cache_mib == 0 && mca::llama::shouldRetryModelLoadWithoutMmap(
                load_mode_uses_mmap(model_params.load_mode),
                result.model_file_size_bytes);
        result.mmap_prefetch_enabled = requested.moe_cache_mib == 0 && load_mode_uses_mmap(model_params.load_mode) &&
                mca::llama::shouldPrefetchModelMmap(result.model_file_size_bytes);
        mca_llama_set_model_mmap_prefetch_enabled(result.mmap_prefetch_enabled);
#ifdef MCA_MINICPM_LCO
        result.model = mca_load_lco(request.model_path.c_str(), model_params, placement());
#else
        result.model = llama_model_load_from_file(request.model_path.c_str(), model_params);
#endif
        if (result.model == nullptr && result.mmap_fallback_allowed) {
            result.error_message += "\nRetrying model load with mmap=false.";
            model_params.load_mode = load_mode_from_flags(false, effective.mlock);
            effective.mmap = false;
            result.effective_config = effective;
            result.mmap_prefetch_enabled = false;
            mca_llama_set_model_mmap_prefetch_enabled(false);
            result.model = llama_model_load_from_file(request.model_path.c_str(), model_params);
        } else if (result.model == nullptr && load_mode_uses_mmap(model_params.load_mode)) {
            result.error_message += "\nLarge-model mmap load failed; unsafe mmap=false retry is disabled.";
        }
        return result.model != nullptr;
    };

    auto validate_loaded_model_for_effective_config = [&]() -> int {
        result.model_architecture = model_meta_string(result.model, "general.architecture");
        if (!model_supports_autoregressive_chat(result.model, result.model_architecture)) {
            result.error_message = "The selected GGUF is not an autoregressive chat model supported by the current generation path";
            if (!result.model_architecture.empty()) {
                result.error_message += ": architecture=" + result.model_architecture;
            }
            result.error_message += ".";
            result.failure_code = "MCA_LOAD_GGUF_NOT_AUTOREGRESSIVE_CHAT";
            free_llama_resources(result.model, result.context, result.mtp_context,
                                 result.batch, result.batch_ready, result.chat_templates,
                                 result.sampler, result.mtmd_context);
            return 18;
        }
        result.model_mtp_layers = model_mtp_layer_count(result.model);
        result.model_hybrid = llama_model_is_hybrid(result.model);
        result.model_recurrent = llama_model_is_recurrent(result.model);
        if (effective.spec_type == "draft-mtp" && !model_supports_requested_mtp(
                result.model_architecture,
                result.model_mtp_layers)) {
            result.error_message = result.model_mtp_layers <= 0
                    ? "draft-mtp was requested, but the GGUF has no nextn_predict_layers metadata/MTP head."
                    : "draft-mtp supports one MTP block for this architecture; multi-head chaining is currently supported only by Step35. "
                      "Model architecture=" + result.model_architecture +
                      ", MTP blocks=" + std::to_string(result.model_mtp_layers) + ".";
            result.failure_code = "MCA_LOAD_BUILD_UNSUPPORTED_QUANTIZATION_OR_OPERATION";
            free_llama_resources(result.model, result.context, result.mtp_context,
                                 result.batch, result.batch_ready, result.chat_templates,
                                 result.sampler, result.mtmd_context);
            return 17;
        }
        if (effective.n_cpu_moe > llama_model_n_layer(result.model)) {
            result.error_message = "n_cpu_moe exceeds the model layer count (" +
                    std::to_string(llama_model_n_layer(result.model)) + ").";
            result.failure_code = "MCA_LOAD_RUNTIME_CONFIG_UNSUPPORTED";
            free_llama_resources(result.model, result.context, result.mtp_context,
                                 result.batch, result.batch_ready, result.chat_templates,
                                 result.sampler, result.mtmd_context);
            return 14;
        }
        return 0;
    };

    llama_context_params ctx_params{};
    uint32_t speculative_rollback_window = 0;
    int n_threads = 0;
    auto create_contexts_for_effective_config = [&]() -> int {
        mca::llama::ExpertMappingScope mapping(mapping_limit, effective.moe_cache_mib);
        if (effective.moe_cache_mib > 0) {
            result.error_message = mca::llama::incompatible_expert_layout(result.model, cache_layout);
            if (!result.error_message.empty()) return 19;
        }
        result.n_ctx = effective.n_ctx;
        n_threads = effective.n_threads;
        ctx_params = llama_context_default_params();
        ctx_params.n_ctx = result.n_ctx;
        ctx_params.n_batch = effective.n_batch;
        ctx_params.n_ubatch = effective.n_ubatch;
        ctx_params.n_seq_max = 1;
        speculative_rollback_window = result.spec_requested
                                      ? (uint32_t) effective.spec_draft_n_max + 1U
                                      : 0U;
        ctx_params.n_rs_seq = speculative_rollback_window;
        ctx_params.n_threads = n_threads;
        ctx_params.n_threads_batch = effective.n_threads_batch;
        ctx_params.type_k = cache_type_from_name(effective.cache_type_k);
        ctx_params.type_v = cache_type_from_name(effective.cache_type_v);
        ctx_params.flash_attn_type = flash_attn_from_name(effective.flash_attn);
        ctx_params.no_perf = !effective.perf;
        ctx_params.abort_callback = request.abort_callback;
        result.n_threads = n_threads;
        result.n_threads_batch = effective.n_threads_batch;
        result.n_batch = effective.n_batch;
        result.n_ubatch = effective.n_ubatch;
        std::shared_ptr<mca::llama::ExpertPrefetchState> pending_prefetch;
        const bool mapped_fallback = requested.moe_cache_mib > 0 && effective.n_gpu_layers == 0;
        if (effective.moe_cache_mib == 0 && (mapped_fallback || expert_prefetch_requested(effective, request.model_path))) {
            pending_prefetch = mca::llama::create_expert_prefetch_state(result.model, mapped_fallback);
            if (pending_prefetch != nullptr) {
                ctx_params.cb_eval = &mca::llama::expert_prefetch_eval_callback;
                ctx_params.cb_eval_user_data = pending_prefetch.get();
#ifdef __ANDROID__
            } else {
                __android_log_print(ANDROID_LOG_WARN, "mca_expert_prefetch",
                                    "requested but no complete expert layer was found");
#endif
            }
        }
        const bool elastic = effective.moe_cache_elastic && effective.moe_cache_mib > 0;
        const auto cache_plan = mca::llama::plan_expert_budget(effective.moe_cache_mib, elastic,
                page_backend && result.model_architecture == "qwen4exp",
                elastic ? mca::llama::available_memory_mib() : 0, mapping_window_mib, result.n_ctx,
                effective.spec_type == "draft-dflash2" || effective.spec_type == "draft-dspark");
        int budget = cache_plan.base_mib;
#ifdef MCA_HTP_SLIDE_LAB
        bool resident = false;
        bool slide_requested = placement() == mca::llama::LcoPlacement::resident;
#ifdef MCA_LCO_DIAGNOSTICS
        char slide[PROP_VALUE_MAX]{};
        slide_requested |= __system_property_get("debug.mca.htp_slide", slide) == 1 && slide[0] == '1';
#endif
        if (elastic && result.model_architecture == "minicpm5_moe" &&
                effective.n_ubatch > 0 && effective.n_ubatch <= 32 &&
                model_meta_string(result.model, "les.moe.version") == "1" &&
                slide_requested) {
            const auto limit = mca::llama::lco_window::budget(effective.moe_cache_mib,
                    mca::llama::available_memory_mib(), result.n_ctx, result.spec_requested);
            if (limit > 0) {
                resident = true;
                budget = limit;
            }
            __android_log_print(ANDROID_LOG_INFO, "MCA-llama", "MCA LES: limit=%d base=%d", limit, cache_plan.base_mib);
        }
#endif
        for (;;) {
            ctx_params.moe_cache_size = static_cast<size_t>(budget) << 20;
#ifdef MCA_HTP_SLIDE_LAB
            const auto init = resident ? llama_init_lco_window : llama_init_from_model;
#else
            const auto init = llama_init_from_model;
#endif
            result.context = init(result.model, ctx_params);
            if (result.context || !elastic) break;
#ifdef MCA_HTP_SLIDE_LAB
            if (resident) {
                resident = false;
                if (request.abort_callback && request.abort_callback(ctx_params.abort_callback_data)) {
                    result.error_message = "MiniCPM5 resident expert loading cancelled.";
                    return 2;
                }
                result.warning_message += "Resident expert allocation failed. Retrying the normal cache. ";
                budget = cache_plan.base_mib;
                continue;
            }
#endif
            const int smaller = mca::llama::smaller_expert_budget(budget);
            if (!smaller) break;
            budget = smaller;
        }
        if (elastic && budget != effective.moe_cache_mib) {
            result.warning_message += "Elastic expert base: " + std::to_string(budget) +
                    " MiB, ceiling: " + std::to_string(std::max(budget, cache_plan.ceiling_mib)) + " MiB.\n";
        }
        if (result.context != nullptr && pending_prefetch != nullptr) {
            mca::llama::install_expert_prefetch(result.context, std::move(pending_prefetch));
        }
        if (result.context == nullptr) {
            result.error_message += "\nllama_init_from_model returned null for the requested context/KV/flash configuration.";
            return 2;
        }
        if (effective.moe_cache_mib > 0 && llama_get_moe_cache_stats(result.context).layers == 0) {
            result.error_message = "The selected HTP graph has no compatible mapped expert layers.";
            return 2;
        }
        if (effective.moe_cache_mib > 0) {
            // Only the unused part of an explicitly elastic ceiling can go
            // into reclaimable host chunks. The graph retains its own banks.
            const auto spare = elastic ? std::max(0, cache_plan.ceiling_mib - budget) : 0;
            llama_configure_moe_staging(result.context, request.model_path, size_t(spare) << 20, cache_plan.paging);
        }
        mca::llama::pin_dense_weights(result.model, request.model_path);

        result.n_ctx = (int) llama_n_ctx(result.context);
        result.n_batch = (int) llama_n_batch(result.context);
        result.n_ubatch = (int) llama_n_ubatch(result.context);
        result.effective_config.n_ctx = result.n_ctx;
        result.effective_config.n_batch = result.n_batch;
        result.effective_config.n_ubatch = result.n_ubatch;

        if (!result.spec_requested) return 0;
        const auto seq_rm_type = common_context_can_seq_rm(result.context);
        if (seq_rm_type == COMMON_CONTEXT_SEQ_RM_TYPE_NO || seq_rm_type == COMMON_CONTEXT_SEQ_RM_TYPE_FULL ||
            (seq_rm_type == COMMON_CONTEXT_SEQ_RM_TYPE_RS &&
             llama_n_rs_seq(result.context) < speculative_rollback_window)) {
            result.error_message = effective.spec_type + " requires bounded partial target-context rollback.";
            return 15;
        }
        if (effective.spec_type == "draft-code" || effective.spec_type == "draft-dflash2" ||
            effective.spec_type == "draft-dspark" || effective.spec_type == "draft-mca-v3") {
            if (result.n_ubatch <= effective.spec_draft_n_max) {
                result.error_message = "Speculative verification does not fit the effective microbatch.";
                return 15;
            }
            if ((effective.spec_type == "draft-dflash2" || effective.spec_type == "draft-dspark") &&
                !load_dflash2(request.model_path, ctx_params, cache_devices, result)) {
                // A legacy profile or a file removed after preflight must not
                // invalidate an already loaded, healthy Nanbeige target.
                if (effective.spec_type != "draft-dflash2" || result.model_architecture != "nanbeige" ||
                    result.mtp_context || result.draft_model) return 20;
                result.warning_message += "南北阁草稿不可用，本次使用主模型。 " + result.error_message;
                result.error_message.clear();
                effective.spec_type = "none";
                effective.spec_draft_n_max = 0;
                result.effective_config.spec_type = "none";
                result.effective_config.spec_draft_n_max = 0;
                result.spec_requested = false;
                result.spec_context_ready = false;
                return 0;
            }
            if (effective.spec_type == "draft-mca-v3" &&
                !load_v3_draft(request.model_path, result)) return 20;
            result.spec_context_ready = true;
            return 0;
        }

        llama_context_params mtp_params = ctx_params;
        mtp_params.ctx_type = LLAMA_CONTEXT_TYPE_MTP;
        mtp_params.moe_cache_size = 0;
        mtp_params.n_rs_seq = 0;
        mtp_params.ctx_other = result.context;
        // The draft context runs its own layer order; keep the target context's
        // prefetch cursor untouched.
        mtp_params.cb_eval = nullptr;
        mtp_params.cb_eval_user_data = nullptr;
        result.mtp_context = llama_init_from_model(result.model, mtp_params);
        if (result.mtp_context == nullptr) {
            result.error_message = "draft-mtp was requested, but the model has no usable MTP head/context.";
            return 16;
        }
        result.spec_context_ready = true;
        return 0;
    };

    auto fallback_to_cpu = [&](const char *stage) {
        const std::string gpu_error = result.error_message;
        free_llama_resources(result.model, result.context, result.mtp_context,
                             result.batch, result.batch_ready, result.chat_templates,
                             result.sampler, result.mtmd_context);
        result.draft_model.reset();
        result.v3_draft.reset();
        effective.n_gpu_layers = 0;
        effective.main_gpu = 0;
        effective.split_mode = "none";
        effective.n_cpu_moe = 0;
        effective.moe_cache_mib = 0;
        if (effective.spec_type != "none") effective.cache_reuse = 0;
        result.effective_config = effective;
        result.gpu_auto_fallback_applied = true;
        result.gpu_auto_fallback_reason = stage;
        result.warning_message += std::string("GPU auto initialization failed at ") + stage +
                                  ". Retrying with the CPU backend.";
        if (!gpu_error.empty()) {
            result.warning_message += "\nGPU attempt: " + gpu_error;
        }
        result.error_message.clear();
        restore_load_state_for_attempt();
    };

    bool retried_auto_gpu_on_cpu = false;
    if (effective.moe_cache_mib > 0 && !cache_devices[0]) {
        fallback_to_cpu("htp_unavailable");
        retried_auto_gpu_on_cpu = true;
    }
    while (true) {
        if (!load_model_for_effective_config()) {
            if (auto_gpu_cpu_fallback_allowed && !retried_auto_gpu_on_cpu) {
                fallback_to_cpu("model_load");
                retried_auto_gpu_on_cpu = true;
                continue;
            }
            if (result.error_message.empty()) {
                result.error_message = "llama_model_load_from_file returned null. The file may be incomplete, unsupported, or not a chat model GGUF.";
            }
            result.failure_code = mca::llama::loadFailureCodeFromLlamaError(
                    result.error_message + result.warning_message);
            return 1;
        }

        const int model_validation_rc = validate_loaded_model_for_effective_config();
        if (model_validation_rc != 0) return model_validation_rc;

        const int context_rc = create_contexts_for_effective_config();
        if (context_rc == 0) break;
        if ((context_rc == 2 || context_rc == 16 || context_rc == 19) &&
            auto_gpu_cpu_fallback_allowed && !retried_auto_gpu_on_cpu) {
            fallback_to_cpu(context_rc == 19 ? "htp_expert_layout" :
                            context_rc == 2 ? "context_create" : "mtp_context_create");
            retried_auto_gpu_on_cpu = true;
            continue;
        }
        const std::string failure_code = mca::llama::loadFailureCodeFromLlamaError(
                result.error_message + result.warning_message);
        result.failure_code = failure_code == "MCA_LOAD_OUT_OF_MEMORY"
                ? "MCA_LOAD_OUT_OF_MEMORY"
                : (context_rc == 15 || context_rc == 19
                   ? "MCA_LOAD_BUILD_UNSUPPORTED_QUANTIZATION_OR_OPERATION"
                   : "MCA_LOAD_CONTEXT_CREATION_FAILED");
        free_llama_resources(result.model, result.context, result.mtp_context,
                             result.batch, result.batch_ready, result.chat_templates,
                             result.sampler, result.mtmd_context);
        return context_rc;
    }

    result.batch = llama_batch_init(result.n_batch, 0, 1);
    result.batch_ready = true;
    try {
        result.chat_templates = common_chat_templates_init(result.model, "");
    } catch (const std::bad_alloc &) {
        result.failure_code = "MCA_LOAD_OUT_OF_MEMORY";
        result.error_message = "common_chat_templates_init failed: native out of memory.";
        free_llama_resources(result.model, result.context, result.mtp_context,
                             result.batch, result.batch_ready, result.chat_templates,
                             result.sampler, result.mtmd_context);
        return 4;
    } catch (const std::exception &e) {
        result.error_message = std::string("common_chat_templates_init exception: ") + e.what();
        result.failure_code = "MCA_LOAD_GGUF_METADATA_OR_ARCHITECTURE_INVALID";
        free_llama_resources(result.model, result.context, result.mtp_context,
                             result.batch, result.batch_ready, result.chat_templates,
                             result.sampler, result.mtmd_context);
        return 4;
    } catch (...) {
        result.error_message = "common_chat_templates_init exception: unknown native error";
        result.failure_code = "MCA_LOAD_GGUF_METADATA_OR_ARCHITECTURE_INVALID";
        free_llama_resources(result.model, result.context, result.mtp_context,
                             result.batch, result.batch_ready, result.chat_templates,
                             result.sampler, result.mtmd_context);
        return 4;
    }

    if (!configure_sampler(
            result.model,
            request.params_json,
            result.effective_config,
            result.sampler,
            result.sampling_temp,
            result.sampling_top_k,
            result.sampling_top_p,
            result.sampling_min_p,
            result.sampling_repeat_penalty,
            result.sampling_presence_penalty,
            result.sampling_frequency_penalty,
            result.sampling_repeat_last_n,
            result.error_message)) {
        result.failure_code = "MCA_LOAD_BUILD_UNSUPPORTED_QUANTIZATION_OR_OPERATION";
        free_llama_resources(result.model, result.context, result.mtp_context,
                             result.batch, result.batch_ready, result.chat_templates,
                             result.sampler, result.mtmd_context);
        return 3;
    }

    const std::string mmproj_path = mca::request::parse_string(request.params_json, "mmproj_path", "");
    if (!mmproj_path.empty()) {
        std::ifstream projector_input(mmproj_path, std::ios::binary);
        if (!projector_input.good()) {
            result.error_message = "Vision projector file is not readable: " + mmproj_path;
            result.failure_code = "MCA_LOAD_FILE_UNREADABLE";
            free_llama_resources(result.model, result.context, result.mtp_context,
                                 result.batch, result.batch_ready, result.chat_templates,
                                 result.sampler, result.mtmd_context);
            return 5;
        }
        mtmd_context_params vision_params = mtmd_context_params_default();
        vision_params.use_gpu = false;
        vision_params.print_timings = false;
        const long online_cpus = sysconf(_SC_NPROCESSORS_ONLN);
        const int available_threads = online_cpus > 0 ? static_cast<int>(online_cpus) : 1;
        const int vision_threads = std::min(4, std::max(1, available_threads));
        vision_params.n_threads = vision_threads;
        vision_params.flash_attn_type = ctx_params.flash_attn_type;
        vision_params.warmup = false;
        result.mtmd_context = mtmd_init_from_file(mmproj_path.c_str(), result.model, vision_params);
        if (result.mtmd_context == nullptr) {
            if (result.error_message.empty()) {
                result.error_message = "mtmd_init_from_file returned null. The mmproj may not match this main model.";
            }
            result.failure_code = "MCA_LOAD_BUILD_UNSUPPORTED_QUANTIZATION_OR_OPERATION";
            free_llama_resources(result.model, result.context, result.mtp_context,
                                 result.batch, result.batch_ready, result.chat_templates,
                                 result.sampler, result.mtmd_context);
            return 6;
        }
        if (!mtmd_support_vision(result.mtmd_context)) {
            result.error_message = "The attached mtmd projector does not report vision support.";
            result.failure_code = "MCA_LOAD_BUILD_UNSUPPORTED_QUANTIZATION_OR_OPERATION";
            free_llama_resources(result.model, result.context, result.mtp_context,
                                 result.batch, result.batch_ready, result.chat_templates,
                                 result.sampler, result.mtmd_context);
            return 7;
        }
        result.vision_ready = true;
        result.mmproj_path = mmproj_path;
    }

    result.rc = 0;
    return 0;
#else
    (void) request;
    result.rc = 0;
    return 0;
#endif
}

} // namespace llm
} // namespace mca
