// Replay teacher-only continuations in causal blocks and capture the
// unmasked residual before Qwen4's output mixer. No other model is loaded.
#include "llama.h"
#include "llama-cpp.h"
#include "common.h"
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
constexpr int hidden = 2048;
constexpr int channels = 4;
constexpr int ids = 248320;

void require(bool value, const char * message) {
    if (!value) throw std::runtime_error(message);
}

int32_t read_count(std::istream & in, int limit) {
    int32_t value;
    require(bool(in.read(reinterpret_cast<char *>(&value), 4)) && value > 0 && value <= limit,
            "invalid size");
    return value;
}

void write_integer(std::ostream & out, int32_t value) {
    out.write(reinterpret_cast<char *>(&value), 4);
}

void run(const char * model_path, const char * questions, const char * result, int width) {
    std::ifstream in(questions, std::ios::binary);
    require(bool(in) && !std::ifstream(result, std::ios::binary), "input missing or output exists");
    require(width > 0 && width <= 128, "invalid replay batch");
    const auto ntasks = read_count(in, 4096);
    auto mp = llama_model_default_params();
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    mp.lazy_mode = LLAMA_LAZY_MODE_ON;
    mp.use_extra_bufts = false;
    mp.n_gpu_layers = 0;
    mp.load_mtp = false;
    llama_model_ptr model(llama_model_load_from_file(model_path, mp));
    require(model && llama_model_n_layer(model.get()) == 40 &&
            llama_model_n_embd_out(model.get()) == channels * hidden &&
            llama_vocab_n_tokens(llama_model_get_vocab(model.get())) == ids, "not the Qwen4 target");
    auto cp = llama_context_default_params();
    cp.n_ctx = 16384;
    cp.n_batch = 512;
    cp.n_ubatch = std::max(width, 32);
    cp.n_threads = cp.n_threads_batch = 6;
    cp.n_seq_max = 1;
    cp.pooling_type = LLAMA_POOLING_TYPE_NONE;
    cp.no_perf = true;
    llama_context_ptr ctx(llama_init_from_model(model.get(), cp));
    require(bool(ctx), "no context");
    llama_set_embeddings_nextn(ctx.get(), true, false);
    llama_set_embeddings_layer_inp(ctx.get(), 36, true);
    std::ofstream out(result, std::ios::binary);
    require(bool(out), "output open");
    out.write("MCAV4HC1", 8);
    write_integer(out, ntasks);
    write_integer(out, channels * hidden);
    write_integer(out, hidden);
    write_integer(out, width);
    std::vector<ggml_fp16_t> compact(channels * hidden);
    auto save = [&](const float * data, int count) {
        require(data != nullptr, "missing hidden state");
        double norm = 0;
        for (int i = 0; i < count; ++i) norm += double(data[i]) * data[i];
        require(std::isfinite(norm) && norm > 1.e-12, "invalid hidden state");
        ggml_fp32_to_fp16_row(data, compact.data(), count);
        out.write(reinterpret_cast<const char *>(compact.data()), count * sizeof(ggml_fp16_t));
    };
    for (int task = 0; task < ntasks; ++task) {
        const auto size = read_count(in, 8192);
        std::string text(size, '\0');
        require(bool(in.read(text.data(), size)) && text.find("<|") == std::string::npos, "bad question");
        const int length = read_count(in, 8192);
        std::vector<llama_token> chosen(length);
        require(bool(in.read(reinterpret_cast<char *>(chosen.data()), length * 4)), "truncated continuation");
        for (auto id : chosen) require(id >= 0 && id < ids, "invalid token ID");
        std::string prompt = "<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n" +
            text + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        auto sequence = common_tokenize(ctx.get(), prompt, true, true);
        const int first = int(sequence.size()) - 1;
        require(first > 0 && first + length < 16384, "invalid context");
        // The final question token produces row zero. The last generated token
        // is intentionally never decoded, as no next label would exist.
        sequence.insert(sequence.end(), chosen.begin(), chosen.end() - 1);
        llama_memory_clear(llama_get_memory(ctx.get()), false);
        common_batch batch(ctx.get());
        write_integer(out, task);
        write_integer(out, length);
        int position = 0;
        while (position < int(sequence.size())) {
            const int count = position < first ? std::min(32, first - position)
                                               : std::min(width, int(sequence.size()) - position);
            batch.clear();
            for (int i = 0; i < count; ++i) batch.add(sequence[position+i], position+i, 0, i+1 == count);
            require(llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "target replay failed");
            if (position >= first) {
                llama_synchronize(ctx.get());
                const auto * rows = llama_get_embeddings_nextn(ctx.get());
                const auto * earlier = llama_get_embeddings_layer_inp(ctx.get(), 36);
                require(rows && earlier, "target hidden extraction failed");
                for (int i = 0; i < count; ++i) {
                    write_integer(out, chosen[position - first + i]);
                    save(earlier + i * hidden, hidden);
                    save(rows + i * channels * hidden, channels * hidden);
                }
            }
            position += count;
        }
        out.flush();
        require(bool(out), "late state write failed");
        std::cout << "task=" << task << " rows=" << length << std::endl;
    }
    require(in.peek() == EOF, "trailing input");
    out.close();
    require(bool(out), "late state close failed");
}
}

int main(int argc, char ** argv) {
    if (argc != 5) return 2;
    llama_backend_init();
    int result = 0;
    try {
        run(argv[1], argv[2], argv[3], std::stoi(argv[4]));
    } catch (const std::exception & e) {
        std::cerr << e.what() << std::endl;
        result = 1;
    }
    llama_backend_free();
    return result;
}
