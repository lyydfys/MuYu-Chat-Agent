#pragma once

#include "moe_cache_budget.hpp"
#include "moe_tile_layout.hpp"
#include "moe_transfer_pool.hpp"

#include <algorithm>
#include <array>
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
    };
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

    void configure(size_t spare_bytes) {
        if (history_ || spare_bytes < chunk_bytes + keys * sizeof(History)) return;
        ceiling_ = std::min(max_chunks, (spare_bytes - keys * sizeof(History)) / chunk_bytes);
        history_.reset(new (std::nothrow) History[keys]);
        if (!history_) ceiling_ = 0;
    }

    // At most one new chunk per check. A missing pressure reading is treated
    // conservatively. Never touch or free a chunk while a worker is active.
    void pressure(int64_t available_mib) {
        if (!ceiling_) return;
        constexpr int64_t low = 1920, high = 2176;
        if (available_mib < low) {
            const int64_t deficit = (high - std::max<int64_t>(0, available_mib)) << 20;
            size_t drop = available_mib <= 0 ? chunks_ : (deficit + chunk_bytes - 1) / chunk_bytes;
            while (chunks_ && drop) {
                auto &chunk = memory_[--chunks_];
                for (const auto &slot : chunk->slots) {
                    if (slot.key >= 0) history_[slot.key].slot = -1;
                }
                chunk.reset();
                --drop;
                ++resizes_;
            }
            next_free_ = std::min(next_free_, capacity());
        } else if (available_mib >= high && chunks_ < ceiling_) {
            memory_[chunks_].reset(new (std::nothrow) Chunk);
            if (memory_[chunks_]) {
                ++chunks_;
                ++resizes_;
            }
        }
    }

    // One batch is a single layer. Even layers without a miss can be used
    // to react to pressure. Shrinking invalidates only the removed slots.
    bool begin() {
        if (!ceiling_) return false;
        if ((++generation_ & 255u) == 0) pressure(available_memory_mib());
        return chunks_ != 0;
    }

    // On a hit the job is a plain copy. Otherwise it may retain the result
    // of a normal pack or of a verified sidecar read. Admission uses only
    // past misses, including those not admitted. Age out old workloads.
    bool assign(MoeTransferPool::Segment &job, uint32_t layer, uint32_t expert, uint32_t part) {
        if (!chunks_ || layer >= L::layers || expert >= L::experts || part >= L::parts ||
                job.bytes != L::stride || !job.pack || job.retain) return false;
        const uint32_t key = (layer * L::experts + expert) * L::parts + part;
        auto &record = history_[key];
        if ((++lookups_ & 65535u) == 0) {
            for (size_t i = 0; i < keys; ++i) history_[i].count >>= 1;
        }
        if (record.count < UINT16_MAX) ++record.count;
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
    size_t capacity() const { return chunks_ * per_chunk; }
    Slot &at(size_t i) { return memory_[i / per_chunk]->slots[i % per_chunk]; }
    uint8_t *data(size_t i) { return memory_[i / per_chunk]->data.data() + (i % per_chunk) * L::stride; }

    size_t chunks_ = 0, ceiling_ = 0, next_free_ = 0;
    uint32_t random_ = 1;
    uint64_t generation_ = 0, lookups_ = 0, hits_ = 0, writes_ = 0, resizes_ = 0;
    std::unique_ptr<History[]> history_;
    std::array<std::unique_ptr<Chunk>, max_chunks> memory_;
};

} // namespace mca::llama
