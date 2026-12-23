// Offline selector calibration. No application dependencies or access to chat storage.
#include "common.h"
#include "llama.h"
#include "llama-cpp.h"
#include "backbone_tap.hpp"
#include "moe_draft_reranker.hpp"
#ifdef MCA_DRAFT_WIDE
#include "moe_draft_recall.hpp"
#endif
#include "sampling.h"
#include "speculative.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <numeric>
#include <stdexcept>
#include <vector>

namespace {
constexpr int calibration_width = 5;
constexpr int code_width = 3;
constexpr int recent = 1024;
constexpr int k = 16;
constexpr int rank = 256;
constexpr int hidden = 2048;
constexpr int packed = k * (1 + k);
constexpr int extra_offset = packed + k + rank;
constexpr int extra_count = 4 * 64 + rank;
static_assert(extra_offset + extra_count <= hidden);
struct Example {
    int32_t task, offset, predecessor;
    int32_t ids[k];
    float logits[k], scores[k], teacher[k], gate[rank];
};
static_assert(sizeof(Example) == 4 * (3 + 4 * k + rank));
void require(bool ok, const char *why) { if (!ok) throw std::runtime_error(why); }

using Reranker = mca::llm::DraftReranker;
// Only the offline auxiliary context can opt into this tap. result_norm
// includes the anchor at column zero, while the selector skips that column.
struct DraftState {
    std::array<float, (calibration_width + 1) * hidden> values;
    bool captured = false;

    static bool observe(ggml_tensor *t, bool ask, void *arg) {
        if (ask) return std::strcmp(ggml_get_name(t), "result_norm") == 0;
        auto &state = *static_cast<DraftState *>(arg);
        if (state.captured || t->type != GGML_TYPE_F32 || t->ne[0] != hidden ||
                t->ne[1] != calibration_width + 1 || !ggml_is_contiguous(t) ||
                ggml_nbytes(t) != sizeof(state.values)) return false;
        ggml_backend_tensor_get(t, state.values.data(), 0, sizeof(state.values));
        state.captured = true;
        return true;
    }
};
#ifdef MCA_DRAFT_WIDE
// Rebuild only the selected predecessor column for the independent sampler
// check. Preserve all 64 inputs and conditional scores for V4 diagnostics.
void unpack_recall(const llama_model *model, const mca::llm::DraftRecall &cache, llama_token anchor,
                   const llama_tokens &draft, std::vector<float> &lattice) {
    using Recall = mca::llm::DraftRecall;
    require(Recall::header(lattice.data()), "missing W01 recall header");
    for (size_t i = 0; i < draft.size(); ++i) {
        float *row = lattice.data() + (i + 1) * hidden;
        Recall::Selection selected;
        require(llama_draft_recall_select(model, cache, row, i ? draft[i - 1] : anchor, selected),
                "invalid wide proposal");
        auto *extra = row + extra_offset;
        for (int j = 0; j < Recall::count; ++j) {
            extra[j] = row[j];
            extra[64 + j] = float(selected.global[j]);
            extra[128 + j] = row[64 + j];
            extra[192 + j] = selected.conditional[j];
        }
        std::copy_n(selected.condition.data(), rank, extra + 256);
        std::memmove(row + packed + k, row + 128, rank * sizeof(float));
        std::copy_n(selected.ids.data(), k, row);
        for (int j = 0; j < k; ++j) std::copy_n(selected.scores.data(), k, row + k + j * k);
        std::copy_n(selected.unary.data(), k, row + packed);
    }
}
#endif
// Replay the entire block against the pre-draw prefix. Checking the adjusted
// scores, order and normalized q catches a missing runtime hook on export.
void verify_proposals(const Reranker &net, const llama_tokens &history, llama_token pending,
                      const llama_tokens &draft, const std::vector<std::vector<llama_token_data>> &q,
                      const float *lattice, float temperature) {
    int col = 0;
    llama_tokens prefix;
    for (size_t step = 0; step < draft.size(); ++step) {
        const float *row = lattice + (step + 1) * hidden;
        const float *scores = row + k + col * k;
        require(q[step].size() == k, "invalid proposal support");
        Reranker::Scores adjusted;
        if (step < net.positions()) {
            require(net.apply(history, pending, prefix, row, scores, k, adjusted), "invalid reranker inputs");
            scores = adjusted.data();
        }
        const float maximum = *std::max_element(scores, scores + k);
        double sum = 0;
        for (int i = 0; i < k; ++i) sum += std::exp((scores[i] - maximum) / temperature);
        col = -1;
        for (int i = 0; i < k; ++i) {
            const auto &candidate = q[step][i];
            require(candidate.id >= 0 && candidate.id < 248320 && row[i] == float(candidate.id) &&
                    std::isfinite(scores[i]) && scores[i] == candidate.logit, "lattice alignment mismatch");
            const double probability = std::exp((scores[i] - maximum) / temperature) / sum;
            require(std::abs(probability - candidate.p) < 1e-6, "proposal probability mismatch");
            if (candidate.id == draft[step]) col = i;
        }
        require(col >= 0 && q[step][col].p > 0, "missing predecessor");
        prefix.push_back(draft[step]);
    }
}

void save_row(std::ostream &out, const llama_token_data_array &p, int task, int offset,
              const float *row, llama_token pred, const std::vector<llama_token_data> &q,
              const llama_tokens *prefix) {
    Example ex{};
    ex.task = task;
    ex.offset = offset;
    ex.predecessor = pred;
    require(p.size > 0 && p.size <= 20 && q.size() == k, "unexpected sampling support");
    double mass = 0;
    for (size_t j = 0; j < p.size; ++j) mass += p.data[j].p;
    require(std::abs(mass - 1.0) < 1e-5, "invalid teacher soft labels");
    for (int i = 0; i < k; ++i) {
        ex.ids[i] = static_cast<int32_t>(row[i]);
        ex.logits[i] = row[packed + i];
        ex.scores[i] = q[i].logit;
        for (size_t j = 0; j < p.size; ++j) {
            if (p.data[j].id == ex.ids[i]) ex.teacher[i] = p.data[j].p;
        }
    }
    // The offline selector pads unused channels to zero. V6 stores 128
    // active lanes and 128 reserved lanes in the original 256-float slot.
    std::copy_n(row + packed + k, rank, ex.gate);
    out.write(reinterpret_cast<const char *>(&ex), sizeof(ex));
    if (prefix) {
        // Fixed-width suffix ending in the known predecessor. No unverified
        // tokens, future labels or raw application data enter this feature.
        std::array<llama_token, recent> suffix;
        suffix.fill(LLAMA_TOKEN_NULL);
        const auto count = std::min<size_t>(prefix->size(), recent - 1);
        std::copy(prefix->end() - count, prefix->end(), suffix.end() - 1 - count);
        suffix.back() = pred;
        out.write(reinterpret_cast<const char *>(suffix.data()), sizeof(suffix));
    }
    require(out.good(), "cannot write examples");
}
// V3 only. One row per reached proposal, followed by the full target support.
// The final token in each block is either a replacement or a bonus.
struct Rejection {
    int32_t base, width, accepted, first, proposal, final_token, eog, target_size;
    int32_t ids[20];
    float p[20], q[k];
};
static_assert(sizeof(Rejection) == 4 * (8 + 40 + k));

int verify_block(std::ostream &out, int task, llama_model *model, llama_context *ctx,
                 common_sampler *sampler, const llama_tokens &draft,
                 const std::vector<std::vector<llama_token_data>> &q,
                 const std::vector<float> &lattice, llama_tokens &history, llama_token &pending, bool wide,
                 const DraftState *state, bool renewal) {
    const auto *vocab = llama_model_get_vocab(model);
    const int width = int(draft.size());
    const int base = int(history.size());
    const auto first = pending;
    // A shadow sampler recovers p on exactly the reached prefixes. The actual
    // verifier owns all acceptance, replacement and bonus draws.
    common_sampler_ptr shadow(common_sampler_clone(sampler));
    require(bool(shadow), "failed to clone sampler");
    std::vector<int> indices(width + 1);
    std::iota(indices.begin(), indices.end(), 0);
    const auto tokens = common_sampler_sample_and_accept_n_rejection(sampler, ctx, indices, draft, q);
    require(!tokens.empty() && tokens.size() <= draft.size() + 1, "bad rejection result");
    auto stop = std::find_if(tokens.begin(), tokens.end(),
            [&](llama_token token) { return llama_vocab_is_eog(vocab, token); });
    const bool eog = stop != tokens.end();
    const int accepted = std::min(int(stop - tokens.begin()), int(tokens.size()) - 1);
    for (int i = 0; i <= accepted; ++i) {
        if (i < width) {
            common_sampler_sample(shadow.get(), ctx, i);
            const auto *p = common_sampler_get_candidates(shadow.get(), true);
            const float *row = lattice.data() + (i + 1) * hidden;
            save_row(out, *p, task, i, row, pending, q[i], &history);
            Rejection extra{base, width, accepted, first, draft[i], tokens[accepted], int(eog), int(p->size)};
            for (size_t j = 0; j < p->size; ++j) {
                extra.ids[j] = p->data[j].id;
                extra.p[j] = p->data[j].p;
            }
            for (int j = 0; j < k; ++j) extra.q[j] = q[i][j].p;
            out.write(reinterpret_cast<const char *>(&extra), sizeof(extra));
            if (wide) out.write(reinterpret_cast<const char *>(row + extra_offset), extra_count * sizeof(float));
            if (state) out.write(reinterpret_cast<const char *>(state->values.data() + (i + 1) * hidden),
                                 hidden * sizeof(float));
            require(out.good(), "rejection trace write failed");
        } else if (renewal) {
            // All proposals passed. Only the shadow sampler reads this last
            // distribution. It has accepted the same prefix as the verifier.
            common_sampler_sample(shadow.get(), ctx, i);
            const auto *p = common_sampler_get_candidates(shadow.get(), true);
            require(p->size > 0 && p->size <= 20, "invalid bonus distribution");
            Rejection bonus{base, width, accepted, first, tokens[i], tokens[i], int(eog), int(p->size)};
            for (size_t j = 0; j < p->size; ++j) {
                bonus.ids[j] = p->data[j].id;
                bonus.p[j] = p->data[j].p;
            }
            out.write(reinterpret_cast<const char *>(&bonus), sizeof(bonus));
            require(out.good(), "bonus write failed");
        }
        if (i < accepted) {
            require(tokens[i] == draft[i], "invalid accepted prefix");
            common_sampler_accept(shadow.get(), tokens[i], true);
        }
        history.push_back(pending);
        pending = tokens[i];
    }
    return accepted;
}

std::string conversation(const std::string &request) {
    const auto a = request.find('\t');
    if (a == std::string::npos) return request;
    const auto b = request.find('\t', a + 1);
    require(a > 0 && b != std::string::npos && b > a + 1 && b + 1 < request.size() &&
            request.find('\t', b + 1) == std::string::npos, "invalid multi-turn fixture");
    return request.substr(0, a) + "<|im_end|>\n<|im_start|>assistant\n" +
            request.substr(a + 1, b - a - 1) + "<|im_end|>\n<|im_start|>user\n" + request.substr(b + 1);
}

void collect(llama_model *model, llama_context *ctx, llama_context *aux, int task,
             const std::string &request, int limit, std::ostream &out, bool code, int width, bool rejection, bool wide,
             DraftState *state, DraftBackboneTap *features, bool renewal) {
    if (features) features->start(task);
    llama_memory_clear(llama_get_memory(ctx), false);
    llama_memory_clear(llama_get_memory(aux), false);
    common_params_speculative spec{};
    spec.types = {COMMON_SPECULATIVE_TYPE_DRAFT_DFLASH2};
    spec.draft.ctx_tgt = ctx;
    spec.draft.ctx_dft = aux;
    spec.draft.n_max = width;
    spec.draft.n_min = 0;
    spec.draft.p_min = 0.f;
    spec.draft.backend_sampling = false;
    spec.draft.probabilistic = true;
    Reranker net;
    char encoded[Reranker::encoded_bytes + 1];
    const int bytes = llama_model_meta_val_str(llama_get_model(aux), Reranker::key, encoded, sizeof(encoded));
    require(bytes < 0 || (code && net.load(encoded, bytes)), "unsupported reranker for trace");
#ifdef MCA_DRAFT_WIDE
    mca::llm::DraftRecall cache;
    if (wide) require(llama_draft_recall_prepare(llama_get_model(aux), cache), "missing W01 selector");
#endif
    common_speculative_ptr engine(common_speculative_init(spec, 1));
    require(bool(engine), "DFlash2 init failed");
    common_params_sampling params;
    params.seed = 42;
    params.temp = 0.6f;
    params.top_k = 20;
    params.top_p = 0.9f;
    params.min_p = 0.f;
    params.penalty_repeat = 1.05f;
    params.penalty_last_n = 64;
    common_sampler_ptr sampler(common_sampler_init(model, params));
    require(bool(sampler), "sampler init failed");
    const auto *vocab = llama_model_get_vocab(model);
    const std::string prompt =
        "<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n" +
        request + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
    auto history = common_tokenize(ctx, prompt, true, true);
    require(history.size() > 1 && history.size() + limit + width < llama_n_ctx(ctx), "context limit");
    common_batch batch(ctx);
    for (int i = 0; i < int(history.size()); ++i) {
        batch.add(history[i], i, 0, i + 1 == int(history.size()));
        if (batch.size() == int(llama_n_ubatch(ctx)) || i + 1 == int(history.size())) {
            require(llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "prompt failed");
            require(common_speculative_process(engine.get(), batch), "draft prompt failed");
            if (features) features->injected(int(batch.size()));
            batch.clear();
        }
    }
    common_speculative_begin(engine.get(), 0, history);
    auto pending = common_sampler_sample(sampler.get(), ctx, -1);
    common_sampler_accept(sampler.get(), pending, true);
    int examples = 0, rounds = 0, accepted = 0, delivered = 1;
    while (examples < limit && !llama_vocab_is_eog(vocab, pending)) {
        if (rejection && limit - delivered <= width) break;
        const int base = int(history.size());
        llama_tokens draft;
        std::vector<std::vector<llama_token_data>> q;
        auto &dp = common_speculative_get_draft_params(engine.get(), 0);
        dp = {true, width, base, pending, &history, &draft, &q, params.temp, params.seed};
        if (state) state->captured = false;
        common_speculative_draft(engine.get());
        dp = {};
        require(!state || state->captured, "missing normalized draft states");
        require(draft.size() == width && draft.size() == q.size(), "incomplete draft");
        const float *rows = llama_get_embeddings_nextn(aux);
        require(rows != nullptr, "no selector output");
        // Injection overwrites this buffer. Keep exactly one block until verification ends.
        std::vector<float> lattice(rows, rows + (width + 1) * hidden);
#ifdef MCA_DRAFT_WIDE
        if (wide) unpack_recall(llama_get_model(aux), cache, pending, draft, lattice);
#endif
        verify_proposals(net, history, pending, draft, q, lattice.data(), params.temp);
        if (features) features->drafted(base, pending);
        require(llama_memory_seq_rm(llama_get_memory(aux), 0, base, -1), "draft rollback failed");
        batch.clear();
        batch.add(pending, base, 0, true);
        for (int i = 0; i < width; ++i) batch.add(draft[i], base + 1 + i, 0, true);
        require(llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "decode failed");
        require(common_speculative_process(engine.get(), batch), "injection failed");
        int i = 0;
        if (rejection) {
            i = verify_block(out, task, model, ctx, sampler.get(), draft, q, lattice, history, pending,
                             wide, state, renewal);
            if (features) features->injected(i + 1);
            examples += std::min(width, i + 1);
            delivered += i + !llama_vocab_is_eog(vocab, pending);
        } else for (;; ++i) {
            // Legacy independent target draws stop at the first mismatch.
            const auto token = common_sampler_sample(sampler.get(), ctx, i);
            if (i < width && examples < limit) {
                const float *row = lattice.data() + (i + 1) * hidden;
                save_row(out, *common_sampler_get_candidates(sampler.get(), true),
                         task, i, row, pending, q[i], code ? &history : nullptr);
                ++examples;
            }
            common_sampler_accept(sampler.get(), token, true);
            history.push_back(pending);
            pending = token;
            if (i == width || examples >= limit || token != draft[i] || llama_vocab_is_eog(vocab, token)) break;
        }
        common_speculative_accept(engine.get(), 0, i);
        require(llama_memory_seq_rm(llama_get_memory(ctx), 0, int(history.size()), -1), "target trim failed");
        require(llama_memory_seq_rm(llama_get_memory(aux), 0, int(history.size()), -1), "draft trim failed");
        accepted += i;
        if (++rounds % 32 == 0 || examples == limit || rounds == 1 ||
            (rejection && (limit - delivered <= width || llama_vocab_is_eog(vocab, pending)))) {
            out.flush();
            std::cout << "task=" << task << " rows=" << examples << " rounds=" << rounds
                      << (rejection ? " accepted=" : " matched=") << accepted;
            if (rejection) std::cout << " width=" << width << " delivered=" << delivered;
            std::cout << std::endl;
        }
    }
    require(examples > 0, "no usable labels");
}

void run(char **args, int limit, int from, int to, const std::string &mode) {
    const bool wide = mode == "--recall-5";
#ifndef MCA_DRAFT_WIDE
    require(!wide, "rebuild teacher with MCA_DRAFT_WIDE support");
#endif
    const bool tap = mode == "--hidden-5";
    const bool s128 = mode == "--s128-5";
    const bool renewal = mode == "--renewal-5";
    const bool backbone = renewal || mode == "--backbone-5";
    const bool rejection = tap || wide || s128 || backbone || mode == "--rejection-3" || mode == "--rejection-5";
    const bool code = rejection || mode == "--code";
    const int width = mode == "--rejection-3" || mode == "--code" ? code_width : calibration_width;
    std::ifstream tasks(args[3]);
    require(tasks.good() && limit > 0 && limit <= 4096 && from >= 0 && from < to && to <= 4096,
            "bad task range");
    require(!std::ifstream(args[4], std::ios::binary).good(), "output exists");
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    mp.lazy_mode = LLAMA_LAZY_MODE_ON;
    mp.use_extra_bufts = false;
    mp.load_mtp = false;
    llama_model_ptr model(llama_model_load_from_file(args[1], mp));
    llama_model_ptr draft(llama_model_load_from_file(args[2], mp));
    require(model && draft && llama_model_n_embd(model.get()) == hidden &&
            llama_model_n_embd(draft.get()) == hidden &&
            llama_model_n_layer(model.get()) == 40 && llama_model_n_layer(draft.get()) == 5 &&
            llama_vocab_n_tokens(llama_model_get_vocab(model.get())) == 248320 &&
            llama_vocab_n_tokens(llama_model_get_vocab(draft.get())) == 248320 &&
            llama_model_dflash_variant(draft.get()) == LLAMA_DFLASH_VARIANT_DFLASH2 &&
            llama_model_dflash_selector_top_k(draft.get()) == k, "incompatible pair");
    char value[32]{};
    require((llama_model_meta_val_str(draft.get(), "mca.draft.recall", value, sizeof(value)) >= 0) == wide,
            "recall model and collection mode differ");
    const auto metadata = [&](llama_model *m, const char *name, const char *expected) {
        require(llama_model_meta_val_str(m, name, value, sizeof(value)) > 0 && value == std::string(expected),
                name);
    };
    metadata(model.get(), "general.architecture", "qwen4exp");
    metadata(model.get(), "qwen4exp.expert_count", "256");
    metadata(model.get(), "qwen4exp.expert_used_count", "8");
    metadata(draft.get(), "dflash.selector_rank", s128 ? "128" : "256");
    metadata(draft.get(), "dflash.block_size", "8");
    auto cp = llama_context_default_params();
    cp.n_ctx = 16384;
    cp.n_batch = 512;
    cp.n_ubatch = 32;
    cp.n_threads = cp.n_threads_batch = 6;
    cp.n_seq_max = 1;
    cp.n_rs_seq = cp.n_outputs_max = width + 1;
    cp.type_k = cp.type_v = GGML_TYPE_F16;
    llama_context_ptr ctx(llama_init_from_model(model.get(), cp));
    require(bool(ctx), "target context failed");
    cp.ctx_other = ctx.get();
    cp.n_rs_seq = 0;
    DraftState state;
    DraftBackboneTap features;
    if (backbone) {
        features.open(std::string(args[4]) + ".features", draft.get());
        cp.cb_eval = DraftBackboneTap::observe;
        cp.cb_eval_user_data = &features;
    }
    if (tap) {
        cp.cb_eval = DraftState::observe;
        cp.cb_eval_user_data = &state;
    }
    llama_context_ptr aux(llama_init_from_model(draft.get(), cp));
    require(bool(aux), "draft context failed");
    std::ofstream out(args[4], std::ios::binary);
    require(out.good(), "output open failed");
    out.write(renewal ? "MCABON01" : s128 ? "MCADF2V6" : tap ? "MCADF2V5" : wide ? "MCADF2V4" :
              rejection ? "MCADF2V3" : code ? "MCADF2V2" : "MCADF2V1", 8);
    std::string line;
    for (int i = 0; i < to; ++i) {
        require(bool(std::getline(tasks, line)) && !line.empty() && line.size() <= 4096 &&
                line.find("<|") == std::string::npos, "missing or invalid synthetic prompt");
        if (i >= from) collect(model.get(), ctx.get(), aux.get(), i,
                rejection ? conversation(line) : line, limit, out, code, width, rejection, wide, tap ? &state : nullptr,
                backbone ? &features : nullptr, renewal);
    }
    if (backbone) features.close();
    out.close();
    require(out.good(), "output close failed");
}
} // namespace

int main(int argc, char **argv) {
    const std::string mode = argc == 9 ? argv[8] : "";
    if (argc < 8 || argc > 9 || (argc == 9 && mode != "--code" &&
            mode != "--rejection-3" && mode != "--rejection-5" && mode != "--recall-5" &&
            mode != "--hidden-5" && mode != "--s128-5" && mode != "--backbone-5" && mode != "--renewal-5")) {
        std::cerr << "usage: mca_draft_teacher TARGET DRAFT TASKS OUTPUT LIMIT START END_EXCLUSIVE "
                     "[--code|--rejection-3|--rejection-5|--recall-5|--hidden-5|--s128-5|--backbone-5|--renewal-5]\n";
        return 2;
    }
    llama_backend_init();
    int status = 0;
    try {
        run(argv, std::stoi(argv[5]), std::stoi(argv[6]), std::stoi(argv[7]), mode);
    } catch (const std::exception &e) {
        std::cerr << e.what() << std::endl;
        status = 1;
    }
    llama_backend_free();
    return status;
}
