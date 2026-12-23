// Qwen4 MTP state feedback experiment. The proposal distribution and
// verifier use the same native samplers as the frozen MCA host comparison.
#include "state_adapter.hpp"
#include "common.h"
#include "llama.h"
#include "llama-cpp.h"
#include "sampling.h"
#include <chrono>
#include <csignal>
#include <iomanip>
#include <iostream>
#include <numeric>

namespace {
using mca::lab::StateAdapter;
using mca::lab::require_state;
using Clock = std::chrono::steady_clock;
using Support = std::vector<llama_token_data>;
using Proposals = std::vector<Support>;
constexpr int dim = StateAdapter::dim;
constexpr int width = 5;
constexpr uint32_t seed = 42;
volatile std::sig_atomic_t cancelled = 0;
void stop(int) { cancelled = 1; }
bool aborted(void *) { return cancelled != 0; }
void check() { require_state(!cancelled, "cancelled"); }
double seconds(Clock::time_point start) {
    return std::chrono::duration<double>(Clock::now() - start).count();
}

void adapter_check(const char *file, const char *input, const char *output) {
    StateAdapter model(file);
    std::ifstream source(input, std::ios::binary);
    require_state(source && !std::ifstream(output, std::ios::binary), "adapter check paths");
    std::ofstream out(output, std::ios::binary);
    std::vector<float> x(dim*2), y(dim);
    int count = 0;
    while (source.peek() != EOF) {
        require_state(++count <= 128 && source.read(reinterpret_cast<char *>(x.data()), dim*8), "fixture");
        model.apply(x.data(), x.data()+dim, y.data());
        out.write(reinterpret_cast<char *>(y.data()), dim*4);
    }
    out.close();
    require_state(count && out.good() && !source.bad(), "adapter parity output");
}

struct Stats {
    int task, limit, prompt;
    int rounds = 0, accepted = 0, drafted = 0, full = 0, partial = 0, rollbacks = 0;
    int hist[width+1] = {};
    bool eog = false;
    double ttft = 0, decode = 0, total = 0, propose = 0, verify = 0, sync = 0, sample = 0;
    llama_tokens output;

    void record(int w, int kept) {
        ++rounds;
        ++hist[kept];
        accepted += kept;
        drafted += w;
        full += kept == w && w > 0;
        partial += w < width;
        rollbacks += kept < w;
    }

    void write(std::ostream &out, const std::string &kind) const {
        require_state(int(output.size()) == 1+rounds+accepted-int(eog) &&
                      (eog || int(output.size()) == limit), "token accounting");
        out << std::setprecision(10) << "{\"task\":" << task << ",\"kind\":\"" << kind
            << "\",\"seed\":" << seed << ",\"limit\":" << limit << ",\"width\":" << width
            << ",\"prompt\":" << prompt << ",\"generated\":" << output.size()
            << ",\"rounds\":" << rounds << ",\"accepted\":" << accepted << ",\"drafted\":" << drafted
            << ",\"eog\":" << int(eog) << ",\"partial\":" << partial << ",\"full\":" << full
            << ",\"rollback\":" << rollbacks << ",\"ttft\":" << ttft << ",\"decode\":" << decode
            << ",\"total\":" << total << ",\"propose\":" << propose << ",\"target\":" << verify
            << ",\"injection\":" << sync << ",\"sampling_and_rollback\":" << sample << ",\"hist\":[";
        for (int i = 0; i <= width; ++i) out << (i ? "," : "") << hist[i];
        out << "],\"tokens\":[";
        for (size_t i = 0; i < output.size(); ++i) out << (i ? "," : "") << output[i];
        out << "]}" << std::endl;
        require_state(out.good(), "result write");
        std::cout << "task=" << task << " rounds=" << rounds << " accepted=" << accepted
                  << " emitted=" << output.size() << " total_s=" << total << std::endl;
    }
};

common_params_sampling settings(bool draft) {
    common_params_sampling p;
    p.seed = draft ? seed ^ 0x85ebca6bu : seed;
    p.temp = .6f;
    p.top_k = draft ? 10 : 20;
    if (draft) {
        p.samplers = { COMMON_SAMPLER_TYPE_TOP_K, COMMON_SAMPLER_TYPE_TEMPERATURE };
    } else {
        p.top_p = .9f;
        p.min_p = 0.f;
        p.penalty_repeat = 1.05f;
        p.penalty_last_n = 64;
    }
    return p;
}

struct Experiment {
    StateAdapter adapter;
    llama_model_ptr model;
    llama_context_ptr verifier, mtp;
    std::vector<float> pending;
    common_sampler_ptr sampler, proposal;

    Experiment(const char *target, const char *file) : adapter(file), pending(dim) {
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.lazy_mode = LLAMA_LAZY_MODE_ON;
        mp.use_extra_bufts = false;
        mp.load_mtp = true;
        model.reset(llama_model_load_from_file(target, mp));
        require_state(model && llama_model_n_layer(model.get()) == 40 &&
                      llama_model_n_embd_out(model.get()) == dim &&
                      llama_vocab_n_tokens(llama_model_get_vocab(model.get())) == 248320 &&
                      llama_model_n_layer_nextn(model.get()) == 1, "full Qwen4 with MTP required");
        auto cp = llama_context_default_params();
        cp.n_ctx = 16384;
        cp.n_batch = 512;
        cp.n_ubatch = 32;
        cp.n_seq_max = 1;
        cp.n_threads = cp.n_threads_batch = 6;
        cp.no_perf = true;
        cp.type_k = cp.type_v = GGML_TYPE_F16;
        cp.n_rs_seq = cp.n_outputs_max = width + 1;
        verifier.reset(llama_init_from_model(model.get(), cp));
        require_state(verifier && llama_n_rs_seq(verifier.get()) >= width, "target rollback capacity");
        cp.ctx_type = LLAMA_CONTEXT_TYPE_MTP;
        cp.ctx_other = verifier.get();
        cp.n_rs_seq = 0;
        mtp.reset(llama_init_from_model(model.get(), cp));
        require_state(bool(mtp), "MTP context");
        for (auto *ctx : {verifier.get(), mtp.get()}) llama_set_abort_callback(ctx, aborted, nullptr);
        llama_set_embeddings_nextn(verifier.get(), true, false);
        llama_set_embeddings_nextn(mtp.get(), true, true);
    }

    void reset() {
        std::fill(pending.begin(), pending.end(), 0.f);
        for (auto *ctx : {verifier.get(), mtp.get()}) llama_memory_clear(llama_get_memory(ctx), false);
        auto p = settings(false), q = settings(true);
        sampler.reset(common_sampler_init(model.get(), p));
        proposal.reset(common_sampler_init(model.get(), q));
        require_state(sampler && proposal, "samplers");
    }

    // Sync only committed rows. Incoming tokens use their verified predecessor
    // residual. Row zero reads the committed tail from the preceding batch.
    void commit(const common_batch &batch, int kept) {
        const auto *actual = llama_get_embeddings_nextn(verifier.get());
        require_state(actual && kept > 0 && kept <= int(batch.tokens.size()), "invalid commit");
        common_batch update(mtp.get());
        for (int i = 0; i < kept; ++i) {
            const auto &t = batch.tokens[i];
            const int row = update.add(t.id, t.pos[0], 0, false);
            auto *src = i == 0 ? pending.data() : actual + (i-1)*dim;
            require_state(update.set_embd_state(row, {src, 1, dim}), "commit input");
        }
        require_state(!llama_process(mtp.get(), LLAMA_PROCESS_TYPE_DECODE, update.get()), "MTP commit");
        std::copy_n(actual + (kept-1)*dim, dim, pending.data());
    }

    void prefill(const llama_tokens &history, common_batch &batch) {
        for (int i = 0; i < int(history.size()); ++i) {
            check();
            const bool last = i+1 == int(history.size());
            batch.add(history[i], i, 0, last);
            if (batch.size() == 32 || last) {
                require_state(!llama_process(verifier.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()), "prefill");
                commit(batch, batch.size());
                batch.clear();
            }
        }
    }

    void propose(int w, int pos, llama_token anchor, llama_tokens &ids, Proposals &q) {
        common_batch batch(mtp.get());
        std::vector<float> previous(pending), next(dim);
        for (int k = 0; k < w; ++k) {
            check();
            batch.clear();
            const int row = batch.add(k == 0 ? anchor : ids.back(), pos+k, 0, true);
            require_state(batch.set_embd_state(row, {previous.data(), 1, dim}), "draft input");
            require_state(!llama_process(mtp.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()), "MTP proposal");
            const auto id = common_sampler_sample(proposal.get(), mtp.get(), 0, true);
            const auto *dist = common_sampler_get_candidates(proposal.get(), true);
            require_state(dist && dist->size > 0 && dist->size <= 10, "draft support");
            q.emplace_back(dist->data, dist->data + dist->size);
            double mass = 0;
            bool sampled = false;
            for (size_t j = 0; j < q.back().size(); ++j) {
                const auto &item = q.back()[j];
                require_state(item.id >= 0 && item.id < 248320 && item.p >= 0 && item.p <= 1, "draft value");
                for (size_t l = 0; l < j; ++l) require_state(item.id != q.back()[l].id, "duplicate ID");
                sampled |= item.id == id && item.p > 0;
                mass += item.p;
            }
            require_state(std::abs(mass - 1.) < 1e-5 && sampled, "bad draft probabilities");
            ids.push_back(id);
            common_sampler_accept(proposal.get(), id, true);
            if (k+1 < w) {
                adapter.apply(llama_get_embeddings_nextn_ith(mtp.get(), 0), previous.data(), next.data());
                previous.swap(next);
            }
        }
        require_state(llama_memory_seq_rm(llama_get_memory(mtp.get()), 0, pos, -1), "draft rewind");
    }

    Stats run(int task, const std::string &text, int limit, int cancel_after) {
        const auto start = Clock::now();
        reset();
        const auto *vocab = llama_model_get_vocab(model.get());
        const auto prompt = "<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n" +
            text + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        auto history = common_tokenize(verifier.get(), prompt, true, true);
        Stats s{task, limit, int(history.size())};
        require_state(s.prompt > 1 && s.prompt + limit + width < 16384, "context");
        common_batch batch(verifier.get());
        prefill(history, batch);
        auto anchor = common_sampler_sample(sampler.get(), verifier.get(), -1);
        common_sampler_accept(sampler.get(), anchor, true);
        const auto first = Clock::now();
        s.ttft = seconds(start);
        s.eog = llama_vocab_is_eog(vocab, anchor);
        if (!s.eog) s.output.push_back(anchor);
        while (!s.eog && int(s.output.size()) < limit) {
            if (cancel_after >= 0 && s.rounds == cancel_after) cancelled = 1;
            check();
            const int w = std::min(width, limit - int(s.output.size()) - 1);
            const int pos = s.prompt + int(s.output.size()) - 1;
            llama_tokens draft;
            Proposals q;
            auto phase = Clock::now();
            if (w) propose(w, pos, anchor, draft, q);
            s.propose += seconds(phase);
            check();
            phase = Clock::now();
            batch.clear();
            batch.add(anchor, pos, 0, true);
            for (int i = 0; i < w; ++i) batch.add(draft[i], pos + i + 1, 0, true);
            require_state(!llama_process(verifier.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()), "verify");
            llama_synchronize(verifier.get());
            s.verify += seconds(phase);
            phase = Clock::now();
            std::vector<int> idx(w+1);
            std::iota(idx.begin(), idx.end(), 0);
            const auto result = common_sampler_sample_and_accept_n_rejection(sampler.get(), verifier.get(), idx, draft, q);
            require_state(!result.empty() && int(result.size()) <= w+1, "verification result");
            const auto end = std::find_if(result.begin(), result.end(), [&](auto id){return llama_vocab_is_eog(vocab, id);});
            s.eog = end != result.end();
            const int kept = std::min(int(end - result.begin()), int(result.size())-1);
            for (int j = 0; j < kept; ++j) require_state(draft[j] == result[j], "prefix mismatch");
            s.output.insert(s.output.end(), result.begin(), end);
            anchor = result[kept];
            s.record(w, kept);
            const int next_pos = pos + kept + 1;
            require_state(llama_memory_seq_rm(llama_get_memory(verifier.get()), 0, next_pos, -1), "target rollback");
            s.sample += seconds(phase);
            check();
            phase = Clock::now();
            commit(batch, kept+1);
            for (auto *ctx : {verifier.get(), mtp.get()}) {
                require_state(llama_memory_seq_pos_max(llama_get_memory(ctx), 0) == next_pos-1, "cache drift");
            }
            s.sync += seconds(phase);
        }
        s.decode = seconds(first);
        s.total = seconds(start);
        return s;
    }
};

void run(char **argv) {
    const std::string kind = argv[1];
    const int limit = std::stoi(argv[7]), from = std::stoi(argv[9]), to = std::stoi(argv[10]);
    const int cancel = std::stoi(argv[11]);
    require_state((kind == "state" || kind == "mtp") && (kind == "mtp") == (std::string(argv[3]) == "-") &&
                  std::stoi(argv[6]) == width && std::stoul(argv[8]) == seed &&
                  limit >= 2 && limit <= 8192 && cancel >= -1, "configuration");
    std::ifstream in(argv[4], std::ios::binary);
    require_state(in && !std::ifstream(argv[5], std::ios::binary), "fixture or output");
    int32_t n;
    require_state(in.read(reinterpret_cast<char *>(&n), 4) && n > 0 && n <= 4096 &&
                  from >= 0 && from < to && to <= n, "task range");
    std::vector<std::string> prompts;
    for (int i = 0; i < n; ++i) {
        int32_t size;
        require_state(in.read(reinterpret_cast<char *>(&size), 4) && size > 0 && size <= 8192, "prompt length");
        std::string text(size, '\0');
        require_state(in.read(text.data(), size) && text.find("<|") == std::string::npos, "prompt input");
        prompts.push_back(text);
    }
    require_state(in.peek() == EOF, "fixture tail");
    Experiment experiment(argv[2], argv[3]);
    std::ofstream out(argv[5], std::ios::binary);
    require_state(out.good(), "cannot create result");
    for (int i = from; i < to; ++i) experiment.run(i, prompts[i], limit, cancel).write(out, kind);
    out.close();
    require_state(out.good(), "result close");
}
} // namespace

int main(int argc, char **argv) {
    if (argc == 5 && std::string(argv[1]) == "check") {
        try { adapter_check(argv[2], argv[3], argv[4]); return 0; }
        catch (const std::exception &e) { std::cerr << e.what() << std::endl; return 1; }
    }
    if (argc != 12) return 2;
    std::signal(SIGINT, stop);
    llama_backend_init();
    int status = 0;
    try { run(argv); }
    catch (const std::exception &e) {
        std::cerr << e.what() << std::endl;
        status = cancelled ? 130 : 1;
    }
    llama_backend_free();
    return status;
}
