#include "mca/llm/llama_speculative_engine.hpp"
#include "mca/llm/mca_v3_draft.hpp"

#include <algorithm>
#include <cmath>
#include <numeric>
#if defined(MCA_LCO_CL_LAB)
#include <android/log.h>
#endif

#include "mca/request/llama_request_parser.hpp"
#include <exception>
#include <string>
#include "sampling.h"
#include "llama_batch_compat.hpp"
#ifdef MCA_Q4_LAB
#include "src/llama-ext.h"
#endif
#include "mca/llm/llama_expert_prefetch.hpp"

namespace {

#if MCA_WITH_LLAMA_CPP
bool load_v3_taps(llama_context *context, mca::llm::McaV3Draft::Taps &taps) {
    static constexpr int layers[mca::llm::McaV3Draft::kLayers] = {20, 24, 28, 32, 36};
    for (int i = 0; i < mca::llm::McaV3Draft::kLayers; ++i) {
        taps[(size_t) i] = context
                ? llama_get_embeddings_layer_inp(context, (uint32_t) layers[i])
                : nullptr;
        if (!taps[(size_t) i]) return false;
    }
    return true;
}

// The driver stores per-sequence parameters across calls, but q lives only
// until this verification completes. Never leave a borrow past draft().
void run_draft(common_speculative *engine, common_speculative_draft_params &params) {
    struct Reset {
        common_speculative_draft_params &params;
        ~Reset() { params.result_q = nullptr; }
    } reset{params};
    common_speculative_draft(engine);
}

const char *draft_probability_error(const llama_tokens &tokens,
                                    const std::vector<std::vector<llama_token_data>> &rows,
                                    int32_t vocabulary_size) {
    if (rows.size() != tokens.size()) return "row count";
    for (size_t i = 0; i < rows.size(); ++i) {
        const auto &row = rows[i];
        bool found = false;
        double mass = 0.0;
        for (size_t j = 0; j < row.size(); ++j) {
            const auto &entry = row[j];
            if (entry.id < 0 || entry.id >= vocabulary_size) return "token outside vocabulary";
            if (!std::isfinite(entry.p)) return "nonfinite probability";
            if (entry.p < 0.0f || entry.p > 1.0f) return "probability range";
            for (size_t k = 0; k < j; ++k) {
                if (row[k].id == entry.id) return "duplicate candidate";
            }
            mass += entry.p;
            found |= entry.id == tokens[i] && entry.p > 0.0f;
        }
        if (!found) return "missing proposed token";
        if (std::abs(mass - 1.0) > 1e-5) return "probability mass";
    }
    return nullptr;
}
#endif

// llama.cpp v0.9.0 changed common_speculative_process() to take a common_batch instead of the raw
// llama_batch that MCA fills for llama_decode().  The speculative implementation only reads the
// token entries of that batch, so mirror them and leave the embedding view empty: the draft-mtp
// verification batches built here are token-only.
common_batch to_common_batch(const llama_batch & batch) {
    common_batch mirrored;
    mirrored.tokens.reserve((size_t) batch.n_tokens);
    for (int32_t i = 0; i < batch.n_tokens; ++i) {
        common_batch::token token{};
        token.id = batch.token != nullptr ? batch.token[i] : LLAMA_TOKEN_NULL;
        token.pos[0] = batch.pos != nullptr ? batch.pos[i] : 0;
        token.seq_id = (batch.n_seq_id != nullptr && batch.seq_id != nullptr && batch.n_seq_id[i] > 0)
                ? batch.seq_id[i][0]
                : 0;
        token.output = batch.logits != nullptr && batch.logits[i] != 0;
        mirrored.tokens.push_back(token);
    }
    return mirrored;
}

} // namespace

namespace mca {
namespace llm {

#if MCA_WITH_LLAMA_CPP
bool LlamaSpeculativeEngine::process_prompt_batch(common_speculative *engine, const llama_batch &batch) {
    // The next decode overwrites the target's nextn rows. Catch the drafter
    // up immediately while those rows still correspond to this prompt slice.
    return engine && batch.n_tokens > 0 && batch.token &&
           common_speculative_process(engine, to_common_batch(batch));
}
#endif

bool LlamaSpeculativeEngine::prepare_speculative_request(SpeculativeEnvironment &env) {
    if (env.spec_pending_token) *env.spec_pending_token = LLAMA_TOKEN_NULL;
    if (env.spec_pending_valid) *env.spec_pending_valid = false;
    if (env.spec_done) *env.spec_done = false;
    if (env.spec_steps) *env.spec_steps = 0;
    if (env.spec_drafted_tokens) *env.spec_drafted_tokens = 0;
    if (env.spec_accepted_tokens) *env.spec_accepted_tokens = 0;
    if (env.draft_policy) {
        using Mode = MoeDraftPolicy::MetadataMode;
        auto mode = env.draft_mode;
#ifdef MCA_Q4_LAB
        if (mode != Mode::joint_v2 && mode != Mode::sustain_v1 && env.spec_type == "draft-dflash2" &&
                (llama_q4_lab_features(env.context) & 1u)) mode = Mode::joint_v1;
#endif
        const bool compatible = env.spec_type == "draft-dflash2" ||
                (env.spec_type == "draft-dspark" && mode != Mode::joint_v2 && mode != Mode::sustain_v1);
        env.draft_policy->reset(env.spec_draft_n_max,
                compatible && env.timing && env.read_counters ? mode : Mode::disabled);
        if (env.timing) env.timing->io_adaptive = env.draft_policy->io() != nullptr;
        const auto *io = env.draft_policy->io();
        if (env.timing) env.timing->sustain = io && io->sustain();
        // Do not inherit a previous request's throttle or speculative hints.
        if (env.set_pressure && env.context) env.set_pressure(env.context, -1, 5, false);
    }
    if (env.dense_guard) {
        const bool enable_guard = env.spec_requested && env.mtp_context != nullptr &&
                env.spec_type == "draft-dflash2" &&
                !(env.draft_policy && env.draft_policy->enabled()) &&
                !env.dense_guard_opt_out &&
                env.spec_draft_n_max >= 2;
        env.dense_guard->reset(env.spec_draft_n_max, enable_guard);
        env.dense_guard->verification.enabled = enable_guard && env.nanbeige_dynamic &&
                env.starts_code && env.needs_single_step;
    }
    if (env.draft_history) env.draft_history->begin(size_t(-1));
    if (env.spec_prompt_tokens) env.spec_prompt_tokens->clear();
    if (env.spec_draft_tokens) env.spec_draft_tokens->clear();

    // A new request starts from a fresh engine: release the previous session engine before its
    // replacement is created, and only ever borrow from here on.  Ownership is never moved through
    // this environment, so no return/throw path below can leave the session without its owner.
    if (env.speculative_owner != nullptr) env.speculative_owner->reset();
    env.speculative = nullptr;

    const bool code = env.spec_type == "draft-code";
    const bool v3 = env.spec_type == "draft-mca-v3";
    if (v3) {
        if (!env.spec_requested) {
            if (env.spec_request_active) *env.spec_request_active = false;
            if (env.spec_request_reason) *env.spec_request_reason = "disabled";
            return true;
        }
        if (env.draft_v3 == nullptr) {
            if (env.last_error) *env.last_error = "Missing draft-mca-v3 weights/context.";
            if (env.spec_request_active) *env.spec_request_active = false;
            if (env.spec_request_reason) *env.spec_request_reason = "v3_draft_missing";
            return false;
        }
        static constexpr int layers[McaV3Draft::kLayers] = {20, 24, 28, 32, 36};
        for (int layer : layers) {
            llama_set_embeddings_layer_inp(env.context, (uint32_t) layer, true);
        }
        llama_set_embeddings_layer_inp_dev(env.context, false);
        env.draft_v3->begin_request();
        if (env.spec_request_active) *env.spec_request_active = true;
        if (env.spec_request_reason) *env.spec_request_reason = "active";
        return true;
    }
    if (!env.spec_requested || (!code && env.mtp_context == nullptr)) {
        if (env.spec_request_active) *env.spec_request_active = false;
        if (env.spec_request_reason) {
            *env.spec_request_reason = !env.spec_requested ? "disabled"
                    : (env.spec_type == "draft-mtp" ? "mtp_context_missing" : "draft_context_missing");
        }
        if (env.spec_requested &&
            (env.spec_type == "draft-dflash2" || env.spec_type == "draft-dspark")) {
            if (env.last_error) {
                *env.last_error = env.spec_type == "draft-dspark"
                        ? "Missing DSpark context." : "Missing DFlash2 context.";
            }
            return false;
        }
        return true;
    }

#if MCA_WITH_LLAMA_CPP
    const auto seq_rm_type = common_context_can_seq_rm(env.context);
    const uint32_t rollback_window = (uint32_t) env.spec_draft_n_max + 1U;
    if (seq_rm_type == COMMON_CONTEXT_SEQ_RM_TYPE_NO ||
        seq_rm_type == COMMON_CONTEXT_SEQ_RM_TYPE_FULL ||
        (seq_rm_type == COMMON_CONTEXT_SEQ_RM_TYPE_RS &&
         llama_n_rs_seq(env.context) < rollback_window)) {
        if (env.last_error) {
            *env.last_error = env.spec_type + " requires bounded partial target-context rollback.";
        }
        if (env.spec_request_active) *env.spec_request_active = false;
        if (env.spec_request_reason) *env.spec_request_reason = "insufficient_target_context_rollback_window";
        return false;
    }

    if (code) {
        if (!env.code_draft || !env.spec_prompt_tokens || !env.spec_draft_tokens || !env.spec_pending_token) {
            if (env.last_error) *env.last_error = "Missing code prediction request state.";
            if (env.spec_request_active) *env.spec_request_active = false;
            return false;
        }
        *env.code_draft = {};
        if (env.spec_request_active) *env.spec_request_active = true;
        if (env.spec_request_reason) *env.spec_request_reason = "active";
        return true;
    }
    common_params_speculative spec_params{};
    spec_params.types = {env.spec_type == "draft-dflash2"
                         ? COMMON_SPECULATIVE_TYPE_DRAFT_DFLASH2
                         : env.spec_type == "draft-dspark"
                           ? COMMON_SPECULATIVE_TYPE_DRAFT_DSPARK
                           : COMMON_SPECULATIVE_TYPE_DRAFT_MTP};
    spec_params.draft.n_max = env.spec_draft_n_max;
    spec_params.draft.n_min = 0;
    spec_params.draft.p_min = 0.0f;
    spec_params.draft.backend_sampling = false;
    spec_params.draft.probabilistic = (env.spec_type == "draft-dflash2" ||
                                       env.spec_type == "draft-dspark") &&
                                      std::isfinite(env.temperature) && env.temperature > 0.0f;
    spec_params.draft.ctx_tgt = env.context;
    spec_params.draft.ctx_dft = env.mtp_context;
    common_speculative_ptr created;
    try {
        created.reset(common_speculative_init(spec_params, 1));
    } catch (const std::exception &e) {
        if (env.last_error) {
            *env.last_error = "common_speculative_init(" + env.spec_type + ") failed: " + e.what();
        }
        if (env.spec_request_active) *env.spec_request_active = false;
        if (env.spec_request_reason) *env.spec_request_reason = "specification_init_failed";
        return false;
    } catch (...) {
        if (env.last_error) {
            *env.last_error = "common_speculative_init(" + env.spec_type + ") failed with an unknown native error.";
        }
        if (env.spec_request_active) *env.spec_request_active = false;
        if (env.spec_request_reason) *env.spec_request_reason = "specification_init_failed";
        return false;
    }
    if (created == nullptr) {
        if (env.last_error) {
            *env.last_error = "common_speculative_init returned null for " + env.spec_type + ".";
        }
        if (env.spec_request_active) *env.spec_request_active = false;
        if (env.spec_request_reason) *env.spec_request_reason = "speculative_init_failed";
        return false;
    }
    if (env.speculative_owner == nullptr) {
        // Without a session slot the engine cannot outlive this call, so fail loudly instead of
        // handing out a borrow of an engine that is about to be destroyed.
        if (env.last_error) {
            *env.last_error = env.spec_type + " initialization requires a session owner slot for the speculative engine.";
        }
        if (env.spec_request_active) *env.spec_request_active = false;
        if (env.spec_request_reason) *env.spec_request_reason = "speculative_owner_missing";
        return false;
    }
    // Publish the engine to the session owner first, then borrow the live engine for this request.
    *env.speculative_owner = std::move(created);
    env.speculative = env.speculative_owner->get();
    if (env.timing && env.read_counters &&
            (env.spec_type == "draft-dflash2" || env.spec_type == "draft-dspark")) {
        env.timing->before_prefill = MoeTraffic::capture(env.read_counters(env.context, false));
        env.timing->before_decode = {};
        env.timing->after_decode = {};
        env.timing->sampler_seed = -1;
        env.timing->usage_prefill_start = MoeProcessUsage::capture();
        env.timing->usage_decode_start = {};
    }
    if (env.spec_request_active) *env.spec_request_active = true;
    if (env.spec_request_reason) *env.spec_request_reason = "active";
    return true;
#else
    return true;
#endif
}

SpecStepResult LlamaSpeculativeEngine::speculative_step(SpeculativeEnvironment &env) {
    SpecStepResult result;
    const bool code = env.spec_type == "draft-code";
    const bool v3 = env.spec_type == "draft-mca-v3";
    const bool dflash = env.spec_type == "draft-dflash2" || env.spec_type == "draft-dspark";
    if (!env.spec_request_active || !*env.spec_request_active ||
        (code ? env.code_draft == nullptr
              : v3 ? env.draft_v3 == nullptr
                   : (env.speculative == nullptr || env.mtp_context == nullptr))) {
        if (env.last_error) {
            *env.last_error = env.spec_type + " step requested without an active speculative context.";
        }
        result.ok = false;
        return result;
    }
    if (env.spec_done && *env.spec_done) {
        result.done = true;
        return result;
    }
    if (env.is_stopped && env.is_stopped()) {
        result.done = true;
        return result;
    }

#if MCA_WITH_LLAMA_CPP
    const auto *vocab = llama_model_get_vocab(env.model);

    // Anchor after prefill, including when the first target token ends the request.
    auto *policy = dflash && env.draft_policy && env.draft_policy->enabled() &&
                   env.timing && env.read_counters ? env.draft_policy : nullptr;
    auto *io = policy ? policy->io() : nullptr;
    auto update_policy = [&]() {
        const bool poll = !io || io->needs_thermal();
        auto counters = env.read_counters(env.context, poll);
        if (!poll) counters.thermal = env.timing->thermal;
        policy->update(counters);
        env.timing->thermal = counters.thermal;
        env.timing->switch_excess_us = policy->switch_us();
        if (io) {
            auto &timing = *env.timing;
            timing.io_observations = io->observations();
            timing.io_fallbacks = io->fallbacks();
            if (const auto *control = io->sustain()) {
                timing.thermal_guard = control->level();
                timing.thermal_rises = control->rises();
                timing.sustain_brakes = control->brakes();
                if (env.set_pressure) env.set_pressure(env.context, control->level(),
                                                       control->workers(), control->lookahead());
            }
            timing.after_decode = MoeTraffic::capture(counters);
            if (!timing.before_decode.valid) {
                timing.before_decode = timing.after_decode;
                timing.usage_decode_start = MoeProcessUsage::capture();
            }
        }
    };
    if (io && io->due()) update_policy();
    if (!io && dflash && env.timing && env.read_counters && !env.timing->before_decode.valid) {
        env.timing->before_decode = MoeTraffic::capture(env.read_counters(env.context, false));
        env.timing->usage_decode_start = MoeProcessUsage::capture();
    }

    if (env.spec_pending_valid && !*env.spec_pending_valid) {
        MoePhaseTiming first(env.timing);
        const llama_token token = common_sampler_sample(env.sampler, env.context, -1);
        first.finish(&MoeDecodeTiming::sample_us);
        if (env.is_stopped && env.is_stopped()) {
            result.done = true;
            return result;
        }
        common_sampler_accept(env.sampler, token, true);
        if (env.is_stopped && env.is_stopped()) {
            result.done = true;
            return result;
        }
        if (llama_vocab_is_eog(vocab, token)) {
            if (env.spec_done) *env.spec_done = true;
            result.done = true;
            return result;
        }
        if (env.dense_guard && env.dense_guard->verification.enabled && env.starts_code) {
            env.dense_guard->verification.code = env.starts_code(token);
        }
        if (env.spec_pending_token) *env.spec_pending_token = token;
        if (env.spec_pending_valid) *env.spec_pending_valid = true;
        if (env.draft_history && dflash && env.spec_type == "draft-dflash2" && env.spec_prompt_tokens) {
            env.draft_history->begin(env.spec_prompt_tokens->size());
        }
        result.output.push_back(token);
        return result;
    }

    if (env.current_position && *env.current_position >= env.n_ctx - env.overflow_headroom) {
        if (env.last_error) {
            *env.last_error = env.spec_type + " reached the context boundary. Speculative decoding disables context shifting.";
        }
        result.ok = false;
        return result;
    }

    const llama_pos base = env.current_position ? *env.current_position : 0;
    const int remaining = env.n_predict - (int) env.completion_tokens;
    const int context_room = env.n_ctx - env.overflow_headroom - (int) base - 1;
    const int allowed = std::max(0, std::min({
            env.spec_draft_n_max,
            std::max(0, remaining - 1),
            std::max(0, context_room)}));
    if (v3 && !(std::isfinite(env.temperature) && env.temperature > 0.0f)) {
        if (env.last_error) *env.last_error = "draft-mca-v3 requires positive sampling temperature.";
        result.ok = false;
        return result;
    }

    // The requested draft shape depends only on past verifications.
    if (policy && !io && policy->due()) update_policy();
    auto *guard = dflash && env.spec_type == "draft-dflash2" && !policy &&
                  env.dense_guard && env.dense_guard->enabled() ? env.dense_guard : nullptr;
    auto *dynamic = guard && guard->verification.enabled && env.temperature == 0.0f &&
            env.needs_single_step ? &guard->verification : nullptr;
    const int n_max = dynamic ? dynamic->choose(allowed, env.completion_tokens) :
            policy ? policy->choose(allowed) : guard ? guard->choose(allowed) : allowed;
    using Clock = std::chrono::steady_clock;
    const auto start = (policy || guard) ? Clock::now() : Clock::time_point{};
    const auto target_before = policy ? env.timing->target_us : 0;
    std::vector<std::vector<llama_token_data>> draft_q;
    MoeDraftIoPolicy::Confidence confidence;
    int proposed = 0;
    auto observe = [&](int width, unsigned accepted) {
        if (dynamic) {
            if (width > 0) dynamic->observe(int(accepted) + 1);
        } else if (guard) {
            const auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - start);
            guard->observe(width, accepted, static_cast<uint64_t>(std::max<int64_t>(1, elapsed.count())));
        }
        if (env.timing && dflash && width >= 0 && width <= MoeDraftPolicy::limit) {
            env.timing->observe_width(width, proposed);
        }
        if (policy && (io || width == policy->width())) {
            const auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - start);
            const auto target = env.timing->target_us - target_before;
            if (io) {
                io->observe(proposed, width, accepted, elapsed.count(), target, confidence);
                update_policy();
                return;
            }
            std::array<float, MoeDraftPolicy::limit> drawn{};
            if (policy->joint() && width > 0 && width <= MoeDraftPolicy::limit &&
                    draft_q.size() == size_t(width) && env.spec_draft_tokens &&
                    env.spec_draft_tokens->size() == draft_q.size()) {
                for (int i = 0; i < width; ++i) {
                    for (const auto &entry : draft_q[i]) {
                        if (entry.id == (*env.spec_draft_tokens)[i]) drawn[i] += entry.p;
                    }
                }
            }
#if defined(MCA_LCO_CL_LAB)
            if (env.spec_type == "draft-dspark" && env.spec_steps &&
                    (*env.spec_steps < 8 || *env.spec_steps % 16 == 0)) {
                __android_log_print(ANDROID_LOG_INFO, "MCA-llama",
                        "MCA CL LES: DSpark step=%lld width=%d accepted=%u elapsed_us=%lld target_us=%lld",
                        (long long)*env.spec_steps, width, accepted, (long long)elapsed.count(), (long long)target);
            }
#endif
            policy->observe(width, accepted, elapsed.count(), target, policy->joint() ? drawn.data() : nullptr);
        }
    };

    if (env.spec_draft_tokens) env.spec_draft_tokens->clear();
    const bool rejection = (dflash || v3) && std::isfinite(env.temperature) && env.temperature > 0.0f;
    MoePhaseTiming phases(env.timing);
    bool history_used = false;
#ifdef MCA_Q4_LAB
    // Q4_LAB probabilistic runs already execute DraftHistory inside common/speculative.cpp.
    const bool engine_history = !rejection;
#else
    const bool engine_history = true;
#endif
    if (!dynamic && n_max > 0 && dflash && env.spec_type == "draft-dflash2" && !io &&
            env.draft_history && engine_history && env.spec_prompt_tokens &&
            env.spec_draft_tokens && env.spec_pending_token) {
        const int history_width = std::min(n_max, 7);
        history_used = env.draft_history->propose(
                *env.spec_prompt_tokens, *env.spec_pending_token,
                history_width, llama_vocab_n_tokens(vocab), *env.spec_draft_tokens);
        if (history_used && rejection) {
            for (const auto id : *env.spec_draft_tokens) {
                draft_q.push_back({{id, 0.0f, 1.0f}});
            }
        }
    }
    if (history_used) {
        // Committed output match skips draft() completely; target verifies losslessly.
    } else if (n_max > 0 && code) {
        env.code_draft->propose(*env.spec_prompt_tokens, *env.spec_pending_token,
                                env.completion_tokens, n_max, *env.spec_draft_tokens);
    } else if (n_max > 0 && v3) {
        std::vector<int32_t> tokens;
        std::vector<McaV3Draft::Distribution> distributions;
        std::string error;
        const uint32_t seed = (uint32_t) common_sampler_get_seed(env.sampler);
        if (!env.draft_v3->propose(*env.spec_pending_token, n_max, seed,
                                   tokens, distributions, &error) ||
            (int) tokens.size() != n_max || (int) distributions.size() != n_max) {
            if (env.last_error) {
                *env.last_error = "draft-mca-v3 proposal failed: " +
                        (error.empty() ? std::string("candidate count mismatch") : error);
            }
            if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("v3_draft_failed");
            result.ok = false;
            return result;
        }
        *env.spec_draft_tokens = tokens;
        draft_q.reserve(distributions.size());
        for (const auto &distribution : distributions) {
            std::vector<llama_token_data> row;
            row.reserve(distribution.size());
            for (const auto &candidate : distribution) {
                row.push_back({candidate.id, std::log(candidate.p), candidate.p});
            }
            draft_q.push_back(std::move(row));
        }
    } else if (n_max > 0) {
        auto &draft_params = common_speculative_get_draft_params(env.speculative, 0);
        draft_params = {
                /* .drafting = */ true,
                /* .n_max    = */ n_max,
                /* .n_past   = */ base,
                /* .id_last  = */ env.spec_pending_token ? *env.spec_pending_token : LLAMA_TOKEN_NULL,
                /* .prompt   = */ env.spec_prompt_tokens,
                /* .result   = */ env.spec_draft_tokens,
                /* .result_q = */ rejection ? &draft_q : nullptr,
                /* .temp     = */ env.temperature,
                /* .seed     = */ rejection ? common_sampler_get_seed(env.sampler) : LLAMA_DEFAULT_SEED,
        };
        if (rejection && env.timing) env.timing->sampler_seed = draft_params.seed;
        run_draft(env.speculative, draft_params);
        if (env.trim_context && !env.trim_context(base, "draft pre-advance")) {
            if (env.invalidate_speculative_contexts) {
                env.invalidate_speculative_contexts(dflash ? "dflash_rollback_failed" : "mtp_draft_rollback_failed");
            }
            result.ok = false;
            return result;
        }
        if (env.is_stopped && env.is_stopped()) {
            result.done = true;
            return result;
        }
        if (dflash && env.spec_draft_tokens->empty()) {
            if (env.last_error) *env.last_error = "DFlash2 did not produce a candidate block.";
            if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("dflash_draft_failed");
            result.ok = false;
            return result;
        }
    }

    // DSpark without a Markov head proposes by argmax even at positive temperature.
    // DFlash2 always samples in that case. Validate the entire returned block before
    // clipping, otherwise a short or overlong q can look complete at the budget limit.
    const bool match_only = env.spec_type == "draft-dspark" && draft_q.empty();
    const bool rejection_q = rejection && env.spec_draft_tokens &&
                             !env.spec_draft_tokens->empty() && !match_only;
    const char *invalid = rejection_q ? draft_probability_error(
            *env.spec_draft_tokens, draft_q, llama_vocab_n_tokens(vocab)) : nullptr;
    if (invalid) {
        if (env.last_error) *env.last_error = env.spec_type + " invalid proposal: " + invalid + ".";
        if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("dflash_probabilities_missing");
        result.ok = false;
        return result;
    }
    if (env.spec_draft_tokens && env.spec_draft_tokens->size() > static_cast<size_t>(n_max)) {
        env.spec_draft_tokens->resize(n_max);
        if (rejection_q) draft_q.resize(n_max);
    }
    if (env.spec_draft_tokens) proposed = static_cast<int>(env.spec_draft_tokens->size());
    if (io && rejection_q && proposed == io->width() && std::abs(env.temperature - .6f) < 1.e-5f) {
        for (int i = 0; i < proposed; ++i) {
            confidence.append((*env.spec_draft_tokens)[i], draft_q[i]);
        }
        // The entire proposal was validated above. A stop at k depends
        // only on draws [0,k) and the pre-draw distribution of row k.
        // Keep the original conditional q for each admitted token.
        const int verify = io->verify_width(proposed, confidence);
        env.spec_draft_tokens->resize(verify);
        draft_q.resize(verify);
    }
    size_t draft_size = env.spec_draft_tokens ? env.spec_draft_tokens->size() : 0;
    if ((int) draft_size + 1 > env.n_batch) {
        if (env.last_error) {
            *env.last_error = env.spec_type + " verification batch exceeds effective n_batch.";
        }
        result.ok = false;
        return result;
    }

    mca::llama::batchClear(*env.batch);
    const llama_token pending_tok = env.spec_pending_token ? *env.spec_pending_token : LLAMA_TOKEN_NULL;
    mca::llama::batchAdd(*env.batch, pending_tok, base, {0}, true);
    if (env.spec_draft_tokens) {
        for (size_t i = 0; i < env.spec_draft_tokens->size(); ++i) {
            mca::llama::batchAdd(*env.batch, (*env.spec_draft_tokens)[i], base + 1 + (llama_pos) i, {0}, true);
        }
    }
    mca::llama::expert_prefetch_begin_step(env.context);
    phases.finish(&MoeDecodeTiming::draft_us);
    const int decode_rc = llama_decode(env.context, *env.batch);
    phases.finish(&MoeDecodeTiming::target_us);
    if (decode_rc != 0) {
        if (env.last_error) {
            *env.last_error = "llama_decode failed during " + env.spec_type + " verification: " + std::to_string(decode_rc);
        }
        if (env.trim_speculative_contexts) env.trim_speculative_contexts(base, "verification failure");
        result.ok = false;
        return result;
    }
    if (env.record_gpu_execution) env.record_gpu_execution();

    // Check before sampler, draft KV injection and streaming publication. Replaying
    // the current block cannot retract previously emitted tokens or advance RNG.
    if (dynamic && draft_size && env.needs_single_step(pending_tok, *env.spec_draft_tokens)) {
        if (!env.trim_speculative_contexts || !env.trim_speculative_contexts(base, "nanbeige recheck")) {
            result.ok = false;
            return result;
        }
        if (env.is_stopped && env.is_stopped()) {
            result.done = true;
            return result;
        }
        dynamic->repair(env.completion_tokens);
        common_speculative_accept(env.speculative, 0, 0);
        env.spec_draft_tokens->clear();
        draft_size = 0;
        mca::llama::batchClear(*env.batch);
        mca::llama::batchAdd(*env.batch, pending_tok, base, {0}, true);
        if (llama_decode(env.context, *env.batch) != 0) {
            if (env.last_error) *env.last_error = "Nanbeige single-step verification failed.";
            if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("nanbeige_recheck_failed");
            result.ok = false;
            return result;
        }
        phases.finish(&MoeDecodeTiming::target_us);
    }
    if (!code && !v3 && !common_speculative_process(env.speculative, to_common_batch(*env.batch))) {
        if (env.last_error) {
            *env.last_error = "common_speculative_process failed during " + env.spec_type + " verification.";
        }
        if (env.trim_speculative_contexts) env.trim_speculative_contexts(base, "process failure");
        result.ok = false;
        return result;
    }
    if (env.is_stopped && env.is_stopped()) {
        result.done = true;
        return result;
    }

    const llama_token committed_pending = pending_tok;
    phases.finish(&MoeDecodeTiming::inject_us);
    if (draft_size == 0) {
        const llama_token next = common_sampler_sample(env.sampler, env.context, 0);
        if (env.is_stopped && env.is_stopped()) {
            result.done = true;
            return result;
        }
        common_sampler_accept(env.sampler, next, true);
        phases.finish(&MoeDecodeTiming::sample_us);
        if (env.is_stopped && env.is_stopped()) {
            result.done = true;
            return result;
        }
        if (env.context_tokens) env.context_tokens->push_back(committed_pending);
        if (env.spec_prompt_tokens) env.spec_prompt_tokens->push_back(committed_pending);
        if (env.current_position) *env.current_position = base + 1;
        if (env.trim_speculative_contexts && !env.trim_speculative_contexts(base + 1, "single-token accept")) {
            result.ok = false;
            return result;
        }
        phases.finish(&MoeDecodeTiming::rollback_us);
        observe(0, 0);
#ifdef MCA_Q4_LAB
        llama_q4_lab_commit(env.context, base, 0, 0, !llama_vocab_is_eog(vocab, next), false);
#endif
        if (v3 && env.draft_v3 && !llama_vocab_is_eog(vocab, next)) {
            McaV3Draft::Taps taps{};
            std::string v3_error;
            if (!load_v3_taps(env.context, taps)) {
                if (env.last_error) *env.last_error = "draft-mca-v3 verification features were not extracted.";
                if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("v3_feature_missing");
                result.ok = false;
                return result;
            }
            const std::vector<int32_t> one{next};
            if (!env.draft_v3->commit_verified(0, one, taps, &v3_error)) {
                if (env.last_error) *env.last_error = "draft-mca-v3 commit failed: " + v3_error;
                if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("v3_commit_failed");
                result.ok = false;
                return result;
            }
        }
        if (llama_vocab_is_eog(vocab, next)) {
            if (env.spec_pending_token) *env.spec_pending_token = LLAMA_TOKEN_NULL;
            if (env.spec_pending_valid) *env.spec_pending_valid = false;
            if (env.spec_done) *env.spec_done = true;
            result.done = true;
            return result;
        }
        if (env.spec_pending_token) *env.spec_pending_token = next;
        if (env.spec_pending_valid) *env.spec_pending_valid = true;
        if (env.is_stopped && env.is_stopped()) {
            result.done = true;
            return result;
        }
        result.output.push_back(next);
        if (env.spec_steps) (*env.spec_steps)++;
        return result;
    }

    llama_tokens sampled;
    if (rejection_q) {
        std::vector<int> rows(draft_size + 1);
        std::iota(rows.begin(), rows.end(), 0);
        sampled = common_sampler_sample_and_accept_n_rejection(
                env.sampler, env.context, rows, *env.spec_draft_tokens, draft_q);
    } else {
        sampled = common_sampler_sample_and_accept_n(env.sampler, env.context, *env.spec_draft_tokens);
    }
    phases.finish(&MoeDecodeTiming::sample_us);
    if (env.is_stopped && env.is_stopped()) {
        result.done = true;
        return result;
    }
    if (sampled.empty()) {
        if (env.last_error) {
            *env.last_error = env.spec_type + " verification returned no sampled tokens.";
        }
        if (env.trim_speculative_contexts) env.trim_speculative_contexts(base, "empty verification result");
        result.ok = false;
        return result;
    }

    size_t eog_index = sampled.size();
    for (size_t i = 0; i < sampled.size(); ++i) {
        if (llama_vocab_is_eog(vocab, sampled[i])) {
            eog_index = i;
            break;
        }
    }
    const uint16_t accepted = (uint16_t) std::min(eog_index, sampled.size() - 1);
    if (code) env.code_draft->observe(static_cast<int>(draft_size), accepted);
    else if (!v3) common_speculative_accept(env.speculative, 0, accepted);
    if (history_used && env.draft_history) env.draft_history->accept(accepted);
    if (env.is_stopped && env.is_stopped()) {
        result.done = true;
        return result;
    }

    if (env.context_tokens) env.context_tokens->push_back(committed_pending);
    if (env.spec_prompt_tokens) env.spec_prompt_tokens->push_back(committed_pending);
    for (size_t i = 0; i < accepted; ++i) {
        if (env.context_tokens) env.context_tokens->push_back(sampled[i]);
        if (env.spec_prompt_tokens) env.spec_prompt_tokens->push_back(sampled[i]);
    }
    if (env.current_position) *env.current_position = base + 1 + accepted;
    if (env.trim_speculative_contexts && !env.trim_speculative_contexts(base + 1 + accepted, "accepted verification")) {
        result.ok = false;
        return result;
    }
    phases.finish(&MoeDecodeTiming::rollback_us);

    observe(static_cast<int>(draft_size), accepted);
#ifdef MCA_Q4_LAB
    llama_q4_lab_commit(env.context, base, draft_size, accepted, eog_index, rejection_q);
#endif
    if (v3 && env.draft_v3 && eog_index >= sampled.size()) {
        McaV3Draft::Taps taps{};
        std::string v3_error;
        if (!load_v3_taps(env.context, taps)) {
            if (env.last_error) *env.last_error = "draft-mca-v3 verification features were not extracted.";
            if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("v3_feature_missing");
            result.ok = false;
            return result;
        }
        if (!env.draft_v3->commit_verified((int) accepted, sampled, taps, &v3_error)) {
            if (env.last_error) *env.last_error = "draft-mca-v3 verification commit failed: " + v3_error;
            if (env.invalidate_speculative_contexts) env.invalidate_speculative_contexts("v3_commit_failed");
            result.ok = false;
            return result;
        }
    }
    if (env.spec_drafted_tokens && env.spec_draft_tokens) {
        *env.spec_drafted_tokens += (long long) env.spec_draft_tokens->size();
    }
    if (env.spec_accepted_tokens) *env.spec_accepted_tokens += accepted;
    if (env.spec_steps) (*env.spec_steps)++;

    if (eog_index < sampled.size()) {
        result.output.assign(sampled.begin(), sampled.begin() + (long long) eog_index);
        if (env.spec_pending_token) *env.spec_pending_token = LLAMA_TOKEN_NULL;
        if (env.spec_pending_valid) *env.spec_pending_valid = false;
        if (env.spec_done) *env.spec_done = true;
        result.done = true;
    } else {
        result.output = sampled;
        if (env.spec_pending_token) *env.spec_pending_token = sampled.back();
        if (env.spec_pending_valid) *env.spec_pending_valid = true;
    }
    if (env.is_stopped && env.is_stopped()) {
        result.output.clear();
        result.done = true;
    }
    return result;
#else
    return result;
#endif
}

SpecChunkResult LlamaSpeculativeEngine::generate_chunk(
        SpeculativeEnvironment &env,
        std::string &cached_token_chars,
        long long &completion_tokens,
        int max_tokens) {
    SpecChunkResult res;
    const SpecStepResult step = speculative_step(env);
    if (!step.ok) {
        res.is_failed = true;
        res.error_message = env.last_error && !env.last_error->empty()
                ? *env.last_error
                : env.spec_type + " generation failed.";
        return res;
    }
    if (env.is_stopped && env.is_stopped()) {
        res.is_stopped = true;
        return res;
    }
    if (step.output.empty()) {
        if (step.done) {
            res.is_done = true;
            res.normal_finished = true;
        }
        return res;
    }
    completion_tokens += (long long) step.output.size();
#if MCA_WITH_LLAMA_CPP
    for (const llama_token token : step.output) {
        cached_token_chars += common_token_to_piece(env.context, token);
    }
#endif
    const bool output_boundary_valid = mca::request::is_valid_utf8(cached_token_chars.c_str());
    if (output_boundary_valid) {
        res.has_output = true;
        res.output = cached_token_chars;
        cached_token_chars.clear();
    }
    if (step.done) {
        res.is_done = true;
        if (output_boundary_valid) {
            res.normal_finished = true;
        }
    } else if (max_tokens > 0 && completion_tokens >= max_tokens) {
        res.is_done = true;
        if (output_boundary_valid) {
            res.max_tokens_finished = true;
        }
    }
    return res;
}

} // namespace llm
} // namespace mca
