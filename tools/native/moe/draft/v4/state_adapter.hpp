#pragma once

// Independent residual adapter for a local Qwen4 MTP head. No target weights
// are serialized in MCASAD01. Each row is normalized separately per stream.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>
#if defined(__AVX2__)
#include <immintrin.h>
#endif

namespace mca::lab {
inline void require_state(bool success, const char *message) {
    if (!success) throw std::runtime_error(message);
}

class StateAdapter {
public:
    static constexpr int channels = 4;
    static constexpr int hidden = 2048;
    static constexpr int dim = channels * hidden;
    explicit StateAdapter(const std::string &file) : identity(file == "-") {
        if (identity) return;
        std::ifstream f(file, std::ios::binary);
        char tag[8];
        uint32_t header[3];
        require_state(f.read(tag, 8) && std::string(tag, 8) == "MCASAD01" &&
                      f.read(reinterpret_cast<char *>(header), sizeof(header)), "bad adapter header");
        require_state(header[0] == channels && header[1] == hidden &&
                      (header[2] == 0 || header[2] == 64 || header[2] == 192 || header[2] == 384), "bad shape");
        rank = int(header[2]);
        load(f, mix, dim * 2 * channels);
        load(f, bias, dim);
        load(f, down, rank * 2 * dim);
        load(f, up, rank * dim);
        require_state(f.peek() == EOF && !f.bad(), "trailing or invalid adapter bytes");
        x.resize(2 * dim);
        z.resize(rank);
    }

    void apply(const float *pred, const float *previous, float *out) {
        require_state(pred && previous && out, "missing adapter input");
        if (identity) {
            std::copy_n(pred, dim, out);
            return;
        }
        normalize(pred, x.data());
        normalize(previous, x.data() + dim);
        std::copy(bias.begin(), bias.end(), out);
        for (int i = 0; i < channels; ++i) {
            auto *row = out + i * hidden;
            for (int j = 0; j < 2 * channels; ++j) {
                const auto *weights = mix.data() + (2 * channels * i + j) * hidden;
                const auto *src = x.data() + j * hidden;
                for (int k = 0; k < hidden; ++k) row[k] += src[k] * weights[k];
            }
        }
        for (int i = 0; i < rank; ++i) {
            const float a = dot(x.data(), down.data() + i * 2 * dim, 2 * dim);
            z[i] = a / (1.f + std::exp(-a));
        }
        for (int i = 0; i < dim; ++i) {
            if (rank) out[i] += dot(z.data(), up.data() + i * rank, rank);
            require_state(std::isfinite(out[i]), "invalid adapter output");
        }
    }

private:
    bool identity;
    int rank = 0;
    std::vector<float> mix, bias, down, up, x, z;

    static void load(std::istream &f, std::vector<float> &dst, int n) {
        dst.resize(n);
        if (n == 0) return;
        require_state(bool(f.read(reinterpret_cast<char *>(dst.data()), n * sizeof(float))), "truncated tensor");
        for (float v : dst) require_state(std::isfinite(v) && std::abs(v) <= 128.f, "bad adapter value");
    }

    static float dot(const float *a, const float *b, int n) {
#if defined(__AVX2__)
        __m256 r0 = _mm256_setzero_ps(), r1 = r0;
        for (int j = 0; j < n; j += 16) {
            r0 = _mm256_add_ps(r0, _mm256_mul_ps(_mm256_loadu_ps(a + j), _mm256_loadu_ps(b + j)));
            r1 = _mm256_add_ps(r1, _mm256_mul_ps(_mm256_loadu_ps(a + j + 8), _mm256_loadu_ps(b + j + 8)));
        }
        const __m256 r = _mm256_add_ps(r0, r1);
        __m128 v = _mm_add_ps(_mm256_castps256_ps128(r), _mm256_extractf128_ps(r, 1));
        v = _mm_hadd_ps(v, v);
        return _mm_cvtss_f32(_mm_hadd_ps(v, v));
#else
        float result = 0;
        for (int j = 0; j < n; ++j) result += a[j] * b[j];
        return result;
#endif
    }

    static void normalize(const float *input, float *output) {
        for (int c = 0; c < channels; ++c) {
            const float *row = input + c * hidden;
            const float squared = dot(row, row, hidden);
            require_state(squared > 0 && std::isfinite(squared), "invalid or zero state");
            const float factor = 1.f / std::sqrt(squared / hidden + 1e-6f);
            for (int i = 0; i < hidden; ++i) output[c * hidden + i] = row[i] * factor;
        }
    }
};
} // namespace mca::lab
