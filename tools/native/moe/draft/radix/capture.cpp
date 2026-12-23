// Reuse exactly the audited teacher's feature writer and support representation.
#define main mca_original_teacher_entry
#include "../v4/attn_mix_teacher.cpp"
#undef main

namespace {
void generate(const char * target, const char * prompts, const char * output, int limit) {
    need(limit >= 0 && limit <= 8192, "bad generation length");
    std::ifstream in(prompts, std::ios::binary);
    std::string prefix_name = std::string(output) + ".prefix";
    need(in.good() && !std::ifstream(output).good() && !std::ifstream(prefix_name).good(), "paths");
    int32_t count;
    in.read(reinterpret_cast<char *>(&count), 4);
    need(in.good() && count > 0 && count <= 256, "count");
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    mp.lazy_mode = LLAMA_LAZY_MODE_ON;
    mp.use_extra_bufts = false;
    mp.load_mtp = false;
    llama_model_ptr model(llama_model_load_from_file(target, mp));
    need(bool(model), "model");
    auto * vocab = llama_model_get_vocab(model.get());
    need(llama_model_n_layer(model.get()) == 40 && llama_vocab_n_tokens(vocab) == 248320, "target");
    auto cp = llama_context_default_params();
    cp.n_ctx = 16384;
    cp.n_batch = 512;
    cp.n_ubatch = 32;
    cp.n_seq_max = 1;
    cp.n_threads = cp.n_threads_batch = 6;
    cp.no_perf = true;
    llama_context_ptr ctx(llama_init_from_model(model.get(), cp));
    need(bool(ctx), "context");
    llama_set_layer_inp_attn_mix(ctx.get(), true);
    for (int layer : L) llama_set_embeddings_layer_inp(ctx.get(), layer, true);
    std::ofstream out(output, std::ios::binary);
    std::ofstream prefix(prefix_name, std::ios::binary);
    Header header{{'M','C','A','V','3','P','0','2'}, 5, D, K, 248320};
    out.write(reinterpret_cast<char *>(&header), sizeof(header));
    prefix.write("MCA-RP01", 8);
    prefix.write(reinterpret_cast<char *>(&count), 4);
    int total = 0;
    for (int task = 0; task < count; ++task) {
        int32_t size;
        in.read(reinterpret_cast<char *>(&size), 4);
        need(in.good() && size > 0 && size <= 8192, "question size");
        std::string text(size, '\0');
        in.read(text.data(), size);
        need(in.good() && text.find("<|") == std::string::npos, "question");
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
        auto history = common_tokenize(ctx.get(),
            "<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n" +
            text + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", true, true);
        int32_t n = int32_t(history.size());
        need(n > 1 && n <= 512, "prompt length");
        common_batch batch(ctx.get());
        for (int i = 0; i < n; ++i) batch.add(history[i], i, 0, i + 1 == n);
        need(llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "prefill");
        prefix.write(reinterpret_cast<char *>(&n), 4);
        // Last prompt row is a witness, not an extra training input.
        for (int i = 0; i < n; ++i) {
            for (int layer : L) {
                const float * data = llama_get_embeddings_layer_inp(ctx.get(), layer);
                need(data != nullptr, "missing prompt features");
                prefix.write(reinterpret_cast<const char *>(data + size_t(i) * D), D * sizeof(float));
            }
        }
        prefix.flush();
        need(prefix.good(), "prefix write");
        int step = 0;
        bool eog = false;
        while (step < limit) {
            auto next = common_sampler_sample(sampler.get(), ctx.get(), -1);
            common_sampler_accept(sampler.get(), next, true);
            save(out, ctx.get(), task, step, next, common_sampler_get_candidates(sampler.get(), true),
                 step == 0 ? n - 1 : 0);
            ++total;
            ++step;
            eog = llama_vocab_is_eog(vocab, next);
            if (eog || step >= limit) break;
            batch.clear();
            batch.add(next, n + step - 1, 0, true);
            need(llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "decode");
        }
        std::cout << "task=" << task << " rows=" << step << " eog=" << eog << " total=" << total << std::endl;
        out.flush();
        need(out.good(), "trace write");
    }
    out.close();
    prefix.close();
    need(in.peek() == EOF && out.good() && prefix.good(), "unexpected trailing data or failed close");
}
}

int main(int argc, char ** argv) {
    if (argc != 5) return 2;
    llama_backend_init();
    int result = 0;
    try {
        generate(argv[1], argv[2], argv[3], std::stoi(argv[4]));
    } catch (const std::exception & error) {
        std::cerr << error.what() << std::endl;
        result = 1;
    }
    llama_backend_free();
    return result;
}
