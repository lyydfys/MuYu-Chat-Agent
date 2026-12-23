#pragma once

#include "moe_tile_layout.hpp"

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>

namespace mca::llama {

// A context owns this directory. All mutation, including reclamation, is
// after a transfer join and a router readback fence. Its page slots form
// a layer-local extension to the shared ClassLRU. No page ID is ever
// stored in the ClassLRU or passed to an ordinary backend.
class MoePagePlan {
    using L = MoeTileLayout;
public:
    static constexpr uint32_t slots = 44;
    static constexpr uint32_t max_pages = 3;
    static constexpr uint32_t page_mib = 44; // includes RPC guard + DMA64 alignment
    static constexpr size_t page_bytes = size_t(page_mib) << 20;
    static constexpr size_t payload = slots * L::stride * L::parts;
    static_assert(payload <= page_bytes - 4096);
    static constexpr uint32_t routes = 32 * 8;
    static constexpr uint32_t capacity = max_pages * slots;
    struct Fill {
        int32_t expert, slot, displaced;
    };
    struct Route {
        std::array<int32_t, L::experts> map{};
        std::array<int32_t, routes> base{};
        std::array<Fill, routes> fills{};
        unsigned n_base = 0, n_fill = 0, n_hit = 0;
        bool extended() const { return n_hit || n_fill; }
    };

    void configure(size_t spare) {
        // Include the directory, tensor descriptors and backing bookkeeping
        // in the ceiling. Reserve alignment slack for the three fixed banks.
        constexpr size_t margin = 8u << 20;
        limit_ = spare > margin ? unsigned(std::min<size_t>((spare - margin) / page_bytes,
                                                        L::layers * max_pages)) : 0;
    }
    unsigned pages(unsigned il) const { return layers_[il].pages; }
    unsigned count() const { return count_; }
    unsigned limit() const { return limit_; }
    unsigned target() const { return target_; }
    bool constrained() const { return constrained_; }

    // Missing readings and serious pressure reclaim every optional page.
    // The gap between growth and shrink thresholds prevents repeated
    // allocate/unmap cycles. Thermal pressure stops speculative growth but
    // does not turn useful resident experts into extra file reads.
    void pressure(int64_t available_mib, int thermal, bool allocation_failed = false) {
        constrained_ = available_mib < 1664;
        if (available_mib < 1280) {
            target_ = 0;
            cooldown_ = 8;
        } else if (constrained_) {
            const unsigned drop = unsigned((1920 - available_mib + page_mib - 1) / page_mib);
            target_ = drop >= count_ ? 0 : count_ - drop;
            cooldown_ = allocation_failed ? 8 : 5;
        } else if (allocation_failed) {
            target_ = count_;
            cooldown_ = 8;
        } else if (cooldown_ || thermal >= 2 || available_mib < 2112) {
            target_ = count_;
            if (cooldown_) --cooldown_;
        } else {
            const unsigned room = unsigned(std::min<int64_t>(limit_, (available_mib - 1984) / page_mib));
            target_ = std::min(limit_, count_ + room);
        }
    }

    // Count distinct missing keys only. The first use of a free slot
    // displaces nothing. Keep the recurrence gate for replacement instead.
    bool needs_page(unsigned il, const int32_t * ids, size_t n, const int32_t *base, int32_t base_slots) const {
        if (il >= L::layers || !ids || !base || !n || n > routes || !target_ || constrained_ || cooldown_) return false;
        const auto & l = layers_[il];
        if (l.pages >= max_pages) return false;
        std::array<bool, L::experts> seen{};
        unsigned missing = 0;
        for (unsigned i = 0; i < n; ++i) {
            const unsigned e = unsigned(ids[i]);
            if (e >= L::experts) return false;
            if (seen[e]) continue;
            seen[e] = true;
            missing += base[e] >= base_slots && l.directory[e] < 0;
        }
        if (!missing) return false;
        unsigned vacant = 0;
        for (unsigned i = 0; i < l.pages * slots; ++i) vacant += l.owner[i] < 0;
        return vacant < (n > 64 ? missing : std::min(missing, 8u));
    }

    // Reuse the coldest last page rather than allocate beyond the limit.
    // Protect recently admitted layers and use a margin to avoid churn.
    int donor(unsigned il) const {
        if (il >= L::layers || count_ != target_ || !count_ || cooldown_ || constrained_) return -1;
        const auto & l = layers_[il];
        if (l.pages >= max_pages || l.generation < 8 || l.generation - l.moved < 16) return -1;
        int from = -1;
        unsigned score = 0;
        const unsigned benefit = l.demand / (l.pages + 1);
        for (unsigned i = 0; i < L::layers; ++i) {
            const auto &other = layers_[i];
            if (i == il || !other.pages || other.generation - other.moved < 16) continue;
            const unsigned cost = other.demand / other.pages;
            if (benefit <= cost + cost / 3 + 16) continue;
            if (from < 0 || cost < score) { from = int(i); score = cost; }
        }
        return from;
    }

    bool added(unsigned il) {
        if (il >= L::layers || pages(il) == max_pages || count_ >= target_) return false;
        ++layers_[il].pages;
        layers_[il].moved = layers_[il].generation;
        ++count_;
        return true;
    }
    int reclaim_layer() const {
        if (count_ <= target_) return -1;
        int victim = -1;
        for (unsigned i = 0; i < L::layers; ++i) {
            const auto &l = layers_[i];
            if (l.pages && (victim < 0 || l.pages > layers_[victim].pages ||
                (l.pages == layers_[victim].pages && l.demand < layers_[victim].demand))) victim = int(i);
        }
        return victim;
    }
    void remove_last(unsigned il) {
        auto &l = layers_[il];
        if (!l.pages) return;
        const unsigned start = --l.pages * slots;
        l.moved = l.generation;
        for (unsigned i = start; i < start + slots; ++i) {
            if (l.owner[i] >= 0) l.directory[l.owner[i]] = -1;
            l.owner[i] = -1;
        }
        --count_;
    }

    bool contains(unsigned il, unsigned expert) const {
        return il < L::layers && expert < L::experts && layers_[il].directory[expert] >= 0;
    }

    // Unsupported batch shapes must not leave a duplicate in a local page.
    void bypass(unsigned il, const int32_t *ids, size_t n) {
        if (il >= L::layers || !ids) return;
        auto &l = layers_[il];
        if (!l.pages) return;
        for (size_t i = 0; i < n; ++i) {
            if (uint32_t(ids[i]) >= L::experts) continue;
            auto &s = l.directory[ids[i]];
            if (s >= 0) l.owner[s] = -1;
            s = -1;
        }
    }

    // Call only with validated router IDs. Reservations are disjoint from
    // every selected source, including hits appearing at the end of a batch.
    // A one-off expert can use a vacancy but cannot displace a resident.
    bool plan(unsigned il, const int32_t *ids, size_t n, const int32_t *base, int32_t base_slots,
              bool bound, Route &out) {
        out.n_base = out.n_fill = out.n_hit = 0;
        out.map.fill(-1);
        if (il >= L::layers || !ids || !n || n > routes || !base || base_slots <= 0 ||
            base_slots > int32_t(L::layers * L::experts)) return false;
        for (size_t i = 0; i < n; ++i) {
            if (uint32_t(ids[i]) >= L::experts || base[ids[i]] < 0) return false;
        }
        auto &l = layers_[il];
        if (++l.generation == 0) {
            l.mark.fill(0);
            l.generation = 1;
        }
        if (!(l.generation % 128)) for (auto &heat : l.heat) heat >>= 1;
        std::array<int, routes> selected{};
        unsigned unique = 0;
        for (size_t i = 0; i < n; ++i) {
            const auto e = uint32_t(ids[i]);
            if (l.mark[e] == l.generation) continue;
            selected[unique++] = int(e);
            l.mark[e] = l.generation;
        }
        unsigned misses = 0;
        for (unsigned i = 0; i < unique; ++i) {
            const int e = selected[i];
            if (l.heat[e] < 255) ++l.heat[e];
            l.last[e] = l.generation;
            if (base[e] < base_slots || !bound) {
                if (l.directory[e] >= 0) {
                    l.owner[l.directory[e]] = -1;
                    l.directory[e] = -1;
                }
                out.base[out.n_base++] = e;
                misses += base[e] >= base_slots;
                continue;
            }
            const int slot = l.directory[e];
            if (slot >= 0) {
                ++out.n_hit;
                out.map[e] = base_slots + slot;
                continue;
            }
            ++misses;
            const int dst = l.choose(e);
            if (dst < 0) {
                out.base[out.n_base++] = e;
                continue;
            }
            const int old = l.owner[dst];
            if (old >= 0) l.directory[old] = -1;
            l.owner[dst] = int16_t(e);
            l.directory[e] = int16_t(dst);
            out.map[e] = base_slots + dst;
            out.fills[out.n_fill++] = {e, base_slots + dst,
                old < 0 ? -1 : int32_t(il * L::experts) + old};
        }
        // Integer EMA in units of 1/16th of a route. Charge hits on a page
        // too, since dropping that page would make its keys shared misses.
        const unsigned activity = (misses + out.n_hit) * 16;
        l.demand = (l.demand * 7 + activity + 4) / 8;
        return true;
    }

private:
    struct Layer {
        unsigned pages = 0, demand = 0;
        uint32_t generation = 0, moved = 0;
        std::array<int16_t, capacity> owner;
        std::array<int16_t, L::experts> directory;
        std::array<uint32_t, L::experts> mark{}, last{};
        std::array<uint8_t, L::experts> heat{};
        Layer() { owner.fill(-1); directory.fill(-1); }

        int choose(int expert) const {
            if (!pages) return -1;
            int victim = -1;
            unsigned best = 0;
            for (unsigned j = 0; j < pages * slots; ++j) {
                const int e = owner[j];
                if (e < 0) return int(j);
                if (heat[expert] < 2 || mark[e] == generation) continue;
                const auto age = generation - last[e];
                if (age < 4 && heat[e] >= heat[expert]) continue;
                const unsigned score = std::min(65535u, age) * 256u / (1u + heat[e]);
                if (score > best) { best = score; victim = int(j); }
            }
            return victim;
        }
    };

    std::array<Layer, L::layers> layers_{};
    unsigned count_ = 0, limit_ = 0, target_ = 0, cooldown_ = 0;
    bool constrained_ = false;
};

} // namespace mca::llama
