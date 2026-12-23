#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <numeric>
#include <vector>

namespace mca::llm {

// W01 carries local shortlist IDs until the actual predecessor is available.
// No 64 x 64 transition lattice is allocated or transferred.
struct DraftRecall {
    static constexpr int count = 64, keep = 16, rank = 256, vocab = 248320, shortlist = 32768;
    static constexpr int row_size = count * 2 + rank, bytes = 272;
    static constexpr float marker = -40202.f;
    static constexpr const char *key = "mca.draft.recall";
    static constexpr const char *version = "W01/64/16/256/32768/248320/1";
    using Vector = std::array<float, rank>;
    struct Selection {
        std::array<float, keep> ids, unary, scores;
        std::array<int32_t, count> global;
        std::array<float, count> conditional;
        Vector condition;
    };
    // Per proposer, owned until the speculative engine is destroyed.
    // Only the selected vocabulary is cached. Keep the model's compact
    // representation and never read a padded Q8 row from a Q4 tensor.
    size_t stride = 0;
    std::vector<uint8_t> next;

    static bool header(const float *data) {
        return data && data[0] == marker && data[1] == count && data[2] == keep && data[3] == rank;
    }

    template<class Decode>
    static bool select(const float *row, const int32_t *map, const Vector &previous, float cap,
                       Decode decode, Selection &out) {
        if (!row || !map || !std::isfinite(cap) || cap < 0) return false;
        for (int i = 0; i < rank; ++i) {
            out.condition[i] = previous[i] * row[2 * count + i];
            if (!std::isfinite(out.condition[i])) return false;
        }
        for (int j = 0; j < count; ++j) {
            if (!(row[j] >= 0 && row[j] < shortlist) || row[j] != std::floor(row[j])) return false;
            const int local = int(row[j]);
            const int id = map[local];
            if (id < 0 || id >= vocab || std::find(out.global.begin(), out.global.begin() + j, id) !=
                    out.global.begin() + j) return false;
            out.global[j] = id;
            Vector successor;
            decode(local, successor);
            float lanes[8]{};
            for (int r = 0; r < rank; r += 8) {
                for (int lane = 0; lane < 8; ++lane)
                    lanes[lane] += successor[r + lane] * out.condition[r + lane];
            }
            const float score = row[count + j] + std::accumulate(lanes, lanes + 8, 0.f);
            if (!std::isfinite(score)) return false;
            out.conditional[j] = cap > 0 ? cap * std::tanh(score / cap) : score;
        }
        std::array<int, count> order;
        std::iota(order.begin(), order.end(), 0);
        std::partial_sort(order.begin(), order.begin() + keep, order.end(), [&](int i, int j) {
            return out.conditional[i] == out.conditional[j] ? out.global[i] < out.global[j] :
                   out.conditional[i] > out.conditional[j];
        });
        for (int i = 0; i < keep; ++i) {
            const int k = order[i];
            out.ids[i] = float(out.global[k]);
            out.unary[i] = row[count + k];
            out.scores[i] = out.conditional[k];
        }
        return true;
    }
};
} // namespace mca::llm

#if defined(MCA_Q4_LAB) || defined(MCA_DRAFT_WIDE)
#include "llama.h"
LLAMA_API bool llama_draft_recall_prepare(const llama_model *model, mca::llm::DraftRecall &cache);
LLAMA_API bool llama_draft_recall_select(const llama_model *model, const mca::llm::DraftRecall &cache,
                                       const float *row, llama_token previous,
                                       mca::llm::DraftRecall::Selection &out);
#endif
