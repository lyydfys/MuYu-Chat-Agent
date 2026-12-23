// Read the target vocabulary only. Keep prompt IDs identical to the native teacher.
#include "common.h"
#include "llama.h"
#include "llama-cpp.h"
#include "moe_draft_reranker.hpp"
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>

namespace {
void check(bool ok) {
    if (!ok) throw std::runtime_error("invalid tokenizer or feature input");
}

int32_t integer(std::istream & src) {
    int32_t i;
    src.read(reinterpret_cast<char *>(&i), sizeof(i));
    check(src.good());
    return i;
}

void tokenize(std::istream & input, std::ostream & out, const char * model_path) {
    auto mp = llama_model_default_params();
    mp.vocab_only = true;
    mp.load_mtp = false;
    mp.n_gpu_layers = 0;
    llama_model_ptr model(llama_model_load_from_file(model_path, mp));
    check(bool(model));
    auto * vocab = llama_model_get_vocab(model.get());
    check(llama_vocab_n_tokens(vocab) == 248320);
    const int32_t count = integer(input);
    check(count > 0 && count <= 512);
    for (int i = 0; i < count; ++i) {
        int32_t n = integer(input);
        check(n > 0 && n <= 8192);
        std::string question(n, '\0');
        input.read(question.data(), n);
        check(input.good() && question.find("<|") == std::string::npos);
        auto tokens = common_tokenize(vocab, "<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n" +
            question + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", true, true);
        int32_t len = int32_t(tokens.size());
        check(len > 1 && len <= 512);
        out.write(reinterpret_cast<char *>(&len), 4);
        out.write(reinterpret_cast<char *>(tokens.data()), len * 4);
    }
}

void features(std::istream & input, std::ostream & out) {
    using R = mca::llm::DraftReranker;
    const int32_t n = integer(input);
    const int32_t count = integer(input);
    check(n > 0 && n <= 16896 && count > 0 && count <= 8192 * 7);
    std::vector<int32_t> tokens(n);
    input.read(reinterpret_cast<char *>(tokens.data()), n * 4);
    for (int i = 0; i < count; ++i) {
        const int32_t end = integer(input);
        const int32_t step = integer(input);
        check(end > 0 && end <= n && step >= 0 && step < 5);
        R::Scores ids{}, scores{};
        input.read(reinterpret_cast<char *>(ids.data()), ids.size()*4);
        input.read(reinterpret_cast<char *>(scores.data()), scores.size()*4);
        check(input.good());
        for (int j = 0; j < R::candidates; ++j) {
            check(ids[j] >= 0 && ids[j] < 248320 && std::isfinite(scores[j]));
        }
        const int32_t len = std::min(end, R::context);
        const auto x = R::inputs(tokens.data() + end - len, len, ids.data(), scores.data(), step);
        out.write(reinterpret_cast<const char *>(&x), sizeof(x));
    }
}

void parity(std::istream & input, std::ostream & out) {
    using R = mca::llm::DraftReranker;
    R r;
    std::string encoded(R::encoded_bytes, '\0');
    input.read(encoded.data(), encoded.size());
    check(input.good() && r.load(encoded.data(), int(encoded.size())) && r.positions() == 5);
    int count = integer(input);
    check(count > 0 && count <= 1024);
    for (int i = 0; i < count; ++i) {
        int n = integer(input), step = integer(input);
        check(n > step + 1 && n < 8192 && step >= 0 && step < 5);
        std::vector<int32_t> tokens(n);
        R::Scores ids{}, scores{}, output{};
        input.read(reinterpret_cast<char *>(tokens.data()), n * 4);
        input.read(reinterpret_cast<char *>(ids.data()), ids.size()*4);
        input.read(reinterpret_cast<char *>(scores.data()), scores.size()*4);
        check(input.good());
        std::vector<int32_t> prefix(tokens.begin(), tokens.end() - step - 1);
        std::vector<int32_t> draft(tokens.end() - step, tokens.end());
        check(r.apply(prefix, tokens[n-step-1], draft, ids.data(), scores.data(), R::candidates, output));
        out.write(reinterpret_cast<const char *>(output.data()), output.size() * 4);
    }
}
}

int main(int argc, char ** argv) {
    if (argc != 4) return 2;
    llama_backend_init();
    int result = 0;
    try {
        std::ifstream in(argv[2], std::ios::binary);
        check(in.good() && !std::ifstream(argv[3]).good());
        std::ofstream out(argv[3], std::ios::binary);
        check(out.good());
        if (std::string(argv[1]) == "features") features(in, out);
        else if (std::string(argv[1]) == "parity") parity(in, out);
        else tokenize(in, out, argv[1]);
        check(in.peek() == EOF);
        out.close();
        check(out.good());
    } catch (const std::exception & e) {
        std::cerr << e.what() << std::endl;
        result = 1;
    }
    llama_backend_free();
    return result;
}
