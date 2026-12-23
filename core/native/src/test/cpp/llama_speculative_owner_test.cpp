// Guard + reproduction harness for P1-01 (GGUF draft-MTP persistent owner).
//
// The defect: native_engine.cpp moved the session-scoped `common_speculative_ptr g_speculative`
// into a temporary `SpeculativeEnvironment` on every generateNextChunk() and never moved it back,
// so the draft-MTP engine was destroyed at the end of the first chunk and every later chunk ran
// without a speculative context.
//
// This translation unit exercises the *production* mca/llm/llama_speculative_engine.cpp state
// machine (prepare -> draft -> verify -> accept -> chunk) against scripted llama.cpp doubles, so it
// runs without a GGUF model and still proves:
//   * one session-scoped owner survives >= 20 chunks of a long generation,
//   * every chunk borrows the same live handle (pointer identity),
//   * the handle is released exactly once, at session teardown, and never by a chunk,
//   * normal EOS, max tokens, stop, decode failure, helper exception, repeated begin,
//     prefix-cache target-context invalidation and unload/reload keep that invariant,
//   * the session glue in native_engine.cpp cannot take ownership of the session engine again
//     (source contract).
//
// Two builds of this same file are used as evidence:
//   green (default)                : the fixed tree -> every check must pass.
//   -DMCA_SPECULATIVE_LEGACY_MOVE_GLUE + the frozen pre-fix sources on the include path
//                                  : reproduces P1-01 -> chunk 2 fails with
//                                    "draft-mtp step requested without an active speculative
//                                     context." and the source contract fails.
//
// The llama.cpp side is a link seam only (fixtures/llama_test_doubles.{hpp,cpp}); the production
// MTP logic under test is unchanged.

#include "mca/llm/llama_speculative_engine.hpp"

#include "fixtures/llama_test_doubles.hpp"

#include <cstdint>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

namespace {

using llama_test_doubles::script;

int g_checks = 0;
int g_failures = 0;

void check(bool ok, const std::string &what) {
    ++g_checks;
    if (ok) {
        std::cout << "  [ok]   " << what << "\n";
    } else {
        ++g_failures;
        std::cout << "  [FAIL] " << what << "\n";
    }
}

void section(const std::string &name) {
    std::cout << "\n== " << name << " ==\n";
}

// ---------------------------------------------------------------------------------------------
// Stable fake llama handles: the doubles never dereference them.
// ---------------------------------------------------------------------------------------------
llama_model *const kFakeModel = reinterpret_cast<llama_model *>(0x2000);
llama_context *const kFakeTarget = reinterpret_cast<llama_context *>(0x3000);
llama_context *const kFakeMtp = reinterpret_cast<llama_context *>(0x4000);
common_sampler *const kFakeSampler = reinterpret_cast<common_sampler *>(0x5000);

// Batch storage shaped like the one native_engine.cpp prepares with llama_batch_init().
struct BatchBuffer {
    std::vector<llama_token> token;
    std::vector<llama_pos> pos;
    std::vector<int32_t> n_seq_id;
    std::vector<std::vector<llama_seq_id>> seq_ids;
    std::vector<llama_seq_id *> seq_id_ptrs;
    std::vector<int8_t> logits;
    llama_batch batch{};

    explicit BatchBuffer(int capacity)
        : token((size_t) capacity),
          pos((size_t) capacity),
          n_seq_id((size_t) capacity),
          seq_ids((size_t) capacity, std::vector<llama_seq_id>(1, 0)),
          seq_id_ptrs((size_t) capacity),
          logits((size_t) capacity) {
        for (int i = 0; i < capacity; ++i) seq_id_ptrs[(size_t) i] = seq_ids[(size_t) i].data();
        batch.n_tokens = 0;
        batch.token = token.data();
        batch.embd = nullptr;
        batch.pos = pos.data();
        batch.n_seq_id = n_seq_id.data();
        batch.seq_id = seq_id_ptrs.data();
        batch.logits = logits.data();
    }
};

const common_speculative *borrowed(const mca::llm::SpeculativeEnvironment &env) {
#if defined(MCA_SPECULATIVE_LEGACY_MOVE_GLUE)
    return env.speculative.get();
#else
    return env.speculative;
#endif
}

// Faithful transcription of the session-level speculative state in native_engine.cpp: the pointer
// semantics of make_speculative_environment_locked() / generateNextChunk() / unload are the code
// under test, so they are mirrored here one-to-one and pinned by the source contract below.
struct Session {
    BatchBuffer batch_buffer{64};

    common_speculative_ptr g_speculative;  // native_engine.cpp: the persistent session owner
    bool g_spec_requested = true;
    bool g_spec_request_active = false;
    bool g_spec_done = false;
    std::string g_spec_request_reason = "disabled";
    llama_token g_spec_pending_token = LLAMA_TOKEN_NULL;
    bool g_spec_pending_valid = false;
    llama_tokens g_spec_prompt_tokens;
    llama_tokens g_spec_draft_tokens;
    long long g_spec_drafted_tokens = 0;
    long long g_spec_accepted_tokens = 0;
    long long g_spec_steps = 0;
    llama_pos g_current_position = 0;
    llama_tokens g_context_tokens;
    int g_n_ctx = 4096;
    int g_n_batch = 64;
    int g_n_predict = 512;
    int spec_draft_n_max = 4;
    std::string g_last_error;
    std::string g_cached_token_chars;
    long long completion_tokens = 0;
    bool g_cache_state_valid = false;
    std::string g_cache_reuse_reason = "disabled";

    bool stop_requested = false;
    int invalidate_calls = 0;
    int trim_calls = 0;
    int gpu_execution_records = 0;
    int chunks = 0;
    std::vector<const common_speculative *> borrow_history;

    // Mirrors native_engine.cpp invalidate_speculative_contexts_locked(): the reference
    // (76348a5b) releases the session-scoped engine here, before the contexts are cleared.
    void invalidate_speculative_contexts_locked(const std::string &reason) {
        g_speculative.reset();
        g_spec_request_active = false;
        g_spec_request_reason = reason;
        g_spec_pending_token = LLAMA_TOKEN_NULL;
        g_spec_pending_valid = false;
        g_spec_done = true;
        g_spec_prompt_tokens.clear();
        g_spec_draft_tokens.clear();
        ++invalidate_calls;
    }

    bool stop_speculative_request_if_requested_locked() {
        if (!stop_requested) return false;
        invalidate_speculative_contexts_locked("stopped");
        return true;
    }

    // Mirrors native_engine.cpp clear_target_context_locked(): cache/context churn does NOT
    // release the session engine.
    void clear_target_context_locked(const std::string &reason) {
        g_current_position = 0;
        g_cache_state_valid = false;
        g_cache_reuse_reason = reason;
        g_context_tokens.clear();
    }

    mca::llm::SpeculativeEnvironment make_speculative_environment_locked() {
        mca::llm::SpeculativeEnvironment env;
        env.model = kFakeModel;
        env.context = kFakeTarget;
        env.mtp_context = kFakeMtp;
        env.batch = &batch_buffer.batch;
        env.sampler = kFakeSampler;
#if defined(MCA_SPECULATIVE_LEGACY_MOVE_GLUE)
        // Pre-fix P1-01 glue: the persistent owner is moved out of the session.
        env.speculative = std::move(g_speculative);
#else
        // Fixed glue: the session keeps the unique_ptr, the environment only borrows it.
        env.speculative_owner = &g_speculative;
        env.speculative = g_speculative.get();
#endif
        env.spec_requested = g_spec_requested;
        env.spec_request_active = &g_spec_request_active;
        env.spec_request_reason = &g_spec_request_reason;
        env.spec_done = &g_spec_done;
        env.spec_pending_token = &g_spec_pending_token;
        env.spec_pending_valid = &g_spec_pending_valid;
        env.spec_prompt_tokens = &g_spec_prompt_tokens;
        env.spec_draft_tokens = &g_spec_draft_tokens;
        env.spec_drafted_tokens = &g_spec_drafted_tokens;
        env.spec_accepted_tokens = &g_spec_accepted_tokens;
        env.spec_steps = &g_spec_steps;
        env.current_position = &g_current_position;
        env.context_tokens = &g_context_tokens;
        env.n_ctx = g_n_ctx;
        env.n_batch = g_n_batch;
        env.n_predict = g_n_predict;
        env.spec_draft_n_max = spec_draft_n_max;
        env.overflow_headroom = 4;
        env.completion_tokens = completion_tokens;
        env.last_error = &g_last_error;
        env.is_stopped = [this]() { return stop_speculative_request_if_requested_locked(); };
        env.trim_context = [this](llama_pos, const char *) {
            ++trim_calls;
            return true;
        };
        env.trim_speculative_contexts = [this](llama_pos, const char *) {
            ++trim_calls;
            return true;
        };
        env.invalidate_speculative_contexts = [this](const std::string &r) {
            invalidate_speculative_contexts_locked(r);
        };
        env.record_gpu_execution = [this]() { ++gpu_execution_records; };
        return env;
    }

    bool prepare_speculative_request_locked() {
        auto env = make_speculative_environment_locked();
        const bool ok = mca::llm::LlamaSpeculativeEngine::prepare_speculative_request(env);
#if defined(MCA_SPECULATIVE_LEGACY_MOVE_GLUE)
        g_speculative = std::move(env.speculative);  // pre-fix native_engine.cpp L827
#endif
        return ok;
    }

    // native_engine.cpp generateNextChunk() MTP branch.
    mca::llm::SpecChunkResult generate_next_chunk(int max_tokens) {
        ++chunks;
        auto spec_env = make_speculative_environment_locked();
        borrow_history.push_back(borrowed(spec_env));
        return mca::llm::LlamaSpeculativeEngine::generate_chunk(
                spec_env, g_cached_token_chars, completion_tokens, max_tokens);
    }

    void unload() { g_speculative.reset(); }
};

const common_speculative *owner_handle(const Session &s) { return s.g_speculative.get(); }

// Engine instance identity that survives address reuse (free + allocate can return the same
// address, which must not be mistaken for "the same engine is still installed").
int owner_serial(const Session &s) { return s.g_speculative != nullptr ? s.g_speculative->serial : -1; }

std::string ptr_text(const void *p) {
    std::ostringstream out;
    out << p;
    return out.str();
}

void script_single_token_first_chunk(llama_token first) {
    script().sampled.push_back(first);
}

void script_draft_round(llama_token base) {
    script().drafts.push_back({base, base + 1, base + 2, base + 3});
    script().verified.push_back({base, base + 1, base + 2, base + 3, base + 4});
}

// True when every recorded chunk borrow saw the same handle (kept readable in both builds).
bool borrowed_history_matches(const Session &session, const common_speculative *owner);

bool shared_owner_across_chunks(const Session &session, const common_speculative *owner) {
    return owner != nullptr && borrowed_history_matches(session, owner);
}

// ---------------------------------------------------------------------------------------------
// Scenario 1: long generation (24 chunks) on one persistent owner.
// ---------------------------------------------------------------------------------------------
void scenario_long_generation() {
    section("long_generation: 24 chunks, one session owner");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    for (int i = 0; i < 24; ++i) script_draft_round(201 + 10 * i);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const common_speculative *owner = owner_handle(session);
    check(owner != nullptr, "session owns a live draft-MTP engine after prepare");
    check(script().init_calls == 1, "exactly one engine was created");

    llama_token prompt_ids[] = {7, 8};
    llama_batch prompt{};
    prompt.n_tokens = 2;
    prompt.token = prompt_ids;
    if (!owner) return;
    auto &draft = *session.g_speculative;
    check(mca::llm::LlamaSpeculativeEngine::process_prompt_batch(&draft, prompt), "prompt reaches draft engine");
    check(draft.process_calls == 1 && draft.last_prompt_size == 2, "all prompt tokens processed once");
    draft.process_ok = false;
    check(!mca::llm::LlamaSpeculativeEngine::process_prompt_batch(&draft, prompt), "prefill failure propagates");
    draft.process_ok = true;

    int produced = 0;
    bool same_owner_every_chunk = owner != nullptr;
    for (int chunk = 0; chunk < 24; ++chunk) {
        const auto res = session.generate_next_chunk(0);
        if (res.is_failed) {
            std::cout << "  chunk " << (chunk + 1) << " failed: " << res.error_message << "\n";
        }
        check(!res.is_failed, "chunk " + std::to_string(chunk + 1) + " completed");
        if (res.is_failed) break;
        if (res.has_output) ++produced;
        if (!shared_owner_across_chunks(session, owner)) same_owner_every_chunk = false;
    }
    check(same_owner_every_chunk, "every chunk borrowed the same live owner handle");
    check(session.chunks == 24, "24 chunks were requested");
    check(produced == 24, "24 chunks returned output (long generation actually produced tokens)");
    check(script().free_calls == 0, "no chunk released the session engine");
    check(script().live_engines == 1, "exactly one live engine while the session runs");
    check(script().peak_live_engines == 1, "the session never held two engines at once");
    check(session.completion_tokens >= 100, "long generation advanced well past the first chunk");
    check(script().sample_and_accept_calls >= 20, "the MTP draft/verify path ran for every later chunk");
    check(script().accepted_history.size() >= 20, "common_speculative_accept() ran for every later chunk");
    check(script().max_batch_tokens >= 5, "the verification batch carried the draft tokens, not a plain decode");

    session.unload();
    check(script().free_calls == 1, "unload releases the engine exactly once");
    check(script().live_engines == 0, "no engine survives unload");
    session.unload();
    check(script().free_calls == 1, "repeated unload does not double free");
}

// In pre-fix builds the session owner disappears after the first chunk; this helper keeps the
// scenario readable in both builds.
bool borrowed_history_matches(const Session &session, const common_speculative *owner) {
    for (const common_speculative *seen : session.borrow_history) {
        if (seen != owner) return false;
    }
    return true;
}
// ---------------------------------------------------------------------------------------------
// Scenario 2: sensitivity check -- if the owner is lost, the next chunk must fail loudly.
// ---------------------------------------------------------------------------------------------
void scenario_owner_loss_is_detected() {
    section("owner_loss_is_detected: the guard notices a lost owner");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    for (int i = 0; i < 4; ++i) script_draft_round(301 + 10 * i);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const auto first = session.generate_next_chunk(0);
    check(!first.is_failed, "chunk 1 completed");

    // Reproduce the pre-fix lifetime from the caller side: the session drops its owner while the
    // request is still marked active.  A correct caller never does this, and the engine must
    // report a hard failure instead of silently decoding without a speculative context.
    session.g_speculative.reset();
    const auto second = session.generate_next_chunk(0);
    check(second.is_failed, "chunk 2 fails when the session owner is gone");
    check(second.error_message.find("without an active speculative context") != std::string::npos,
          "failure names the missing speculative context: " + second.error_message);
    check(session.g_spec_request_active, "request stays flagged active, so the loss is observable");
    session.unload();
}

// ---------------------------------------------------------------------------------------------
// Scenario 3: normal EOS must finish the chunk and keep the session engine alive.
// ---------------------------------------------------------------------------------------------
void scenario_normal_eos() {
    section("normal_eos");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    script().drafts.push_back({201, 202, 203});
    script().verified.push_back({201, 2, 203});  // token 2 is EOG

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const common_speculative *owner = owner_handle(session);
    const auto first = session.generate_next_chunk(0);
    check(!first.is_failed && first.has_output, "chunk 1 produced the first token");

    const auto eos = session.generate_next_chunk(0);
    check(!eos.is_failed, "EOS chunk is not a failure");
    check(eos.is_done, "EOS chunk reports done");
    check(eos.normal_finished, "EOS chunk reports normal_finished");
    check(!eos.max_tokens_finished, "EOS chunk is not a max-token stop");
    check(owner_handle(session) == owner, "EOS keeps the same session owner");
    check(script().free_calls == 0, "EOS does not release the session engine");
    session.unload();
    check(script().free_calls == 1, "unload after EOS releases the engine exactly once");
}

// ---------------------------------------------------------------------------------------------
// Scenario 4: max tokens boundary.
// ---------------------------------------------------------------------------------------------
void scenario_max_tokens() {
    section("max_tokens");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    script_draft_round(401);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const common_speculative *owner = owner_handle(session);
    const auto first = session.generate_next_chunk(6);
    check(!first.is_failed && !first.is_done, "chunk 1 stays below the max-token budget");

    const auto last = session.generate_next_chunk(6);
    check(!last.is_failed, "max-token chunk is not a failure");
    check(last.is_done, "max-token chunk reports done");
    check(last.max_tokens_finished, "max-token chunk reports max_tokens_finished");
    check(owner_handle(session) == owner, "max-token stop keeps the same session owner");
    session.unload();
    check(script().free_calls == 1, "unload after max tokens releases the engine exactly once");
}

// ---------------------------------------------------------------------------------------------
// Scenario 5: stop request.
// ---------------------------------------------------------------------------------------------
void scenario_stop_request() {
    section("stop_request");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    script_draft_round(501);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const common_speculative *owner = owner_handle(session);
    check(!session.generate_next_chunk(0).is_failed, "chunk 1 completed");

    session.stop_requested = true;
    const auto stopped = session.generate_next_chunk(0);
    check(stopped.is_stopped, "chunk 2 reports the stop request");
    check(!stopped.has_output, "stop chunk publishes no token");
    check(!stopped.is_failed, "stop is not reported as a failure");
    // Reference (76348a5b) owner semantics: the invalidation that a stop triggers releases the
    // session-scoped engine, and the engine that chunk 1 used is the one released.
    check(owner_handle(session) == nullptr, "stop leaves no session engine installed");
    check(owner != nullptr && owner->released, "the engine chunk 1 used is the one that was released");
    check(script().free_calls == 1, "stop released the engine exactly once");
    check(script().live_engines == 0, "no engine is live after the stop");
    check(session.g_spec_request_reason == "stopped", "stop records its invalidation reason");
    // Every stop check inside the step runs the (idempotent) invalidation again; the release must
    // still happen exactly once, which the free_calls checks above pin down.
    check(session.invalidate_calls >= 1,
          "stop invalidates the speculative contexts (idempotent, calls=" +
                  std::to_string(session.invalidate_calls) + ")");
    session.unload();
    check(script().free_calls == 1, "teardown after stop does not double free");
}

// ---------------------------------------------------------------------------------------------
// Scenario 5b: invalidation outside a chunk (prefill failure / caller-invalidated context)
// releases the engine exactly once and the next begin adopts a fresh one.
// ---------------------------------------------------------------------------------------------
void scenario_invalidate_releases_engine() {
    section("invalidate_releases_engine");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    script_single_token_first_chunk(200);
    for (int i = 0; i < 2; ++i) script_draft_round(551 + 10 * i);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const common_speculative *owner = owner_handle(session);
    const int first_serial = owner_serial(session);
    check(!session.generate_next_chunk(0).is_failed, "chunk 1 completed");

    // Mirrors native_engine.cpp's prefill failure / context_invalidated_by_caller paths.
    session.invalidate_speculative_contexts_locked("prefill_failed");
    check(owner_handle(session) == nullptr, "invalidation releases the session owner");
    check(owner != nullptr && owner->released, "the invalidation released the engine chunk 1 used");
    check(script().free_calls == 1, "invalidation released the engine exactly once");
    check(script().live_engines == 0, "no engine is live after invalidation");
    check(session.g_spec_request_reason == "prefill_failed", "invalidation reason is recorded");

    session.g_spec_pending_token = LLAMA_TOKEN_NULL;
    session.g_spec_pending_valid = false;
    session.g_spec_done = false;
    check(session.prepare_speculative_request_locked(), "the next begin adopts a fresh engine");
    check(owner_serial(session) != first_serial, "the next begin created a different engine");
    check(script().init_calls == 2 && script().free_calls == 1, "one create and one release so far");
    check(!session.generate_next_chunk(0).is_failed, "generation works again after invalidation");
    session.unload();
    check(script().free_calls == 2, "final teardown released the second engine exactly once");
    check(script().live_engines == 0, "no engine survives the final teardown");
}

// ---------------------------------------------------------------------------------------------
// Scenario 6: decode failure inside the verification step.
// ---------------------------------------------------------------------------------------------
void scenario_decode_failure() {
    section("decode_failure");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    script_draft_round(601);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    check(!session.generate_next_chunk(0).is_failed, "chunk 1 completed");

    script().decode_rc = -7;
    const auto failed = session.generate_next_chunk(0);
    check(failed.is_failed, "decode failure fails the chunk");
    check(failed.error_message.find("llama_decode failed during draft-mtp verification") != std::string::npos,
          "decode failure message preserved: " + failed.error_message);
    check(script().free_calls == 0, "the failed chunk itself does not release the session engine");

    // native_engine.cpp tears the request down on failure (g_speculative.reset()).
    session.unload();
    check(script().free_calls == 1, "teardown after decode failure releases the engine exactly once");
}

// ---------------------------------------------------------------------------------------------
// Scenario 7: a helper throws while a chunk is in flight.
// ---------------------------------------------------------------------------------------------
void scenario_helper_exception() {
    section("helper_exception");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    script_draft_round(701);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const common_speculative *owner = owner_handle(session);
    check(!session.generate_next_chunk(0).is_failed, "chunk 1 completed");

    bool caught = false;
    llama_test_doubles::throw_on_next_double_call("scripted helper failure");
    try {
        (void) session.generate_next_chunk(0);
    } catch (const std::exception &e) {
        caught = true;
        std::cout << "  caught: " << e.what() << "\n";
    }
    check(caught, "helper exception propagates to the caller");
    check(owner_handle(session) == owner, "the session owner is still the same live engine");
    check(script().free_calls == 0, "the exception did not release the session engine");
    check(script().live_engines == 1, "exactly one engine is live after the exception");
    session.unload();
    check(script().free_calls == 1, "teardown after the exception releases the engine exactly once");
    check(script().peak_live_engines == 1, "no engine was leaked or duplicated");
}

// ---------------------------------------------------------------------------------------------
// Scenario 8: repeated begin() on the same session replaces the engine exactly once.
// ---------------------------------------------------------------------------------------------
void scenario_repeated_begin() {
    section("repeated_begin");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    for (int i = 0; i < 4; ++i) script_draft_round(801 + 10 * i);

    check(session.prepare_speculative_request_locked(), "first begin adopts an engine");
    const common_speculative *first_owner = owner_handle(session);
    const int first_serial = owner_serial(session);
    check(!session.generate_next_chunk(0).is_failed, "first generation chunk completed");
    check(borrowed_history_matches(session, first_owner), "the first phase borrowed one live owner");
    session.g_spec_pending_token = LLAMA_TOKEN_NULL;
    session.g_spec_pending_valid = false;
    session.g_spec_done = false;
    script().sampled.push_back(110);
    check(session.prepare_speculative_request_locked(), "second begin adopts an engine");
    const common_speculative *second_owner = owner_handle(session);
    check(second_owner != nullptr, "second begin leaves a live engine");
    check(owner_serial(session) != first_serial, "second begin replaced the engine instance");
    check(script().init_calls == 2, "exactly two engines were created");
    check(script().free_calls == 1, "the first engine was released exactly once");
    check(script().live_engines == 1, "only one engine is live after the replacement");
    check(!session.generate_next_chunk(0).is_failed, "chunk after the second begin completed");
    check(owner_handle(session) == second_owner && owner_serial(session) != first_serial,
          "later chunks keep borrowing the replacement owner");
    session.unload();
    check(script().free_calls == 2, "each engine was released exactly once");
    check(script().live_engines == 0, "no engine survives unload");
}

// ---------------------------------------------------------------------------------------------
// Scenario 9: prefix-cache target-context invalidation between chunks keeps the owner.
// ---------------------------------------------------------------------------------------------
void scenario_prefix_cache_reuse() {
    section("prefix_cache_reuse");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    for (int i = 0; i < 8; ++i) script_draft_round(901 + 10 * i);

    check(session.prepare_speculative_request_locked(), "prepare_speculative_request() succeeds");
    const common_speculative *owner = owner_handle(session);
    check(!session.generate_next_chunk(0).is_failed, "chunk 1 completed");

    // native_engine.cpp disables prefix-cache reuse for draft-MTP and clears/reuses the target
    // context around requests.  That is clear_target_context_locked(), not an invalidation: it
    // must not release the session-scoped engine.
    for (int round = 0; round < 4; ++round) {
        session.clear_target_context_locked("disabled_by_draft_mtp");
        session.g_spec_prompt_tokens.clear();
        const auto res = session.generate_next_chunk(0);
        check(!res.is_failed, "chunk after cache invalidation round " + std::to_string(round + 1) + " completed");
        check(owner_handle(session) == owner, "cache invalidation round " + std::to_string(round + 1) +
                                              " keeps the same live owner");
        check(script().free_calls == 0, "cache invalidation never releases the session engine");
    }
    session.unload();
    check(script().free_calls == 1, "unload after cache churn releases the engine exactly once");
}

// ---------------------------------------------------------------------------------------------
// Scenario 10: unload / reload cycle.
// ---------------------------------------------------------------------------------------------
void scenario_unload_reload() {
    section("unload_reload");
    script().reset();
    Session session;
    script_single_token_first_chunk(100);
    script_single_token_first_chunk(200);  // the reload's first chunk
    for (int i = 0; i < 2; ++i) script_draft_round(1001 + 10 * i);

    check(session.prepare_speculative_request_locked(), "first load adopts an engine");
    const common_speculative *first_owner = owner_handle(session);
    const int first_serial = owner_serial(session);
    check(!session.generate_next_chunk(0).is_failed, "chunk before unload completed");
    session.unload();
    check(script().free_calls == 1, "unload released the first engine exactly once");
    check(script().live_engines == 0, "no engine is live after unload");

    session.g_spec_pending_token = LLAMA_TOKEN_NULL;
    session.g_spec_pending_valid = false;
    session.g_spec_done = false;
    session.g_context_tokens.clear();
    session.g_current_position = 0;
    check(session.prepare_speculative_request_locked(), "reload adopts a new engine");
    const common_speculative *second_owner = owner_handle(session);
    check(second_owner != nullptr && owner_serial(session) != first_serial,
          "reload created a different live engine");
    check(second_owner != first_owner || owner_serial(session) != first_serial,
          "the pre-unload engine instance is gone");
    check(!session.generate_next_chunk(0).is_failed, "chunk after reload completed");
    check(script().peak_live_engines == 1, "no two engines were ever live at the same time");
    session.unload();
    check(script().free_calls == 2, "each engine was released exactly once across unload/reload");
    check(script().live_engines == 0, "no engine survives the final unload");
}

// ---------------------------------------------------------------------------------------------
// Source contract: the production session glue must keep borrowing the persistent owner.
// ---------------------------------------------------------------------------------------------
std::string read_text_file(const std::string &path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return std::string();
    std::ostringstream out;
    out << in.rdbuf();
    return out.str();
}

bool contains(const std::string &haystack, const std::string &needle) {
    return haystack.find(needle) != std::string::npos;
}

std::string dir_of(const std::string &path) {
    const std::size_t slash = path.find_last_of("/\\");
    return slash == std::string::npos ? std::string(".") : path.substr(0, slash);
}

void source_contract(int argc, char **argv) {
    // T2B16: the session-owner contract spans the split native_engine TUs; the union is
    // every supplied file, and dir_of() still anchors on native_engine.cpp (argv[1]).
    const std::string native_engine_path = argv[1];
    section("source_contract: " + native_engine_path);
    std::string source;
    for (int i = 1; i < argc; ++i) {
        source += read_text_file(argv[i]);
    }
    if (source.empty()) {
        check(false, "native_engine.cpp is readable at the given path");
        return;
    }
    const std::string header_path = dir_of(native_engine_path) + "/mca/llm/llama_speculative_engine.hpp";
    const std::string engine_path = dir_of(native_engine_path) + "/mca/llm/llama_speculative_engine.cpp";
    const std::string header = read_text_file(header_path);
    const std::string engine = read_text_file(engine_path);

    check(!source.empty(), "native_engine.cpp readable");
    check(!header.empty(), "llama_speculative_engine.hpp readable at " + header_path);
    check(!engine.empty(), "llama_speculative_engine.cpp readable at " + engine_path);

    check(contains(source, "env.speculative = g_speculative.get();"),
          "native_engine.cpp borrows the session owner (.get()) when building an environment");
    check(contains(source, "env.speculative_owner = &g_speculative;"),
          "native_engine.cpp hands the environment a non-owning owner slot");
    check(!contains(source, "std::move(g_speculative)"),
          "native_engine.cpp never moves the persistent session owner into a temporary");
    check(!contains(source, "g_speculative = std::move("),
          "native_engine.cpp never adopts an engine back out of a temporary environment");
    check(contains(source, "common_speculative_begin(g_speculative.get()"),
          "begin() is still driven from the live session owner");
    check(contains(source, "g_speculative.reset()"),
          "session teardown still releases the engine explicitly");
    // Reference (76348a5b) invalidation semantics: the owner is released inside
    // invalidate_speculative_contexts_locked(), before the target/MTP contexts are cleared.
    const std::size_t invalidate_at = source.find("void invalidate_speculative_contexts_locked");
    check(invalidate_at != std::string::npos &&
                  source.find("g_speculative.reset();", invalidate_at) != std::string::npos &&
                  source.find("g_speculative.reset();", invalidate_at) < invalidate_at + 700,
          "invalidation releases the session engine (reference owner semantics)");

    check(contains(header, "common_speculative *speculative{nullptr};"),
          "SpeculativeEnvironment borrows the engine through a raw pointer");
    check(contains(header, "common_speculative_ptr *speculative_owner{nullptr};"),
          "SpeculativeEnvironment publishes a created engine into the session owner slot");
    check(!contains(header, "common_speculative_ptr speculative;"),
          "SpeculativeEnvironment cannot own the engine");

    check(contains(engine, "env.speculative_owner->reset()"),
          "a new request releases the previous session engine before creating its replacement");
    check(contains(engine, "*env.speculative_owner = std::move("),
          "a created engine is published to the session owner slot");
    check(contains(engine, "env.speculative = env.speculative_owner->get();"),
          "the environment only borrows the engine it just published");
}

using DraftMode = mca::llm::MoeDraftPolicy::MetadataMode;

void scenario_adaptive_zero_width(DraftMode mode) {
    section("warm draft after an ordinary token");
    script().reset();
    Session session;
    auto env = session.make_speculative_environment_locked();
    mca::llm::MoeDecodeTiming stats;
    mca::llm::MoeDraftPolicy policy;
    env.draft_policy = &policy;
    env.read_counters = [](llama_context *, bool poll) {
        return mca::llm::MoeDraftPolicy::Counters{0, 0, poll ? 4 : -1};
    };
    env.timing = &stats;
    env.draft_mode = mode;
    env.spec_type = "draft-dflash2";
    env.spec_draft_n_max = 3;
    env.temperature = .6f;
    env.completion_tokens = 1;
    env.n_predict = 400;
    session.g_spec_steps = 17;
    using Engine = mca::llm::LlamaSpeculativeEngine;
    check(Engine::prepare_speculative_request(env) && session.g_spec_steps == 0 &&
          policy.enabled() && policy.joint() == (mode == DraftMode::joint_v1) &&
          stats.io_adaptive == (mode == DraftMode::joint_v2),
          "reset request-local counters and select requested policy");
    session.g_spec_pending_token = 44;
    session.g_spec_pending_valid = true;
    script().sampled.push_back(30);
    const auto output = Engine::speculative_step(env);
    check(output.ok && output.output == llama_tokens{30} && session.g_spec_pending_token == 30 &&
          session.g_speculative->draft_calls == 0 && session.g_speculative->process_calls == 1 &&
          stats.width_steps[0] == 1 && session.g_spec_prompt_tokens.back() == 44 &&
          session.g_spec_drafted_tokens == 0, "skip prediction but inject committed token");
    env.draft_mode = DraftMode::disabled;
    check(Engine::prepare_speculative_request(env) && !policy.enabled() && !stats.io_adaptive,
          "fixed width on next request");
}

void scenario_io_width() {
    section("I/O-aware DFlash2 verification and cumulative prefill counters");
    using Engine = mca::llm::LlamaSpeculativeEngine;
    using Policy = mca::llm::MoeDraftPolicy;
    script().reset();
    Session session;
    auto env = session.make_speculative_environment_locked();
    mca::llm::MoeDecodeTiming stats;
    Policy policy;
    static Policy::Counters counters;
    static int polls;
    polls = 0;
    counters = {};
    counters.misses = 99;
    env.draft_policy = &policy;
    env.read_counters = [](llama_context *, bool poll) {
        if (poll) ++polls;
        return counters;
    };
    env.timing = &stats;
    env.draft_mode = DraftMode::joint_v2;
    env.spec_type = "draft-dflash2";
    env.spec_draft_n_max = 7;
    env.temperature = .6f;
    check(Engine::prepare_speculative_request(env) && policy.io() && !polls,
          "capture cumulative counters before prefill without polling thermal service");
    counters.misses += 1234;
    counters.transfer_wait_us = 5000000;
    script().sampled.push_back(44);
    auto result = Engine::speculative_step(env);
    check(result.ok && result.output == llama_tokens{44} && polls == 1 &&
          stats.before_decode.since(stats.before_prefill).misses == 1234 &&
          stats.after_decode.since(stats.before_decode).misses == 0,
          "first token anchors decode after prefill, excluding earlier requests");
    // Prime the controller without relying on the speed of test doubles.
    for (int i = 0; i < 10; ++i) {
        policy.io()->observe(5, 5, 5, 180000, 175000, {});
        counters.misses += 240;
        counters.transfer_wait_us += 60000;
        policy.update(counters);
    }
    check(policy.width() == 7, "prime a complete seven-row proposal");
    counters.misses += 200;
    counters.transfer_wait_us += 20000;
    script().drafts.push_back({20, 21, 22, 23, 24, 25, 26});
    script().verified.push_back({20, 21, 22, 99});
    env.completion_tokens = 1;
    result = Engine::speculative_step(env);
    const auto traffic = stats.after_decode.since(stats.before_decode);
    check(result.ok && result.output == llama_tokens({20, 21, 22, 99}) && script().rejection_calls == 1 &&
          script().verification_rows == std::vector<int>({0, 1, 2, 3}) &&
          session.g_spec_draft_tokens == llama_tokens({20, 21, 22}),
          "only the admitted prefix and its target bonus row reach rejection sampling");
    check(session.g_current_position == 4 && session.g_context_tokens == llama_tokens({44, 20, 21, 22}) &&
          session.g_spec_pending_token == 99 && session.g_spec_accepted_tokens == 3 &&
          session.g_spec_drafted_tokens == 3 && stats.width_steps[3] == 1 &&
          stats.proposal_tokens == 7 && stats.trimmed_tokens == 4 && stats.trimmed_steps == 1,
          "rollback, proposed, verified, accepted and pending tokens remain distinct");
    check(stats.sampler_seed == 42, "record the actual target sampler seed");
    check(traffic.valid && traffic.misses == 2600 && traffic.wait_us == 620000 && polls == 1 &&
          !stats.before_decode.since(stats.after_decode).valid,
          "decode counters include the final block, exclude prefill and reject counter resets");
    const mca::llm::MoeProcessUsage start{10, 5, 2, 35, 22, true};
    const mca::llm::MoeProcessUsage end{19, 6, 12, 45, 33, true};
    const auto delta = end.since(start);
    check(delta.valid && delta.minor_faults == 9 && delta.major_faults == 1 &&
          delta.input_blocks == 10 && delta.user_us == 10 && delta.kernel_us == 11 &&
          !start.since(end).valid && !end.since({}).valid,
          "process usage excludes past work and rejects missing or reset counters");
    env.draft_mode = DraftMode::disabled;
    check(Engine::prepare_speculative_request(env) && !policy.enabled() &&
          stats.sampler_seed == -1 && !stats.before_decode.valid && !stats.after_decode.valid,
          "clear previous request evidence for a fixed-width trial");
    counters.misses += 87;
    script().sampled.push_back(37);
    const auto fixed = Engine::speculative_step(env);
    check(fixed.ok && fixed.output == llama_tokens{37} &&
          stats.before_decode.since(stats.before_prefill).misses == 87 && polls == 1,
          "fixed-width baseline observes identical prefill boundaries without adaptation");
}

void scenario_dense_draft_guard() {
    section("dense DFlash2 adaptive pause/resume guard");
    using Engine = mca::llm::LlamaSpeculativeEngine;
    using Guard = mca::llm::DenseDraftGuard;
    script().reset();
    Session session;
    auto env = session.make_speculative_environment_locked();
    Guard guard;
    env.dense_guard = &guard;
    env.timing = nullptr;
    env.spec_type = "draft-dflash2";
    env.spec_draft_n_max = 7;
    env.completion_tokens = 1;
    env.n_predict = 400;
    check(Engine::prepare_speculative_request(env) && guard.enabled() &&
          guard.state() == Guard::State::drafting,
          "dense draft-dflash2 enables DenseDraftGuard");

    // Prime low acceptance to enter probing_plain (width 0, warm draft KV).
    for (unsigned i = 0; i < Guard::kWarmupDraft + Guard::kWindowDraft; ++i) {
        guard.observe(7, 1, 310000);
    }
    check(guard.state() == Guard::State::probing_plain && guard.choose(7) == 0,
          "dense guard transitions to probing_plain");
    session.g_spec_pending_token = 44;
    session.g_spec_pending_valid = true;
    script().sampled.push_back(30);
    const auto paused = Engine::speculative_step(env);
    check(paused.ok && paused.output == llama_tokens{30} && session.g_spec_pending_token == 30 &&
          session.g_speculative->draft_calls == 0 && session.g_speculative->process_calls == 1 &&
          session.g_spec_drafted_tokens == 0 && guard.paused_steps() == 1,
          "paused dense step skips draft() while keeping draft KV warm via process()");

    // Opt-out via fixed metadata disables the guard.
    env.dense_guard_opt_out = true;
    check(Engine::prepare_speculative_request(env) && !guard.enabled(),
          "dense_guard_opt_out disables DenseDraftGuard");

    // When MoE draft_policy is active, DenseDraftGuard defers to it.
    env.dense_guard_opt_out = false;
    mca::llm::MoeDecodeTiming stats;
    mca::llm::MoeDraftPolicy policy;
    env.timing = &stats;
    env.draft_policy = &policy;
    env.draft_mode = DraftMode::joint_v2;
    env.read_counters = [](llama_context *, bool poll) {
        return mca::llm::MoeDraftPolicy::Counters{0, 0, poll ? 4 : -1};
    };
    check(Engine::prepare_speculative_request(env) && policy.enabled() && !guard.enabled(),
          "active MoE draft_policy takes precedence over DenseDraftGuard");
}

void scenario_greedy_draft_history() {
    section("lossless DraftHistory exact output copy");
    using Engine = mca::llm::LlamaSpeculativeEngine;
    script().reset();
    Session session;
    auto env = session.make_speculative_environment_locked();
    mca::llm::DraftHistory history;
    env.draft_history = &history;
    env.timing = nullptr;
    env.spec_type = "draft-dflash2";
    env.spec_draft_n_max = 3;
    env.temperature = 0.0f;
    env.completion_tokens = 12;
    env.n_predict = 64;
    check(Engine::prepare_speculative_request(env), "prepare greedy DraftHistory");
    // Prompt is [1,2,3]; two committed occurrences of [10..16, 31,32,33] give votes == 2.
    history.begin(3);
    session.g_spec_prompt_tokens = {
            1,2,3,
            10,11,12,13,14,15,16, 31,32,33,
            10,11,12,13,14,15,16, 31,32,33,
            10,11,12,13,14,15};
    session.g_spec_pending_token = 16;
    session.g_spec_pending_valid = true;
    script().verified.push_back({31,32,33,99});
    const auto copied = Engine::speculative_step(env);
    check(copied.ok && copied.output == llama_tokens({31,32,33,99}) &&
          session.g_speculative->draft_calls == 0 && history.copies() == 1 &&
          history.copied() == 3 && history.accepted() == 3,
          "greedy DraftHistory skips draft() on exact committed output match");

    // Verify probabilistic DraftHistory also skips draft() safely with point-mass q=1.0 when MCA_Q4_LAB is off.
    env.temperature = 0.6f;
    history.begin(3);
    session.g_spec_prompt_tokens = {
            1,2,3,
            10,11,12,13,14,15,16, 31,32,33,
            10,11,12,13,14,15,16, 31,32,33,
            10,11,12,13,14,15};
    session.g_spec_pending_token = 16;
    session.g_spec_pending_valid = true;
    script().verified.push_back({31,32,33,99});
    const auto prob_copied = Engine::speculative_step(env);
    check(prob_copied.ok && prob_copied.output == llama_tokens({31,32,33,99}) &&
          session.g_speculative->draft_calls == 0 && script().rejection_calls == 1 &&
          history.copies() == 1 && history.accepted() == 3,
          "non-Q4Lab probabilistic DraftHistory uses exact point-mass rejection sampling");
}

void scenario_code_and_block_prediction() {
    section("adaptive code draft and target verification");
    script().reset();
    Session session;
    auto env = session.make_speculative_environment_locked();
    mca::llm::CodeDraft code;
    env.code_draft = &code;
    env.spec_type = "draft-code";
    env.mtp_context = nullptr;
    env.spec_draft_n_max = 2;
    using Engine = mca::llm::LlamaSpeculativeEngine;
    check(Engine::prepare_speculative_request(env) && !session.g_speculative &&
          session.g_spec_request_active, "code prediction needs no auxiliary model");
    const llama_tokens history{1,2,3,4,5,6,31,32,1,2,3,4,5};
    llama_tokens proposal;
    code.propose(history, 6, 6, 2, proposal);
    check(proposal.empty(), "no proposals from prompt tokens");
    code.propose(history, 6, 14, 2, proposal);
    check(proposal == llama_tokens({31,32}), "exact suffix proposes a prior continuation");
    session.g_spec_prompt_tokens = history;
    session.g_spec_pending_token = 6;
    session.g_spec_pending_valid = true;
    env.completion_tokens = 14;
    env.n_predict = 20;
    script().verified.push_back({77});
    const auto step = Engine::speculative_step(env);
    check(step.ok && step.output == llama_tokens({77}) && session.g_spec_drafted_tokens == 2 &&
          session.g_spec_accepted_tokens == 0, "only the target correction is emitted after rejection");
    check(session.g_spec_prompt_tokens.back() == 6 && session.g_spec_pending_token == 77 &&
          session.trim_calls == 1, "rollback leaves the pending token out of committed history");
    code.propose(history, 6, 14, 2, proposal);
    check(proposal.empty(), "rejected draft backs off");
    check(Engine::prepare_speculative_request(env), "new request clears backoff");
    code.propose(history, 6, 14, 2, proposal);
    check(proposal.size() == 2, "new request can propose immediately");
    env.spec_type = "draft-dflash2";
    check(!Engine::prepare_speculative_request(env) && !session.g_spec_request_active,
          "missing DFlash2 context cannot silently disable the requested mode");
    env.mtp_context = kFakeMtp;
    check(Engine::prepare_speculative_request(env), "prepare a block draft");
    env.completion_tokens = 18;
    session.g_spec_pending_token = 4;
    session.g_spec_pending_valid = true;
    script().drafts.push_back({80,81});
    const auto limited = Engine::speculative_step(env);
    check(limited.ok && limited.output == llama_tokens({80,81}) && session.g_spec_draft_tokens.size() == 1,
          "the remaining budget includes the target's bonus token");
    check(script().rejection_calls == 0, "greedy verification does not request probabilities");
    script().drafts.push_back({});
    const auto failed = Engine::speculative_step(env);
    check(!failed.ok && !session.g_spec_request_active && !session.g_speculative,
          "a failed block draft invalidates the session instead of reporting a speedup");
}

void scenario_probabilistic_block_prediction() {
    section("DFlash2 target-distribution verification");
    using Engine = mca::llm::LlamaSpeculativeEngine;
    using Mode = llama_test_doubles::Script::Distribution;
    for (auto mode : {Mode::normal, Mode::missing, Mode::partial, Mode::extra, Mode::nonfinite, Mode::duplicate, Mode::wrong_token,
                      Mode::wrong_mass, Mode::fail}) {
        script().reset();
        Session session;
        auto env = session.make_speculative_environment_locked();
        env.spec_type = "draft-dflash2";
        env.temperature = 0.6f;
        env.n_predict = 4;
        env.completion_tokens = 1;
        check(Engine::prepare_speculative_request(env), "prepare probabilistic block draft");
        session.g_spec_pending_token = 11;
        session.g_spec_pending_valid = true;
        script().distribution = mode;
        script().drafts.push_back({20,21,22});
        script().verified.push_back({20,2});
        if (mode == Mode::fail) {
            bool thrown = false;
            try { Engine::speculative_step(env); }
            catch (const std::runtime_error &) { thrown = true; }
            check(thrown && env.speculative->dparams.result_q == nullptr,
                  "exceptions detach the temporary probabilities");
            continue;
        }
        const auto step = Engine::speculative_step(env);
        if (mode != Mode::normal) {
            check(!step.ok && !session.g_speculative && !session.g_spec_request_active &&
                  script().decode_calls == 0 && script().rejection_calls == 0,
                  "incomplete or corrupt q invalidates the draft before verification");
            continue;
        }
        const auto &params = env.speculative->dparams;
        check(params.temp == env.temperature && params.seed == 42 && !params.result_q,
              "use the request temperature and seed and detach probabilities");
        check(script().rejection_calls == 1 && script().verification_rows == std::vector<int>({0,1,2}),
              "clip both candidates and probabilities to reserve the bonus row");
        check(step.ok && step.done && step.output == llama_tokens({20}) &&
              session.g_spec_accepted_tokens == 1 && session.g_spec_drafted_tokens == 2,
              "stop at the target EOG without committing the rejected suffix");
    }
    for (auto mode : {Mode::missing, Mode::partial, Mode::normal}) {
        script().reset();
        Session session;
        auto env = session.make_speculative_environment_locked();
        env.spec_type = "draft-dspark";
        env.temperature = 0.6f;
        env.n_predict = 4;
        env.completion_tokens = 1;
        check(Engine::prepare_speculative_request(env), "prepare DSpark");
        session.g_spec_pending_token = 11;
        session.g_spec_pending_valid = true;
        script().distribution = mode;
        script().drafts.push_back({20,21,22});
        script().verified.push_back({20,2});
        const auto step = Engine::speculative_step(env);
        if (mode == Mode::partial) {
            check(!step.ok && !session.g_speculative && script().decode_calls == 0,
                  "DSpark cannot verify with a partial Markov distribution");
        } else {
            check(step.ok && step.done && step.output == llama_tokens{20} &&
                  script().rejection_calls == (mode == Mode::normal ? 1 : 0),
                  "DSpark verifies by match only when the Markov distribution is absent");
        }
    }
}

} // namespace

int main(int argc, char **argv) {
    std::cout << "mca draft-MTP session owner guard\n";
#if defined(MCA_SPECULATIVE_LEGACY_MOVE_GLUE)
    std::cout << "mode: LEGACY (pre-fix move glue; P1-01 reproduction)\n";
#else
    std::cout << "mode: FIXED (session keeps the unique_ptr owner)\n";
#endif

    scenario_long_generation();
    scenario_owner_loss_is_detected();
    scenario_normal_eos();
    scenario_max_tokens();
    scenario_stop_request();
    scenario_invalidate_releases_engine();
    scenario_decode_failure();
    scenario_helper_exception();
    scenario_repeated_begin();
    scenario_prefix_cache_reuse();
    scenario_unload_reload();
    scenario_code_and_block_prediction();
    scenario_probabilistic_block_prediction();
    scenario_adaptive_zero_width(DraftMode::window_v1);
    scenario_adaptive_zero_width(DraftMode::joint_v1);
    scenario_adaptive_zero_width(DraftMode::joint_v2);
    scenario_io_width();
    scenario_dense_draft_guard();
    scenario_greedy_draft_history();

    // The session engine must never be touched after the session released it: every double call on
    // a released engine is counted by the link seam.
    const int uses_after_release =
            script().total_uses_after_release + script().uses_after_release;
    check(uses_after_release == 0,
          "no speculative engine was used after its release (uses_after_release=" +
                  std::to_string(uses_after_release) + ")");

    if (argc > 1) {
        source_contract(argc, argv);
    } else {
        std::cout << "\n(no native_engine.cpp path supplied; source contract skipped)\n";
    }

    std::cout << "\nchecks=" << g_checks << " failures=" << g_failures << "\n";
    if (g_failures != 0) {
        std::cout << "RESULT: FAIL\n";
        return 1;
    }
    std::cout << "RESULT: PASS\n";
    return 0;
}
