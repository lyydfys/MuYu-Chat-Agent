#pragma once

#include "moe_cache_budget.hpp"
#include "moe_tile_layout.hpp"
#include "moe_transfer_pool.hpp"

#include <algorithm>
#include <array>
#include <cerrno>
#include <chrono>
#include <memory>
#include <new>

namespace mca::llama {

// Reclaimable packed weights for recurring misses in the device's ClassLRU.
// All metadata belongs to the context's router callback. Each worker sees
// only a pinned source or an exclusive destination, until submit() joins.
// No pointer in the graph, device slot map or original GGUF refers here.
class MoeVictimCache {
    using L = MoeTileLayout;
    static constexpr size_t keys = L::layers * L::experts * L::parts;
    static constexpr size_t per_chunk = 16 * L::parts;
    static constexpr size_t max_chunks = keys / per_chunk;
    struct History {
        int32_t slot = -1;
        uint16_t count = 0;
        int16_t pinned = -1;
    };
    static_assert(keys <= INT16_MAX, "packed host slot index");
    struct Slot {
        int32_t key = -1;
        uint64_t used = 0;
    };
    struct Chunk {
        std::array<Slot, per_chunk> slots;
        // No zero fill. A slot cannot be read until a full pack is complete.
        std::array<uint8_t, per_chunk * L::stride> data;
    };

public:
    static constexpr size_t chunk_bytes = sizeof(Chunk);

    void configure(size_t spare_bytes, bool adaptive = false, bool exclusive = false, bool compact = false) {
        if (history_ || spare_bytes < chunk_bytes + keys * sizeof(History)) return;
        adaptive_ = adaptive;
        exclusive_ = exclusive;
        compact_ = compact && adaptive && exclusive;
        ceiling_ = std::min(max_chunks, (spare_bytes - keys * sizeof(History)) / chunk_bytes);
        history_.reset(new (std::nothrow) History[keys]);
        if (!history_) ceiling_ = 0;
    }

    // A missing pressure reading is treated
    // conservatively. Never touch or free a chunk while a worker is active.
    void pressure(int64_t available_mib) {
        if (!ceiling_) return;
        ++samples_;
        low_mib_ = samples_ == 1 ? available_mib : std::min(low_mib_, available_mib);
        high_mib_ = std::max(high_mib_, available_mib);
        // Below the normal growth watermark, allow only a small exclusive
        // tier. No read-through duplicate, no extra mapping or disk writes.
        // Drop it as soon as available memory falls below the reserve.
        const bool constrained = compact_ && available_mib < 2176;
        const int64_t low = constrained ? 1280 : 1920, high = constrained ? 1536 : 2176;
        const size_t cap = constrained ? std::min<size_t>(ceiling_, 4) : ceiling_;
        if (available_mib < low) {
            const int64_t deficit = (high - std::max<int64_t>(0, available_mib)) << 20;
            size_t drop = available_mib <= 0 ? chunks_ : (deficit + chunk_bytes - 1) / chunk_bytes;
            shrink(constrained || drop >= chunks_ ? 0 : chunks_ - drop);
            if (adaptive_) cooldown_ = 4;
        } else if (chunks_ > cap) {
            shrink(cap);
            cooldown_ = 4;
        } else if (adaptive_ && cooldown_) {
            --cooldown_;
        } else if (available_mib >= high && chunks_ < cap) {
            // Ramp up only with substantial free memory. After the warmup
            // stop adding copies when retention costs more than it saves.
            const auto reuse = hits_ - previous_hits_;
            const auto writes = writes_ - previous_writes_;
            const bool useful = !adaptive_ || chunks_ < 4 || (reuse && reuse * 2 >= writes);
            const size_t add = adaptive_ && available_mib >= high + 512 ? 2 : 1;
            for (size_t i = 0; useful && i < add && chunks_ < cap; ++i) {
                memory_[chunks_].reset(new (std::nothrow) Chunk);
                if (!memory_[chunks_]) break;
                ++chunks_;
                peak_ = std::max(peak_, bytes());
                ++resizes_;
            }
        }
        previous_hits_ = hits_;
        previous_writes_ = writes_;
    }

    // One batch is a single layer. Even layers without a miss can be used
    // to react to pressure. Shrinking invalidates only the removed slots.
    bool begin() {
        if (!ceiling_) return false;
        if ((++generation_ & (adaptive_ ? 127u : 255u)) == 0) pressure(available_memory_mib());
        return chunks_ != 0;
    }

    // Owner only, after the previous ticket joined. Remove *all* incoming
    // experts before selecting destinations for displaced bank slots. Each
    // removed source remains pinned until the next begin(), including when
    // a projection falls back to direct backend upload or large prefill.
    bool exclusive() const { return exclusive_; }
    // Owner-only, between promote() and assign(). A partially retained
    // expert remains usable by the normal, projection-wise fallback.
    bool packed(uint32_t layer, uint32_t expert) const {
        if (!exclusive_ || !chunks_ || layer >= L::layers || expert >= L::experts) return false;
        const size_t base = (layer * L::experts + expert) * L::parts;
        for (unsigned p = 0; p < L::parts; ++p) {
            const auto index = history_[base + p].pinned;
            if (index < 0 || size_t(index) >= capacity()) return false;
            const auto &slot = memory_[index / per_chunk]->slots[index % per_chunk];
            if (slot.used != generation_ || slot.key != -2 - int32_t(base + p)) return false;
        }
        return true;
    }
    size_t peak() const { return peak_; }
    uint64_t samples() const { return samples_; }
    int64_t low_mib() const { return low_mib_; }
    int64_t high_mib() const { return high_mib_; }
    // Only the unmodified model mapping is eligible. Protect partial pages
    // shared with neighbouring weights. MADV_COLD merely changes reclaim
    // priority and never discards private modifications. Unsupported kernels
    // retain normal reclamation, with no further calls from this context.
    void cool_original(const void *source) {
#if defined(__ANDROID__) && defined(MADV_COLD)
        // Sample one retained projection in eight. Back off for the rest
        // of this context on a slow syscall as well as unsupported kernels.
        if (!exclusive_ || !source || !cool_enabled_ || (writes_ & 7u)) return;
        static const long page = sysconf(_SC_PAGESIZE);
        if (page <= 0) return;
        const auto address = reinterpret_cast<uintptr_t>(source);
        const size_t skip = (page - address % page) % page;
        if (skip >= L::stride) return;
        const size_t size = ((L::stride - skip) / page) * page;
        if (!size) return;
        const auto start = std::chrono::steady_clock::now();
        if (madvise(reinterpret_cast<void *>(address + skip), size, MADV_COLD) == 0) {
            advised_ += size;
        } else if (errno == EINVAL || errno == ENOSYS || errno == EPERM) {
            cool_enabled_ = false;
        }
        if (std::chrono::steady_clock::now() - start > std::chrono::microseconds(50)) cool_enabled_ = false;
#else
        (void)source;
#endif
    }
    uint64_t advised() const { return advised_; }

    void promote(uint32_t layer, uint32_t expert) {
        if (!exclusive_ || !chunks_ || layer >= L::layers || expert >= L::experts) return;
        const size_t base = (layer * L::experts + expert) * L::parts;
        for (unsigned p = 0; p < L::parts; ++p) {
            auto &record = history_[base + p];
            record.pinned = static_cast<int16_t>(record.slot);
            if (record.slot < 0) continue;
            at(record.slot) = {-2 - static_cast<int32_t>(base + p), generation_};
            record.slot = -1;
        }
    }

    // On a hit the job is a plain copy. Otherwise it may retain the result
    // of a normal pack or of a verified sidecar read. Admission uses only
    // past misses, including those not admitted. Age out old workloads.
    bool assign(MoeTransferPool::Segment &job, uint32_t layer, uint32_t expert, uint32_t part,
                int32_t displaced = -1) {
        if (!chunks_ || layer >= L::layers || expert >= L::experts || part >= L::parts ||
                job.bytes != L::stride || !job.pack || job.retain || job.evict) return false;
        const uint32_t key = (layer * L::experts + expert) * L::parts + part;
        auto &record = history_[key];
        if ((++lookups_ & 65535u) == 0) {
            for (size_t i = 0; i < keys; ++i) history_[i].count >>= 1;
        }
        if (record.count < UINT16_MAX) ++record.count;
        if (exclusive_) {
            const int32_t read = record.pinned;
            record.pinned = -1;
            const bool hit = read >= 0 && size_t(read) < capacity() &&
                    at(read).key == -2 - static_cast<int32_t>(key) && at(read).used == generation_;
            if (hit) {
                job = {job.dst, data(read), job.bytes};
                ++hits_;
            }
            if (displaced >= 0 && uint32_t(displaced) < L::layers * L::experts &&
                    uint32_t(displaced) != key / L::parts) {
                reserve_eviction(job, uint32_t(displaced) * L::parts + part);
            }
            return hit;
        }
        if (record.slot >= 0) {
            auto &slot = at(record.slot);
            if (slot.used == generation_) return false;
            slot.used = generation_;
            job = {job.dst, data(record.slot), job.bytes};
            ++hits_;
            return true;
        }
        if (record.count < 3) return false;
        int32_t chosen = -1;
        if (next_free_ < capacity()) {
            chosen = static_cast<int32_t>(next_free_++);
        } else {
            // Sample four independent slots, preferring the least frequent.
            // Avoid an extra full read/write on one-off or cold experts.
            uint16_t lowest = record.count;
            for (unsigned i = 0; i < 4; ++i) {
                random_ = random_ * 1664525u + 1013904223u;
                const uint32_t index = (uint64_t(random_) * capacity()) >> 32;
                const auto &slot = at(index);
                if (slot.used == generation_) continue;
                const auto score = history_[slot.key].count;
                if (score < lowest || (score == lowest && generation_ - slot.used > 4096)) {
                    chosen = static_cast<int32_t>(index);
                    lowest = score;
                }
            }
            if (chosen < 0) return false;
        }
        auto &slot = at(chosen);
        if (slot.key >= 0) history_[slot.key].slot = -1;
        record.slot = chosen;
        slot = {static_cast<int32_t>(key), generation_};
        job.retain = data(chosen);
        ++writes_;
        return false;
    }

    size_t bytes() const { return chunks_ * chunk_bytes + (history_ ? keys * sizeof(History) : 0); }
    uint64_t hits() const { return hits_; }
    uint64_t writes() const { return writes_; }
    uint64_t resizes() const { return resizes_; }

private:
    void shrink(size_t keep) {
        while (chunks_ > keep) {
            auto &chunk = memory_[--chunks_];
            for (const auto &slot : chunk->slots) {
                if (slot.key >= 0) history_[slot.key].slot = -1;
            }
            chunk.reset();
            ++resizes_;
        }
        next_free_ = std::min(next_free_, capacity());
    }
    // A readback costs a full bank-to-host copy. Sample four slots and
    // require recurring misses plus a lead over an occupied destination.
    // Reclaim holes from promotions without a scan or an auxiliary free list.
    void reserve_eviction(MoeTransferPool::Segment &job, uint32_t key) {
        auto &record = history_[key];
        if (record.slot >= 0 || record.count < 6) return;
        int32_t chosen = -1;
        uint16_t lowest = record.count - 3;
        for (unsigned i = 0; i < 4; ++i) {
            random_ = random_ * 1664525u + 1013904223u;
            const uint32_t index = (uint64_t(random_) * capacity()) >> 32;
            const auto &slot = at(index);
            if (slot.used == generation_) continue;
            if (slot.key < 0) {
                chosen = static_cast<int32_t>(index);
                break;
            }
            const auto score = history_[slot.key].count;
            if (score < lowest || (score == lowest && generation_ - slot.used > 4096)) {
                chosen = static_cast<int32_t>(index);
                lowest = score;
            }
        }
        if (chosen < 0) return;
        auto &slot = at(chosen);
        if (slot.key >= 0) history_[slot.key].slot = -1;
        record.slot = chosen;
        slot = {static_cast<int32_t>(key), generation_};
        job.evict = data(chosen);
        ++writes_;
    }

    size_t capacity() const { return chunks_ * per_chunk; }
    Slot &at(size_t i) { return memory_[i / per_chunk]->slots[i % per_chunk]; }
    uint8_t *data(size_t i) { return memory_[i / per_chunk]->data.data() + (i % per_chunk) * L::stride; }

    size_t chunks_ = 0, ceiling_ = 0, next_free_ = 0;
    bool adaptive_ = false, exclusive_ = false;
    bool compact_ = false;
    size_t peak_ = 0;
    uint64_t samples_ = 0;
    int64_t low_mib_ = 0, high_mib_ = 0;
    bool cool_enabled_ = true;
    uint64_t advised_ = 0;
    unsigned cooldown_ = 0;
    uint64_t previous_hits_ = 0, previous_writes_ = 0;
    uint32_t random_ = 1;
    uint64_t generation_ = 0, lookups_ = 0, hits_ = 0, writes_ = 0, resizes_ = 0;
    std::unique_ptr<History[]> history_;
    std::array<std::unique_ptr<Chunk>, max_chunks> memory_;
};

} // namespace mca::llama
