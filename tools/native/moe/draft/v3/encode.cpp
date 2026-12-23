// Offline training front end. Uses only the target tokenizer supplied by the user.
#include "llama.h"
#include "llama-cpp.h"
#include <cstdint>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <vector>

static void encode(const char * model_path, const char * input, const char * output) {
    auto mp = llama_model_default_params();
    mp.vocab_only = true;
    mp.load_mtp = false;
    mp.n_gpu_layers = 0;
    mp.use_extra_bufts = false;
    llama_model_ptr model(llama_model_load_from_file(model_path, mp));
    if (!model) throw std::runtime_error("failed to load tokenizer");
    const auto * vocab = llama_model_get_vocab(model.get());
    std::ifstream in(input, std::ios::binary);
    if (!in || std::ifstream(output, std::ios::binary)) throw std::runtime_error("check input/output");
    std::ofstream out(output, std::ios::binary);
    if (!out) throw std::runtime_error("output open failed");
    out.write("MCAV3IDS",8);
    const int32_t count = llama_vocab_n_tokens(vocab);
    out.write(reinterpret_cast<const char *>(&count),4);
    int records = 0;
    int64_t total = 0;
    while (in.peek() != EOF) {
        int32_t size = 0;
        if (!in.read(reinterpret_cast<char *>(&size),4) || size < 1 || size > 65536)
            throw std::runtime_error("invalid text length");
        std::vector<char> text(size);
        if (!in.read(text.data(),size)) throw std::runtime_error("truncated text");
        std::vector<llama_token> ids(size + 32);
        int32_t n = llama_tokenize(vocab, text.data(), size, ids.data(), int32_t(ids.size()), false, false);
        if (n <= 0 || n > size + 32) throw std::runtime_error("tokenization failed");
        for (auto id : ids) if (id < 0 || id >= count) throw std::runtime_error("invalid ID");
        out.write(reinterpret_cast<const char *>(&n),4);
        out.write(reinterpret_cast<const char *>(ids.data()),4*n);
        if (!out) throw std::runtime_error("write failed");
        ++records;
        total += n;
        if (records % 1000 == 0) std::cout << records << " records, " << total << " tokens" << std::endl;
    }
    out.close();
    if (!out || !records || in.bad()) throw std::runtime_error("incomplete input or output");
    std::cout << "done " << records << " records, " << total << " tokens" << std::endl;
}

int main(int argc,char ** argv) {
    if (argc != 4) return 2;
    llama_backend_init();
    int result = 0;
    try { encode(argv[1],argv[2],argv[3]); }
    catch (const std::exception & e) { std::cerr << e.what() << std::endl; result = 1; }
    llama_backend_free();
    return result;
}
