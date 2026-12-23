#pragma once

#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace mca::llm {

// Lab-only h_nextn layout. The original selector leaves the anchor row zero.
// Each remaining row holds [global IDs, unary scores, gate] in F32.
struct DraftSelector {
    static constexpr unsigned feature = 0x4;
    static constexpr float marker = -40201.f;
    static constexpr int candidates = 16;
    static constexpr int rank = 256;
    static constexpr int row_size = 2 * candidates + rank;
    static constexpr int max_vocab = 1 << 24;
    using Scores = std::array<float, candidates>;
    using Vector = std::array<float, rank>;

    static bool pack(float *out, const int32_t *ids, const float *unary, const float *gate,
                     const int32_t *mapping, size_t size) {
        for (int i = 0; i < candidates; ++i) {
            if (ids[i] < 0 || size_t(ids[i]) >= size) return false;
            out[i] = float(mapping[ids[i]]);
            out[candidates + i] = unary[i];
        }
        for (int i = 0; i < rank; ++i) out[2 * candidates + i] = gate[i];
        return true;
    }

    // Read exactly the previous token (possibly outside the shortlist) and
    // one successor row per candidate. No sampling or top-k selection here.
    template<class Read>
    static bool score(const float *row, int32_t previous, int vocab, float softcap,
                      Read read, Scores &out) {
        if (previous < 0 || previous >= vocab || vocab > max_vocab) return false;
        const float *unary = row + candidates;
        const float *gate = unary + candidates;
        Vector condition, successor;
        read(true, previous, condition);
        for (int i = 0; i < rank; ++i) condition[i] *= gate[i];
        for (int k = 0; k < candidates; ++k) {
            const float id = row[k];
            if (!(id >= 0 && id < float(vocab)) || id != std::floor(id)) return false;
            read(false, int32_t(id), successor);
            // Independent lanes allow vectorization without fast-math.
            float partial[8]{};
            for (int j = 0; j < rank; j += 8) {
                for (int i = 0; i < 8; ++i) partial[i] += condition[j + i] * successor[j + i];
            }
            float dot = 0;
            for (float lane : partial) dot += lane;
            const float value = unary[k] + dot;
            if (!std::isfinite(value)) return false;
            out[k] = softcap > 0 ? softcap * std::tanh(value / softcap) : value;
        }
        return true;
    }
};

} // namespace mca::llm

#ifdef MCA_Q4_LAB
#include "llama.h"

// Keep the GGML weight layout and backend reads inside libllama.
LLAMA_API bool llama_q4_draft_scores(const llama_model *model, const float *row, llama_token previous,
                                    mca::llm::DraftSelector::Scores &scores);
#endif
