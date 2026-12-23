// Offline Qwen4 calibration. Capture each router input before its buffer is reused.
#include "llama.h"
#include "ggml-backend.h"
#include <array>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <memory>
#include <string>
#include <vector>

struct Trace {
    std::ofstream &file;
    std::array<int, 40> rows{};
    bool failed = false;
};

static bool capture(ggml_tensor *t, bool ask, void *arg) {
    int il = -1;
    char extra;
    if (std::sscanf(t->name, "ffn_moe_logits-%d%c", &il, &extra) != 1 || il < 0 || il >= 40)
        return false;
    if (ask) return true;
    auto &trace = *static_cast<Trace *>(arg);
    auto *x = t->src[1];
    int n = t->ne[1];
    if (!x || t->op != GGML_OP_MUL_MAT || n < 1 || n > 512 ||
        x->ne[0] != 2048 || t->ne[0] != 256 || x->ne[1] != n ||
        x->type != GGML_TYPE_F32 || t->type != GGML_TYPE_F32 ||
        !ggml_is_contiguous(x) || !ggml_is_contiguous(t) ||
        ggml_nelements(x) != n * 2048 || ggml_nelements(t) != n * 256) {
        trace.failed = true;
        return false;
    }
    trace.file.write(reinterpret_cast<char *>(&il), 4);
    trace.file.write(reinterpret_cast<char *>(&n), 4);
    for (auto *a : {x, t}) {
        std::vector<float> data(ggml_nelements(a));
        ggml_backend_tensor_get(a, data.data(), 0, ggml_nbytes(a));
        trace.file.write(reinterpret_cast<char *>(data.data()), ggml_nbytes(a));
    }
    trace.rows[il] += n;
    trace.failed = !trace.file;
    return !trace.failed;
}

int main(int argc, char **argv) {
    if (argc != 4 || std::ifstream(argv[3]).good()) return 2;
    std::ifstream input(argv[2], std::ios::binary);
    std::string prompt((std::istreambuf_iterator<char>(input)), {});
    if (prompt.empty() || prompt.size() > 16384) return 3;
    llama_backend_init();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    mp.lazy_mode = LLAMA_LAZY_MODE_ON;
    mp.use_extra_bufts = false;
    mp.load_mtp = false;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(argv[1], mp), llama_model_free);
    if (!model || llama_model_n_layer(model.get()) != 40) return 4;
    std::ofstream file(argv[3], std::ios::binary);
    Trace trace{file};
    auto cp = llama_context_default_params();
    cp.n_ctx = cp.n_batch = 512;
    cp.n_ubatch = 32;
    cp.n_threads = cp.n_threads_batch = 4;
    cp.cb_eval = capture;
    cp.cb_eval_user_data = &trace;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
        llama_init_from_model(model.get(), cp), llama_free);
    if (!ctx || !file) return 5;
    std::vector<llama_token> tokens(512);
    int n = llama_tokenize(llama_model_get_vocab(model.get()), prompt.data(),
                           int(prompt.size()), tokens.data(), 512, true, false);
    if (n < 16 || n > 512) return 6;
    auto batch = llama_batch_get_one(tokens.data(), n);
    std::vector<int8_t> logits(n, 1);
    batch.logits = logits.data();
    if (llama_decode(ctx.get(), batch) || trace.failed) return 7;
    llama_synchronize(ctx.get());
    for (int r : trace.rows) if (r != n) {
        std::cerr << "Incomplete FFN trace " << r << " of " << n << "\n";
        return 8;
    }
    file.flush();
    std::cout << "Captured " << n << " tokens across 40 layers\n";
    return file ? 0 : 9;
}
