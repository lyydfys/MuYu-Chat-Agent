// Offline selector calibration. No application dependencies or access to chat storage.
#include "common.h"
#include "llama.h"
#include "llama-cpp.h"
#include "moe_draft_reranker.hpp"
#include "sampling.h"
#include "speculative.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <iostream>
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
struct Example {
    int32_t task, offset, predecessor;
    int32_t ids[k];
    float logits[k], scores[k], teacher[k], gate[rank];
};
static_assert(sizeof(Example) == 4 * (3 + 4 * k + rank));
void require(bool ok, const char *why) { if (!ok) throw std::runtime_error(why); }

using Reranker = mca::llm::DraftReranker;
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
        if (net.ready() && step < code_width) {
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
void collect(llama_model *model, llama_context *ctx, llama_context *aux, int task,
             const std::string &request, int limit, std::ostream &out, bool code) {
    const int width = code ? code_width : calibration_width;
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
            batch.clear();
        }
    }
    common_speculative_begin(engine.get(), 0, history);
    auto pending = common_sampler_sample(sampler.get(), ctx, -1);
    common_sampler_accept(sampler.get(), pending, true);
    int examples = 0, rounds = 0, accepted = 0;
    while (examples < limit && !llama_vocab_is_eog(vocab, pending)) {
        const int base = int(history.size());
        llama_tokens draft;
        std::vector<std::vector<llama_token_data>> q;
        auto &dp = common_speculative_get_draft_params(engine.get(), 0);
        dp = {true, width, base, pending, &history, &draft, &q, params.temp, params.seed};
        common_speculative_draft(engine.get());
        dp = {};
        require(draft.size() == width && draft.size() == q.size(), "incomplete draft");
        const float *rows = llama_get_embeddings_nextn(aux);
        require(rows != nullptr, "no selector output");
        verify_proposals(net, history, pending, draft, q, rows, params.temp);
        // Injection overwrites this buffer. Keep exactly one block until verification ends.
        std::vector<float> lattice(rows, rows + (width + 1) * hidden);
        require(llama_memory_seq_rm(llama_get_memory(aux), 0, base, -1), "draft rollback failed");
        batch.clear();
        batch.add(pending, base, 0, true);
        for (int i = 0; i < width; ++i) batch.add(draft[i], base + 1 + i, 0, true);
        require(llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "decode failed");
        require(common_speculative_process(engine.get(), batch), "injection failed");
        int i = 0;
        // Teacher forcing with actual target samples. Never train on logits after
        // the first mismatch, since those condition on an uncommitted prefix.
        for (;; ++i) {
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
        if (++rounds % 32 == 0 || examples == limit || rounds == 1) {
            out.flush();
            std::cout << "task=" << task << " rows=" << examples << " rounds=" << rounds
                      << " matched=" << accepted << std::endl;
        }
    }
    require(examples > 0, "no usable labels");
}

void run(char **args, int limit, int from, int to, bool code) {
    const int width = code ? code_width : calibration_width;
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
    const auto metadata = [&](llama_model *m, const char *name, const char *expected) {
        require(llama_model_meta_val_str(m, name, value, sizeof(value)) > 0 && value == std::string(expected),
                name);
    };
    metadata(model.get(), "general.architecture", "qwen4exp");
    metadata(model.get(), "qwen4exp.expert_count", "256");
    metadata(model.get(), "qwen4exp.expert_used_count", "8");
    metadata(draft.get(), "dflash.selector_rank", "256");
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
    llama_context_ptr aux(llama_init_from_model(draft.get(), cp));
    require(bool(aux), "draft context failed");
    std::ofstream out(args[4], std::ios::binary);
    require(out.good(), "output open failed");
    out.write(code ? "MCADF2V2" : "MCADF2V1", 8);
    std::string line;
    for (int i = 0; i < to; ++i) {
        require(bool(std::getline(tasks, line)) && !line.empty() && line.size() <= 4096 &&
                line.find("<|") == std::string::npos, "missing or invalid synthetic prompt");
        if (i >= from) collect(model.get(), ctx.get(), aux.get(), i, line, limit, out, code);
    }
    out.close();
    require(out.good(), "output close failed");
}
} // namespace

int main(int argc, char **argv) {
    if (argc < 8 || argc > 9 || (argc == 9 && std::string(argv[8]) != "--code")) {
        std::cerr << "usage: mca_draft_teacher TARGET DRAFT TASKS OUTPUT ROWS_PER_TASK START END_EXCLUSIVE [--code]\n";
        return 2;
    }
    llama_backend_init();
    int status = 0;
    try {
        run(argv, std::stoi(argv[5]), std::stoi(argv[6]), std::stoi(argv[7]), argc == 9);
    } catch (const std::exception &e) {
        std::cerr << e.what() << std::endl;
        status = 1;
    }
    llama_backend_free();
    return status;
}
