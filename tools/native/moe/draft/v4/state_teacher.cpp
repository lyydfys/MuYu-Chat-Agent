// Pair Qwen4's built-in one-step prediction with the verified residual.
// An explicit one-token shift prevents the current target state being used
// to predict itself. No external draft, selector or proposal logs are read.
#include "common.h"
#include "llama.h"
#include "llama-cpp.h"
#include "ggml.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
constexpr int dim = 8192;

void need(bool ok, const char *msg) {
    if (!ok) throw std::runtime_error(msg);
}

int32_t count(std::istream &in, int limit) {
    int32_t n = -1;
    need(bool(in.read(reinterpret_cast<char *>(&n), 4)) && n > 0 && n <= limit, "invalid count");
    return n;
}

void u32(std::ostream &out, int32_t x) {
    need(bool(out.write(reinterpret_cast<const char *>(&x), 4)), "write error");
}

void save(std::ostream &out, const float *x) {
    double rms = 0;
    for (int j = 0; j < dim; ++j) {
        need(std::isfinite(x[j]) && std::abs(x[j]) <= 65504, "invalid residual");
        rms += double(x[j]) * x[j];
    }
    need(rms > 1e-12, "empty residual");
    std::vector<ggml_fp16_t> half(dim);
    ggml_fp32_to_fp16_row(x, half.data(), dim);
    need(bool(out.write(reinterpret_cast<char *>(half.data()), 2 * dim)), "write error");
}

struct Capture {
    llama_model_ptr model;
    llama_context_ptr target, next;
    int width;

    Capture(const char *model_path, int width) : width(width) {
        need(width > 0 && width <= 128, "batch width");
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.lazy_mode = LLAMA_LAZY_MODE_ON;
        mp.use_extra_bufts = false;
        mp.load_mtp = true;
        model.reset(llama_model_load_from_file(model_path, mp));
        need(model && llama_model_n_layer(model.get()) == 40 &&
             llama_model_n_embd_out(model.get()) == dim &&
             llama_vocab_n_tokens(llama_model_get_vocab(model.get())) == 248320 &&
             llama_model_n_layer_nextn(model.get()) == 1, "full Qwen4 MTP head required");
        auto cp = llama_context_default_params();
        cp.n_ctx = 16384;
        cp.n_batch = 512;
        cp.n_ubatch = std::max(width, 32);
        cp.n_seq_max = 1;
        cp.n_threads = cp.n_threads_batch = 6;
        cp.no_perf = true;
        cp.pooling_type = LLAMA_POOLING_TYPE_NONE;
        cp.type_k = cp.type_v = GGML_TYPE_F16;
        target.reset(llama_init_from_model(model.get(), cp));
        need(bool(target), "target context");
        cp.ctx_type = LLAMA_CONTEXT_TYPE_MTP;
        cp.ctx_other = target.get();
        cp.n_rs_seq = 0;
        next.reset(llama_init_from_model(model.get(), cp));
        need(bool(next), "MTP context");
        llama_set_embeddings_nextn(target.get(), true, false);
        llama_set_embeddings_nextn(next.get(), true, false);
    }

    void task(std::istream &in, std::ostream &out, int index) {
        const int bytes = count(in, 8192);
        std::string text(bytes, '\0');
        need(bool(in.read(text.data(), bytes)) && text.find("<|") == std::string::npos, "prompt");
        const int n = count(in, 512);
        std::vector<llama_token> ids(n);
        need(bool(in.read(reinterpret_cast<char *>(ids.data()), n * 4)), "truncated tokens");
        for (auto t : ids) need(t >= 0 && t < 248320, "invalid token");
        const auto prompt = "<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n" +
            text + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        auto seq = common_tokenize(target.get(), prompt, true, true);
        const int start = int(seq.size());
        need(start > 1 && start + n < 16384 && n >= 2, "range");
        seq.insert(seq.end(), ids.begin(), ids.end() - 1);
        llama_memory_clear(llama_get_memory(target.get()), false);
        llama_memory_clear(llama_get_memory(next.get()), false);
        std::vector<float> previous(dim, 0.f);
        common_batch full(target.get()), mtp(next.get());
        u32(out, index);
        u32(out, n - 1);
        for (int pos = 0; pos < int(seq.size()); ) {
            const int size = pos < start ? std::min(32, start - pos)
                                         : std::min(width, int(seq.size()) - pos);
            full.clear();
            mtp.clear();
            for (int i = 0; i < size; ++i) full.add(seq[pos + i], pos + i, 0, i == size - 1);
            need(llama_process(target.get(), LLAMA_PROCESS_TYPE_DECODE, full.get()) == 0, "target batch");
            auto *actual = llama_get_embeddings_nextn(target.get());
            need(actual != nullptr, "no target rows");
            if (pos == start) save(out, previous.data());
            for (int i = 0; i < size; ++i) {
                const auto *predecessor = i == 0 ? previous.data() : actual + size_t(i - 1) * dim;
                const int row = mtp.add(seq[pos + i], pos + i, 0, i == size - 1);
                need(mtp.set_embd_state(row, {predecessor, 1, dim}), "MTP input state");
            }
            need(llama_process(next.get(), LLAMA_PROCESS_TYPE_DECODE, mtp.get()) == 0, "MTP batch");
            auto *predicted = llama_get_embeddings_nextn(next.get());
            need(predicted != nullptr, "no MTP rows");
            if (pos >= start) {
                for (int i = 0; i < size; ++i) {
                    u32(out, seq[pos + i]);
                    save(out, predicted + size_t(i) * dim);
                    save(out, actual + size_t(i) * dim);
                }
            }
            std::copy_n(actual + size_t(size - 1) * dim, dim, previous.data());
            pos += size;
        }
        out.flush();
        need(bool(out), "write failed");
        std::cout << "task=" << index << " transitions=" << n - 1 << std::endl;
    }
};

void run(char **argv) {
    std::ifstream in(argv[2], std::ios::binary);
    need(bool(in) && !std::ifstream(argv[3], std::ios::binary).good(), "missing input or existing output");
    const int tasks = count(in, 4096);
    Capture lab(argv[1], std::stoi(argv[4]));
    std::ofstream out(argv[3], std::ios::binary);
    out.write("MCAHC401", 8);
    u32(out, tasks);
    u32(out, dim);
    u32(out, lab.width);
    for (int i = 0; i < tasks; ++i) lab.task(in, out, i);
    need(in.peek() == EOF, "extra data");
    out.close();
    need(bool(out), "write failed");
}
}

int main(int argc, char **argv) {
    if (argc != 5) return 2;
    llama_backend_init();
    int code = 0;
    try { run(argv); }
    catch (const std::exception &e) {
        std::cerr << e.what() << std::endl;
        code = 1;
    }
    llama_backend_free();
    return code;
}
