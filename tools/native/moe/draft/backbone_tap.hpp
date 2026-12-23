#pragma once
// Optional offline teacher observer. No production include or application state.
#include "ggml-backend.h"
#include "llama.h"
#include <array>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>

class DraftBackboneTap {
public:
    void open(const std::string &file, const llama_model *draft) {
        if (std::ifstream(file, std::ios::binary).good())
            throw std::runtime_error("backbone file exists");
        if (llama_model_target_layer_ids_n(draft) != 5)
            throw std::runtime_error("unexpected target taps");
        const auto *layers = llama_model_target_layer_ids(draft);
        const int32_t expected[] = {20, 24, 28, 32, 36};
        if (!layers || std::memcmp(layers, expected, sizeof(expected)))
            throw std::runtime_error("wrong target feature ordering");
        stream_.open(file, std::ios::binary);
        stream_.write("MCABK001", 8);
        stream_.write(reinterpret_cast<const char *>(expected), sizeof(expected));
        check();
    }

    void start(int task) {
        check();
        task_ = task;
        position_ = blocks_ = 0;
    }

    // Only report target features which will become committed context.
    // Decode queries start at position_, before the pending anchor.
    void injected(int count) {
        check();
        if (!context_rows_ || count <= 0 || count > context_rows_)
            throw std::runtime_error("missing injected context");
        write(1, count, 5 * width, context_, -1);
        context_rows_ = 0;
        position_ += count;
    }

    void drafted(int base, llama_token pending) {
        check();
        if (!input_ || !hidden_ || base != position_ || pending < 0 || context_rows_)
            throw std::runtime_error("inconsistent draft feature boundary");
        write(2, 6, width, noise_, pending);
        write(3, 6, width, norm_, pending);
        input_ = hidden_ = false;
        ++blocks_;
    }

    void close() {
        if (input_ || hidden_ || context_rows_ || !blocks_)
            throw std::runtime_error("incomplete backbone trace");
        stream_.close();
        check();
    }

    static bool observe(ggml_tensor *t, bool ask, void *user) {
        auto &tap = *static_cast<DraftBackboneTap *>(user);
        if (tap.task_ < 0) return !ask;
        const char *name = ggml_get_name(t);
        const bool inject = std::strcmp(name, "inp_target_features") == 0;
        const bool noise = std::strcmp(name, "inp_noise_embd") == 0;
        const bool output = std::strcmp(name, "result_norm") == 0;
        if (ask) return inject || noise || output;
        if (inject) {
            if (tap.context_rows_ || t->ne[1] <= 0 || t->ne[1] > 32) return false;
            tap.context_rows_ = int(t->ne[1]);
            return copy(t, tap.context_, tap.context_rows_, 5 * width);
        }
        if (noise && !tap.input_) return tap.input_ = copy(t, tap.noise_, 6, width);
        if (output && !tap.hidden_) return tap.hidden_ = copy(t, tap.norm_, 6, width);
        return false;
    }

private:
    static constexpr int width = 2048;
    std::ofstream stream_;
    int task_ = -1, position_ = 0, context_rows_ = 0, blocks_ = 0;
    bool input_ = false, hidden_ = false;
    std::vector<float> context_, noise_, norm_;

    void check() const {
        if (!stream_.good()) throw std::runtime_error("backbone output failed");
    }
    static bool copy(ggml_tensor *t, std::vector<float> &values, int n, int dim) {
        if (t->type != GGML_TYPE_F32 || t->ne[0] != dim || t->ne[1] != n ||
                !ggml_is_contiguous(t) || ggml_nelements(t) != int64_t(n) * dim) return false;
        values.resize(size_t(n) * dim);
        ggml_backend_tensor_get(t, values.data(), 0, values.size() * sizeof(float));
        return true;
    }
    void write(int kind, int n, int dim, const std::vector<float> &values, int anchor) {
        const int32_t header[] = {task_, blocks_, kind, position_, n, dim, anchor};
        const size_t count = size_t(n) * dim;
        if (values.size() < count) throw std::runtime_error("partial backbone tensor");
        stream_.write(reinterpret_cast<const char *>(header), sizeof(header));
        stream_.write(reinterpret_cast<const char *>(values.data()), count * sizeof(float));
        check();
    }
};
