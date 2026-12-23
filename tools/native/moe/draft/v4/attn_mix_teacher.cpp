// Offline on-policy Qwen4 teacher for the MCA V4 attn_mix ablation.
// This executable loads only the complete Qwen4 target and writes the same
// trace format as scratch_teacher.cpp. The captured layer inputs are the
// attention-mixed stream immediately before each target attention block.
#include "common.h"
#include "llama.h"
#include "llama-cpp.h"
#include "src/llama-ext.h"
#include "sampling.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
constexpr int D = 2048, K = 20, L[5] = { 20, 24, 28, 32, 36 };
struct Header { char magic[8]; int32_t layers, hidden, support, vocab; };
struct Row { int32_t task, step, chosen, count; };
static_assert(sizeof(Header) == 24 && sizeof(Row) == 16);

void need(bool value, const char * message) {
    if (!value) throw std::runtime_error(message);
}

void save(std::ofstream & out, llama_context * ctx, int task, int step,
          llama_token chosen, const llama_token_data_array * distribution, int row) {
    need(row >= 0 && uint32_t(row) < llama_n_batch(ctx), "feature row outside batch");
    need(distribution->size > 0 && distribution->size <= K, "support");
    Row record{task, step, chosen, int32_t(distribution->size)};
    out.write(reinterpret_cast<char *>(&record), sizeof(record));
    for (size_t i = 0; i < distribution->size; ++i) {
        out.write(reinterpret_cast<const char *>(&distribution->data[i].id), 4);
        out.write(reinterpret_cast<const char *>(&distribution->data[i].p), 4);
    }
    for (int layer : L) {
        float * layer_input = llama_get_embeddings_layer_inp(ctx, layer);
        need(layer_input != nullptr, "missing attn_mix target feature");
        const float * features = layer_input + size_t(row) * D;
        double norm = 0.0;
        for (int i = 0; i < D; ++i) norm += double(features[i]) * features[i];
        need(std::isfinite(norm) && norm > 1.e-12, "empty or nonfinite attn_mix feature");
        out.write(reinterpret_cast<const char *>(features), D * sizeof(float));
    }
    need(out.good(), "trace write");
}

void run(const char * target, const char * prompts, const char * output,
         int cap, int from, int to, int max_new) {
    std::ifstream in(prompts, std::ios::binary);
    need(in.good() && cap >= 32 && cap <= 512 && from >= 0 && from < to &&
         to <= 4096 && max_new >= cap && max_new <= 512, "range");
    need(!std::ifstream(output, std::ios::binary).good(), "output exists");
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
    model_params.lazy_mode = LLAMA_LAZY_MODE_ON;
    model_params.use_extra_bufts = false;
    model_params.load_mtp = false;
    llama_model_ptr model(llama_model_load_from_file(target, model_params));
    need(bool(model), "model");
    auto * vocab = llama_model_get_vocab(model.get());
    need(llama_model_n_layer(model.get()) == 40 && llama_vocab_n_tokens(vocab) == 248320,
         "wrong target");
    auto context_params = llama_context_default_params();
    context_params.n_ctx = 16384;
    context_params.n_batch = 512;
    context_params.n_ubatch = 32;
    context_params.n_seq_max = 1;
    context_params.n_threads = context_params.n_threads_batch = 6;
    context_params.no_perf = true;
    llama_context_ptr ctx(llama_init_from_model(model.get(), context_params));
    need(bool(ctx), "context");
    // This is the defining V4 feature switch. Captures remain target-only.
    llama_set_layer_inp_attn_mix(ctx.get(), true);
    std::cerr << "MCA_V4_FEATURES=attn_mix" << std::endl;
    for (uint32_t layer : L) llama_set_embeddings_layer_inp(ctx.get(), layer, true);

    std::ofstream out(output, std::ios::binary);
    need(out.good(), "create output");
    Header header{{'M','C','A','V','3','P','0','2'}, 5, D, K, 248320};
    out.write(reinterpret_cast<char *>(&header), sizeof(header));
    int32_t count = 0;
    in.read(reinterpret_cast<char *>(&count), 4);
    need(in.good() && count == to, "prompt count");
    int64_t total = 0;
    for (int task = 0; task < to; ++task) {
        int32_t size = 0;
        in.read(reinterpret_cast<char *>(&size), 4);
        need(in.good() && size > 0 && size <= 8192, "prompt size");
        std::string text(size, '\0');
        in.read(text.data(), size);
        need(in.good() && text.find("<|") == std::string::npos, "prompt data");
        if (task < from) continue;
        llama_memory_clear(llama_get_memory(ctx.get()), false);
        common_params_sampling sampling;
        sampling.seed = 42;
        sampling.temp = .6f;
        sampling.top_k = 20;
        sampling.top_p = .9f;
        sampling.min_p = 0.f;
        sampling.penalty_repeat = 1.05f;
        sampling.penalty_last_n = 64;
        common_sampler_ptr sampler(common_sampler_init(model.get(), sampling));
        need(bool(sampler), "sampler");
        const std::string prompt =
            "<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n" +
            text + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        auto history = common_tokenize(ctx.get(), prompt, true, true);
        need(history.size() > 1 && history.size() <= llama_n_batch(ctx.get()) &&
             history.size() + max_new + 2 < 16384, "context");
        common_batch batch(ctx.get());
        for (int i = 0; i < int(history.size()); ++i)
            batch.add(history[i], i, 0, i + 1 == int(history.size()));
        need(llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "prefill");
        llama_token next = common_sampler_sample(sampler.get(), ctx.get(), -1);
        common_sampler_accept(sampler.get(), next, true);
        int step = 0;
        while (step < cap && step < max_new) {
            auto * distribution = common_sampler_get_candidates(sampler.get(), true);
            const int rows = step == 0 ? int(history.size()) : 1;
            save(out, ctx.get(), task, step, next, distribution, rows - 1);
            ++step;
            ++total;
            if (llama_vocab_is_eog(vocab, next) || step == cap) break;
            batch.clear();
            batch.add(next, int(history.size()), 0, true);
            need(llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "decode");
            history.push_back(next);
            next = common_sampler_sample(sampler.get(), ctx.get(), -1);
            common_sampler_accept(sampler.get(), next, true);
        }
        need(step > 0, "empty continuation");
        std::cout << "task=" << task << " rows=" << step
                  << " eog=" << (llama_vocab_is_eog(vocab, next) ? 1 : 0)
                  << " total=" << total << std::endl;
        out.flush();
        need(out.good(), "flush");
    }
    out.close();
    need(out.good(), "close");
}
}

int main(int argc, char ** argv) {
    if (argc != 8) return 2;
    llama_backend_init();
    int result = 0;
    try {
        run(argv[1], argv[2], argv[3], std::stoi(argv[4]), std::stoi(argv[5]),
            std::stoi(argv[6]), std::stoi(argv[7]));
    } catch (const std::exception & error) {
        std::cerr << error.what() << std::endl;
        result = 1;
    }
    llama_backend_free();
    return result;
}
