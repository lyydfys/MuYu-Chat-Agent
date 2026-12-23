#pragma once

#include <cstddef>
#include <cstdint>

namespace mcaq {

// An input may have been reordered by grammar, filtering or another sampler.
// Verify every id before changing any score. The caller retains its normal
// lookup path if a row is missing, duplicated, renumbered or already sparse.
template<class Row, class Counts, class Apply>
bool apply_dense_penalties(Row *rows, std::size_t size, int vocab, const Counts &counts, Apply apply) {
    if (!rows || vocab <= 0 || std::size_t(vocab) != size || counts.size() > size / 4) return false;
    uint32_t mismatch = 0;
    for (std::size_t i = 0; i < size; ++i) {
        mismatch |= uint32_t(rows[i].id) ^ uint32_t(i);
    }
    if (mismatch) return false;
    for (const auto &entry : counts) {
        const auto id = entry.first;
        if (id >= 0 && id < vocab) apply(std::size_t(id), entry.second);
    }
    return true;
}

} // namespace mcaq
