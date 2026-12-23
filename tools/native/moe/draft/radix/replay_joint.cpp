// Run the real GGUF graph on a frozen stream of target features. No timing and
// no generation. The caller integrates the selector lattice with stored p(y).
#include "llama-cpp.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
constexpr int hidden = 2048, taps = 5, vocab = 248320, top = 16, values = taps * hidden;
constexpr int columns = top * (top + 1), chunk = 32;
using Feature = std::array<float, values>;

void check(bool value, const char * text) {
    if (!value) throw std::runtime_error(text);
}

void read(std::ifstream & stream, void * ptr, size_t bytes) {
    stream.read(static_cast<char *>(ptr), bytes);
    check(stream.good(), "incomplete record");
}

void expect(std::ifstream & stream, const char * magic) {
    char actual[8];
    read(stream, actual, sizeof(actual));
    check(std::memcmp(magic, actual, 8) == 0, "bad magic");
}

template<class T> T scalar(std::ifstream & stream) {
    T value;
    read(stream, &value, sizeof(value));
    return value;
}

void read_features(std::ifstream & stream, Feature & data) {
    read(stream, data.data(), sizeof(data));
    for (int layer = 0; layer < taps; ++layer) {
        double norm = 0.;
        for (int j = 0; j < hidden; ++j) {
            double x = data[layer * hidden + j];
            norm += x * x;
        }
        check(std::isfinite(norm) && norm > 1e-12, "invalid target feature");
    }
}

struct Engine {
    llama_model_ptr teacher, draft;
    llama_context_ptr target, context;
    llama_batch_ext_ptr batch;

    Engine(const char * main_file, const char * draft_file) {
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.lazy_mode = LLAMA_LAZY_MODE_ON;
        mp.use_extra_bufts = false;
        mp.load_mtp = false;
        teacher.reset(llama_model_load_from_file(main_file, mp));
        check(teacher && llama_model_n_layer(teacher.get()) == 40 &&
                llama_vocab_n_tokens(llama_model_get_vocab(teacher.get())) == vocab, "teacher load");
        auto cp = llama_context_default_params();
        cp.n_ctx = 16384;
        cp.n_seq_max = 1;
        cp.n_batch = cp.n_ubatch = chunk;
        cp.n_threads = cp.n_threads_batch = 6;
        cp.n_outputs_max = 8;
        cp.no_perf = true;
        cp.type_k = cp.type_v = GGML_TYPE_F16;
        target.reset(llama_init_from_model(teacher.get(), cp));
        check(bool(target), "target context");
        draft.reset(llama_model_load_from_file(draft_file, mp));
        check(draft && llama_model_dflash_variant(draft.get()) == LLAMA_DFLASH_VARIANT_DFLASH2 &&
                llama_model_dflash_selector_top_k(draft.get()) == top &&
                llama_model_n_embd(draft.get()) == hidden && llama_model_target_layer_ids_n(draft.get()) == taps &&
                llama_vocab_mask(llama_model_get_vocab(draft.get())) == 248077, "wrong draft metadata");
        for (int i = 0; i < taps; ++i) {
            check(llama_model_target_layer_ids(draft.get())[i] == 20 + i * 4, "wrong target layers");
        }
        cp.ctx_other = target.get();
        context.reset(llama_init_from_model(draft.get(), cp));
        check(bool(context), "draft context");
        llama_set_embeddings_nextn(context.get(), true, false);
        llama_set_causal_attn(context.get(), true);
        batch.reset(llama_batch_ext_init(context.get()));
        check(bool(batch), "draft batch");
    }

    void position(int row, int pos) {
        const llama_pos index[4] = {pos, pos, pos, 0};
        check(row >= 0 && llama_batch_ext_set_pos(batch.get(), row, index) &&
                llama_batch_ext_set_output_logits(batch.get(), row, false), "position");
    }

    void inject(const Feature * rows, int start, int count) {
        for (int offset = 0; offset < count; offset += chunk) {
            llama_batch_ext_clear(batch.get());
            for (int j = offset; j < std::min(count, offset + chunk); ++j) {
                int row = llama_batch_ext_add_embd(batch.get(), 0, {rows[j].data(), 1, values});
                position(row, start + j);
            }
            check(llama_process(context.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "feature injection");
        }
    }

    void probe(int start, int width, int anchor, std::ofstream & out) {
        auto * mem = llama_get_memory(context.get());
        check(llama_memory_seq_pos_max(mem, 0) == start - 1, "prefix drift");
        llama_batch_ext_clear(batch.get());
        for (int j = 0; j <= width; ++j) {
            const int token = j ? 248077 : anchor;
            position(llama_batch_ext_add_token(batch.get(), 0, token), start + j);
        }
        check(llama_process(context.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0, "probe");
        auto * lattice = llama_get_embeddings_nextn(context.get());
        check(lattice != nullptr, "missing proposal lattice");
        for (int j = 1; j <= width; ++j) {
            const float * row = lattice + j * hidden;
            for (int i = 0; i < columns; ++i) {
                check(std::isfinite(row[i]), "nonfinite proposal");
                if (i < top) {
                    check(row[i] >= 0 && row[i] < vocab && row[i] == std::floor(row[i]), "candidate ID");
                    for (int h = 0; h < i; ++h) check(row[h] != row[i], "repeated candidate");
                }
            }
            out.write(reinterpret_cast<const char *>(row), columns * sizeof(float));
        }
        check(out.good(), "lattice write");
        check(llama_memory_seq_rm(mem, 0, start, -1), "draft rollback");
        check(llama_memory_seq_pos_max(mem, 0) == start - 1, "rewind drift");
    }
};

int record(std::ifstream & data, int index, Feature & f) {
    check(scalar<int32_t>(data) == 0 && scalar<int32_t>(data) == index, "row sequence");
    const int token = scalar<int32_t>(data);
    const int k = scalar<int32_t>(data);
    check(0 <= token && token < vocab && 0 < k && k <= 20, "invalid teacher token");
    double total = 0.;
    bool chosen = false;
    for (int j = 0; j < k; ++j) {
        int id = scalar<int32_t>(data);
        float p = scalar<float>(data);
        check(id >= 0 && id < vocab && std::isfinite(p) && p >= 0 && p <= 1, "invalid teacher distribution");
        chosen |= id == token && p > 0;
        total += p;
    }
    check(chosen && std::abs(total - 1.) < 2.e-5, "invalid teacher support");
    read_features(data, f);
    return token;
}

void run(char ** argv) {
    // target.gguf draft.gguf trace.bin rows width stride output.bin
    const int n = std::stoi(argv[4]), width = std::stoi(argv[5]), stride = std::stoi(argv[6]);
    check(n >= 2 && n <= 8192 && width >= 1 && width <= 7 && stride > 0 && stride <= 8192, "geometry");
    std::ifstream prefix(std::string(argv[3]) + ".prefix", std::ios::binary);
    std::ifstream data(argv[3], std::ios::binary);
    expect(prefix, "MCA-RP01");
    check(scalar<int32_t>(prefix) == 1, "one prompt required");
    int size = scalar<int32_t>(prefix);
    check(size >= 2 && size <= 512, "prefix length");
    std::vector<Feature> prompt(size), pending(chunk);
    for (auto & f : prompt) read_features(prefix, f);
    check(prefix.peek() == EOF, "unexpected prefix data");
    expect(data, "MCAV3P02");
    for (int expected : {taps, hidden, 20, vocab}) check(scalar<int32_t>(data) == expected, "trace geometry");
    check(!std::ifstream(argv[7]).good(), "output exists");
    Engine engine(argv[1], argv[2]);
    std::ofstream out(argv[7], std::ios::binary);
    out.write("MCALATT1", 8);
    const int32_t header[3] = {n, width, stride};
    out.write(reinterpret_cast<const char *>(header), sizeof(header));
    check(out.good(), "open output");
    engine.inject(prompt.data(), 0, size - 1);
    int fill = 0, probes = 0;
    for (int i = 0; i < n; ++i) {
        int id = record(data, i, pending[fill++]);
        if (i == 0) check(prompt.back() == pending[0], "prefix overlap");
        bool query = i < n - 1 && i % stride == 0;
        if (fill == chunk || query) {
            engine.inject(pending.data(), size + i - fill, fill);
            fill = 0;
        }
        if (query) {
            engine.probe(size + i, width, id, out);
            ++probes;
        }
    }
    out.close();
    check(data.peek() == EOF && out.good() && probes == (n - 2) / stride + 1, "incomplete replay");
    std::cout << "verified anchors=" << probes << " width=" << width << " prefix=" << size << std::endl;
}
}

int main(int argc, char ** argv) {
    if (argc != 8) return 2;
    llama_backend_init();
    int status = 0;
    try {
        run(argv);
    } catch (const std::exception & error) {
        std::cerr << error.what() << std::endl;
        status = 1;
    }
    llama_backend_free();
    return status;
}
