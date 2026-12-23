#include "t1.hpp"
#include "llama.h"

#include <cstdio>
#include <stdexcept>
#include <string>

static void require(bool ok, const char *message) {
    if (!ok) throw std::runtime_error(message);
}

// Only inspect metadata on sparse fixtures. Never read their absent tensor data.
static void inspect(const char *name) {
    const mcaq::t1::Mount mount(name);
    require(mount.active, "not a T1 volume");
    ggml_context *ctx = nullptr;
    std::unique_ptr<gguf_context, decltype(&gguf_free)> info(
        mount.open({true, &ctx}, true, false), gguf_free);
    std::unique_ptr<ggml_context, decltype(&ggml_free)> tensors(ctx, ggml_free);
    require(info && tensors, "invalid embedded metadata");
    mount.bind(info.get(), ctx);
    size_t n = 0;
    for (auto *t = ggml_get_first_tensor(ctx); t; t = ggml_get_next_tensor(ctx, t))
        n += mcaq::t1::packed(t);
    require(n == 120, "incorrect tag count");
    auto params = llama_model_default_params();
    params.vocab_only = true;
    params.load_mode = LLAMA_LOAD_MODE_MMAP;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(name, params), llama_model_free);
    require(bool(model), "llama rejected volume pair");
    const auto tokens = llama_vocab_n_tokens(llama_model_get_vocab(model.get()));
    require(tokens > 200000, "truncated vocabulary");
    std::printf("PASS T1 metadata tensors=911 tagged=%zu vocab=%d\n", n, int(tokens));
}

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    try {
        inspect(argv[1]);
        return 0;
    } catch (const std::exception &ex) {
        std::fprintf(stderr, "rejected: %s\n", ex.what());
        return 1;
    }
}
