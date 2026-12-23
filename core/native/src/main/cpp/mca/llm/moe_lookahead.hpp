#pragma once

#include "moe_tile_layout.hpp"

#include <array>
#include <cstddef>
#include <cstdint>

namespace mca::llama {

// Predict only recurring evictions. Neither a kernel hint nor a read into
// the private host staging buffer can publish a slot or change routing.
// Disable a layer's hints when the next actual routes do not use them.
class MoeLookahead {
    using L = MoeTileLayout;
    struct History {
        std::array<uint8_t, L::experts> counts{};
        uint32_t visits = 0;
        int candidate = -1, pending = -1;
        bool indexed = false;
        uint8_t issued = 0, used = 0, cooldown = 0;
    };
public:
    void observe(unsigned il, const int32_t *ids, size_t n) {
        if (il >= L::layers || !ids || n > 64) return;
        auto &l = history_[il];
        if (++l.visits % 32 == 0) for (auto &c : l.counts) c >>= 1;
        if (l.cooldown) --l.cooldown;
        for (size_t i = 0; i < n; ++i) {
            const auto e = ids[i];
            if (uint32_t(e) >= L::experts) continue;
            if (e == l.pending) {
                ++l.used;
                ++hits_;
                l.pending = -1;
            }
            if (l.counts[e] != 255) ++l.counts[e];
        }
        l.pending = -1;
        if (l.issued >= 8) {
            if (l.used * 2 < l.issued) {
                l.cooldown = 32;
                ++backoffs_;
            }
            l.issued = l.used = 0;
        }
        l.candidate = -1;
        l.indexed = false;
    }

    void evicted(int key, bool indexed = false) {
        if (key < 0 || unsigned(key) >= L::layers * L::experts) return;
        auto &l = history_[unsigned(key) / L::experts];
        const auto e = unsigned(key) % L::experts;
        if (l.counts[e] >= 3 && (l.candidate < 0 || (indexed && !l.indexed) ||
                (indexed == l.indexed && l.counts[e] > l.counts[l.candidate]))) {
            l.candidate = int(e);
            l.indexed = indexed;
        }
    }

    template<typename Missing, typename Hint>
    bool ahead(unsigned current, bool allowed, Missing missing, Hint hint) {
        if (!allowed || current >= L::layers) return false;
        const auto il = (current + 1) % L::layers;
        auto &l = history_[il];
        // Rotate a 1-in-4 budget across all 40 layers, at most one expert
        // per selected layer. Never preload every candidate in a batch.
        if (l.cooldown || l.pending >= 0 || l.candidate < 0 ||
            ((il + l.visits) & 3u) || !missing(il, unsigned(l.candidate)) ||
            !hint(il, unsigned(l.candidate))) return false;
        l.pending = l.candidate;
        ++l.issued;
        ++requests_;
        return true;
    }

    uint64_t requests() const { return requests_; }
    uint64_t hits() const { return hits_; }
    uint64_t backoffs() const { return backoffs_; }

private:
    std::array<History, L::layers> history_{};
    uint64_t requests_ = 0, hits_ = 0, backoffs_ = 0;
};

} // namespace mca::llama
