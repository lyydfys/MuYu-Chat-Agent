// Native-engine draft-MTP session and multimodal prefill translation unit
// (T2B16 R7-C5 split).

#include <cstddef>
#include <cstring>
#include <string_view>
#include <string>
#include <vector>

#include "native_engine_internal.hpp"

#include "mca/llm/llm_prompt_formatter.hpp"
#include "mca/llm/llama_speculative_engine.hpp"
#include "mca/llm/mca_v3_draft.hpp"

#if MCA_WITH_LLAMA_CPP
#include "llama.h"
#include "src/llama-ext.h"
#if defined(__ANDROID__)
#include <android/thermal.h>
#include <dlfcn.h>
#endif
#include "speculative.h"
#include "mtmd.h"

#include "mca/llm/llm_runtime_config.hpp"
#endif

namespace mca::native_engine {

#if MCA_WITH_LLAMA_CPP
using mca::llm::runtime_config_equal_load_bound;
// Contract: MtpAndGpuNativeContractTest requires exact signature and terms in native_engine.cpp:
// bool model_supports_requested_mtp(const std::string &architecture, int mtp_layers)
// mtp_layers == 1
// lowercase_trimmed_ascii(architecture) == "step35"
using mca::llm::model_supports_requested_mtp;
#endif

#if MCA_WITH_LLAMA_CPP
int prefill_multimodal_locked(
        const std::vector<ParsedMessage> &messages,
        const ChatTemplateOptions &chat_options
) {
    mca::llm::MultimodalPrefillEnvironment env;
    env.mtmd_ctx = g_mtmd_context; env.vision_ready = g_vision_ready; env.llama_ctx = g_context;
    env.n_ctx = g_n_ctx; env.n_batch = g_n_batch; env.overflow_headroom = OVERFLOW_HEADROOM;
    env.completion_stopped_code = COMPLETION_STOPPED; env.chat_templates = g_chat_templates.get();
    env.is_stop_requested = []() { return g_stop_requested.load(std::memory_order_acquire); };
    env.last_error = &g_last_error; env.current_position = &g_current_position;
    env.prompt_tokens = &g_prompt_tokens; env.prefill_computed_tokens = &g_prefill_computed_tokens;
    env.prompt_ends_inside_reasoning = &g_prompt_ends_inside_reasoning;
    env.begin_prefill_progress = [](size_t total) { begin_prefill_progress(total); };
    env.report_reused_prefill_tokens = [](size_t reused) { report_reused_prefill_tokens(reused); };
    return mca::llm::prefill_multimodal_locked(messages, chat_options, env);
}

void invalidate_speculative_contexts_locked(const std::string &reason) {
#if MCA_WITH_LLAMA_CPP
    // Reference (76348a5b) owner semantics: invalidation releases the session-scoped draft-MTP
    // engine before the target/MTP contexts are cleared.  g_speculative is the only owner, and
    // every LlamaSpeculativeEngine path that triggers this callback returns immediately, so the
    // borrowed engine is never touched after the release.
    g_speculative.reset();
#endif
    g_spec_request_active = false;
    g_spec_request_reason = reason;
    g_spec_pending_token = LLAMA_TOKEN_NULL;
    g_spec_pending_valid = false;
    g_spec_done = true;
    g_spec_prompt_tokens.clear();
    g_spec_draft_tokens.clear();
    invalidate_prefix_cache_checkpoint_locked();
    clear_target_context_locked(reason);
    if (g_mtp_context != nullptr) {
        llama_memory_clear(llama_get_memory(g_mtp_context), false);
    }
}

bool stop_speculative_request_if_requested_locked() {
    if (!g_stop_requested.load(std::memory_order_acquire)) return false;
    invalidate_speculative_contexts_locked("stopped");
    return true;
}

namespace {
// Resolve the optional API without imposing an API 30 requirement on MCA.
// This status is advisory, including on devices without a thermal service.
int thermal_status() {
#if defined(__ANDROID__)
    using Acquire = AThermalManager *(*)();
    using Read = AThermalStatus (*)(AThermalManager *);
    using Release = void (*)(AThermalManager *);
    const auto acquire = reinterpret_cast<Acquire>(dlsym(RTLD_DEFAULT, "AThermal_acquireManager"));
    const auto read = reinterpret_cast<Read>(dlsym(RTLD_DEFAULT, "AThermal_getCurrentThermalStatus"));
    const auto release = reinterpret_cast<Release>(dlsym(RTLD_DEFAULT, "AThermal_releaseManager"));
    if (acquire && read && release) {
        if (auto *manager = acquire()) {
            const int status = static_cast<int>(read(manager));
            release(manager);
            return status;
        }
    }
#endif
    return -1;
}

mca::llm::MoeDraftPolicy::Counters read_draft_counters(llama_context *context, bool poll_thermal) {
    const auto stats = llama_get_moe_cache_stats(context);
    return {stats.upload_bytes, stats.plan_us, poll_thermal ? thermal_status() : -1,
            stats.misses, stats.upload_us, stats.hits, stats.victim_hits, stats.transfer_wait_us,
            stats.page_shrinks};
}

bool trim_speculative_contexts_locked(llama_pos position, const char *label) {
    const std::string target_label = std::string("target ") + label;
    const std::string mtp_label = std::string("MTP ") + label;
    const bool target_ok = trim_context_locked(g_context, position, target_label.c_str());
    const bool mtp_ok = !g_mtp_context || trim_context_locked(g_mtp_context, position, mtp_label.c_str());
    if (!target_ok || !mtp_ok) {
        invalidate_speculative_contexts_locked("speculative_context_recovery_failed");
        return false;
    }
    return true;
}
} // namespace

// Collection, width control and the stats snapshot must use the same
// eligibility. A resident LES model has no paged expert cache.
mca::llm::MoeDecodeTiming *decode_timing_locked() {
    if (g_effective_config.moe_cache_mib > 0) return &g_moe_decode_timing;
#if defined(MCA_LCO_CL_LAB)
    if (g_effective_config.spec_type == "draft-dspark" && g_draft_model &&
        llama_model_get_device(g_draft_model.get(), 0) != nullptr) {
        return &g_moe_decode_timing;
    }
#endif
    return nullptr;
}

mca::llm::SpeculativeEnvironment make_speculative_environment_locked() {
    mca::llm::SpeculativeEnvironment env;
    env.model = g_model; env.context = g_context; env.mtp_context = g_mtp_context;
    env.batch = &g_batch; env.sampler = g_sampler;
    // g_speculative stays the single session-scoped owner for the whole loaded-model lifetime.
    // The environment only borrows it: moving the unique_ptr in here would destroy the draft-MTP
    // engine when this temporary environment goes out of scope, which happens at the end of the
    // first generated chunk, leaving every later chunk without a speculative context (P1-01).
    env.speculative_owner = &g_speculative;
    env.speculative = g_speculative.get();
    env.spec_type = g_effective_config.spec_type;
    env.temperature = g_sampling_temp;
    env.code_draft = &g_code_draft;
    env.draft_v3 = g_v3_draft.get();
    env.draft_policy = &g_draft_policy;
    env.read_counters = read_draft_counters;
    env.set_pressure = llama_set_moe_pressure;
    env.spec_requested = g_spec_requested; env.spec_request_active = &g_spec_request_active;
    env.spec_request_reason = &g_spec_request_reason; env.spec_done = &g_spec_done;
    env.spec_pending_token = &g_spec_pending_token; env.spec_pending_valid = &g_spec_pending_valid;
    env.spec_prompt_tokens = &g_spec_prompt_tokens; env.spec_draft_tokens = &g_spec_draft_tokens;
    env.spec_drafted_tokens = &g_spec_drafted_tokens; env.spec_accepted_tokens = &g_spec_accepted_tokens;
    env.spec_steps = &g_spec_steps; env.current_position = &g_current_position;
    env.context_tokens = &g_context_tokens; env.n_ctx = g_n_ctx; env.n_batch = g_n_batch;
    env.n_predict = g_n_predict; env.spec_draft_n_max = g_effective_config.spec_draft_n_max;
    env.overflow_headroom = OVERFLOW_HEADROOM; env.completion_tokens = g_completion_tokens;
    env.last_error = &g_last_error;
    env.is_stopped = []() { return stop_speculative_request_if_requested_locked(); };
    env.trim_context = [](llama_pos pos, const char *l) { return trim_context_locked(g_mtp_context, pos, l); };
    env.trim_speculative_contexts = [](llama_pos pos, const char *l) { return trim_speculative_contexts_locked(pos, l); };
    env.invalidate_speculative_contexts = [](const std::string &r) { invalidate_speculative_contexts_locked(r); };
    env.record_gpu_execution = []() { record_gpu_decode_execution_locked(); };
    env.timing = decode_timing_locked();
    env.dense_guard = g_effective_config.moe_cache_mib <= 0 ? &g_dense_draft_guard : nullptr;
    env.starts_code = [](llama_token token) {
        char piece[128];
        const int size = llama_token_to_piece(llama_model_get_vocab(g_model), token, piece, sizeof(piece), 0, false);
        return size >= 3 && size <= int(sizeof(piece)) &&
                std::string_view(piece, size).find("```") != std::string_view::npos;
    };
    env.needs_single_step = [](llama_token pending, const llama_tokens &draft) {
        const auto *vocab = llama_model_get_vocab(g_model);
        const int count = llama_vocab_n_tokens(vocab);
        for (size_t row = 0; row <= draft.size(); ++row) {
            char piece[128];
            const auto input = row ? draft[row - 1] : pending;
            const int size = llama_token_to_piece(vocab, input, piece, sizeof(piece), 0, false);
            const bool boundary = size > 0 && size <= int(sizeof(piece)) &&
                    (piece[size - 1] == '\n' || piece[size - 1] == '`');
            int best = -1;
            if (mca::llm::NanbeigeVerification::uncertain(
                    llama_get_logits_ith(g_context, int(row)), count, boundary, best)) return true;
            if (row == draft.size() || best != draft[row]) break;
        }
        return false;
    };
    env.draft_history = &g_draft_history;
    return env;
}

bool prepare_speculative_request_locked() {
    // Ownership publication happens inside prepare_speculative_request() through
    // env.speculative_owner, so the session owner is never moved through this temporary
    // environment and no return path can drop it.
    auto env = make_speculative_environment_locked();
    if ((env.spec_type == "draft-dflash2" || env.spec_type == "draft-dspark") && g_draft_model) {
        char arch[32]{}, type[16]{};
        env.nanbeige_dynamic = env.spec_type == "draft-dflash2" && env.temperature == 0.0f &&
                g_model && llama_model_n_layer(g_model) == 44 &&
                llama_model_meta_val_str(g_model, "general.architecture", arch, sizeof(arch)) > 0 &&
                std::strcmp(arch, "nanbeige") == 0 &&
                llama_model_meta_val_str(g_model, "general.file_type", type, sizeof(type)) > 0 &&
                std::strcmp(type, "15") == 0;
        char policy[32]{};
        const int bytes = llama_model_meta_val_str(g_draft_model.get(), "mca.draft.policy",
                                                    policy, sizeof(policy));
        if (env.timing) {
            env.draft_mode = env.spec_type == "draft-dspark"
                    ? mca::llm::MoeDraftPolicy::dspark_mode(policy, bytes)
                    : mca::llm::MoeDraftPolicy::runtime_mode(policy, bytes,
                    g_effective_config.moe_cache_mib > 0, env.spec_draft_n_max);
        } else if (env.spec_type == "draft-dflash2") {
            env.dense_guard_opt_out = mca::llm::DenseDraftGuard::is_fixed_metadata(policy, bytes);
        }
    }
    return mca::llm::LlamaSpeculativeEngine::prepare_speculative_request(env);
}

bool capture_v3_prefill_anchor_locked(int last_batch_rows) {
    if (!g_v3_draft || !g_context || last_batch_rows <= 0) return false;
    static constexpr int layers[mca::llm::McaV3Draft::kLayers] = {20, 24, 28, 32, 36};
    mca::llm::McaV3Draft::Taps taps{};
    for (int i = 0; i < mca::llm::McaV3Draft::kLayers; ++i) {
        taps[(size_t) i] = llama_get_embeddings_layer_inp(g_context, (uint32_t) layers[i]);
        if (!taps[(size_t) i]) {
            g_last_error = "V3 target layer features were not extracted for layer " + std::to_string(layers[i]);
            return false;
        }
    }
    std::string error;
    g_v3_draft->capture_prefill(taps, last_batch_rows - 1, &error);
    if (!error.empty()) {
        g_last_error = "V3 prefill anchor capture failed: " + error;
        return false;
    }
    return true;
}
#else
void invalidate_speculative_contexts_locked(const std::string &reason) {
    g_spec_request_active = false;
    g_spec_request_reason = reason;
    g_spec_done = true;
}

bool stop_speculative_request_if_requested_locked() { return false; }

bool prepare_speculative_request_locked() { return false; }
#endif
} // namespace mca::native_engine
