#pragma once

#include "moe_tile_layout.hpp"
#include "hash/hash.h"
#include "hash/xxhash/xxhash.h"

#include <algorithm>
#include <memory>
#include <new>
#include <utility>

namespace mca::llama {

// Independent optional V2 cache. One 16 KiB header and one 16 KiB directory
// per covered layer. A logical expert is either absent (64 zero bytes) or has
// one physical ordinal, an exact offset and three packed fingerprints. Payload
// offsets are always computed locally, never taken on trust from the file.
class MoeTileIndex {
    using L = MoeTileLayout;
public:
    using Digest = std::array<uint8_t, 32>;
    using Record = std::array<uint8_t, 64>;
    using Directory = std::array<Record, L::experts>;
    using Header = std::array<uint8_t, 16384>;
    static constexpr uint32_t alignment = 16384;
    static constexpr uint64_t expert_bytes = L::parts * L::stride;
    static_assert(sizeof(Directory) == alignment && sizeof(Header) == alignment);
    static_assert(L::stride % alignment == 0 && expert_bytes == 63 * alignment);

    static bool matches(const L::Header &prefix) noexcept {
        return !std::memcmp(prefix.data(), "MCATQ2K2", 8);
    }

    // SHA-256 records the source shard for offline provenance. It cannot
    // authorize a runtime read. Only a locally packed projection can do that.
    bool create(L range, uint32_t per_layer, uint64_t source_bytes, const Digest &source_sha) noexcept {
        if (pages_ || !range.valid() || !per_layer || per_layer > L::experts ||
                source_bytes < range.size() - L::header_bytes || source_sha == Digest{}) return false;
        pages_.reset(new (std::nothrow) Directory[range.count]{});
        if (!pages_) return false;
        range_ = range;
        per_layer_ = per_layer;
        source_bytes_ = source_bytes;
        source_sha_ = source_sha;
        return true;
    }

    L range() const noexcept { return range_; }
    uint32_t per_layer() const noexcept { return per_layer_; }
    uint64_t payload() const noexcept { return (uint64_t(range_.count) + 1) * alignment; }
    uint64_t size() const noexcept { return payload() + range_.count * per_layer_ * expert_bytes; }
    const Directory *pages() const noexcept { return pages_.get(); }
    size_t directory_bytes() const noexcept { return size_t(range_.count) * alignment; }

    // Offline writer. The full directory is validated for duplicates and
    // completeness before publication, even when the ordering is supplied.
    bool record(uint32_t layer, uint32_t expert, uint32_t ordinal,
                const std::array<XXH128_hash_t, L::parts> &hashes) noexcept {
        if (!range_.covers(layer) || expert >= L::experts || ordinal >= per_layer_) return false;
        auto &r = pages_[layer - range_.first][expert];
        if (r != Record{}) return false;
        put(r.data(), ordinal + 1, 4);
        put(r.data() + 4, layer, 4);
        put(r.data() + 8, physical(layer - range_.first, ordinal), 8);
        for (unsigned p = 0; p < L::parts; ++p) {
            put(r.data() + 16 + 16 * p, hashes[p].low64, 8);
            put(r.data() + 24 + 16 * p, hashes[p].high64, 8);
        }
        return true;
    }

    Header header() const noexcept {
        Header h{};
        if (!pages_) return h;
        std::memcpy(h.data(), "MCATQ2K2", 8);
        const uint32_t fields[] = {
            range_.first, range_.count, L::experts, L::parts, L::stride, alignment,
            336, 256, 10, 1, // HTP Q2_K tile, block width, ggml Q2_K, layout v1
            L::width(0), L::rows(0), L::width(1), L::rows(1), L::width(2), L::rows(2),
            per_layer_, sizeof(Record), 0x01020304, 1 // little-endian, XXH3_128
        };
        for (size_t i = 0; i < sizeof(fields) / sizeof(*fields); ++i) put(h.data() + 8 + i * 4, fields[i], 4);
        put(h.data() + 88, payload(), 8);
        put(h.data() + 96, size(), 8);
        put(h.data() + 104, source_bytes_, 8);
        std::copy(source_sha_.begin(), source_sha_.end(), h.begin() + 112);
        const auto directory_sha = hash_sha256(pages(), directory_bytes());
        std::copy(directory_sha.begin(), directory_sha.end(), h.begin() + 144);
        const auto header_sha = hash_sha256(h.data(), 176);
        std::copy(header_sha.begin(), header_sha.end(), h.begin() + 176);
        return h;
    }

    template<class Read>
    bool load(uint64_t length, Read read) noexcept {
        Header h{};
        if (pages_ || length < sizeof(Header) || !read(0, h.data(), h.size())) return false;
        Digest sha{};
        std::copy_n(h.data() + 112, sha.size(), sha.begin());
        const L range{word(h.data() + 8), word(h.data() + 12)};
        MoeTileIndex parsed;
        if (!parsed.create(range, word(h.data() + 72), get(h.data() + 104, 8), sha) ||
                parsed.size() != length || !read(alignment, parsed.pages_.get(), parsed.directory_bytes()) ||
                h != parsed.header() || !parsed.complete()) return false;
        *this = std::move(parsed);
        return true;
    }

    bool complete() const noexcept {
        if (!pages_) return false;
        for (uint32_t i = 0; i < range_.count; ++i) {
            std::array<bool, L::experts> seen{};
            uint32_t used = 0;
            for (const auto &r : pages_[i]) {
                if (r == Record{}) continue;
                const auto slot = word(r.data());
                if (!slot || slot > per_layer_ || seen[slot - 1] ||
                        word(r.data() + 4) != range_.first + i ||
                        get(r.data() + 8, 8) != physical(i, slot - 1)) return false;
                seen[slot - 1] = true;
                ++used;
            }
            if (used != per_layer_) return false;
        }
        return true;
    }

    // The transfer key is always logical and relative to the layer range.
    // Sparse records return zero, which cannot be a valid data offset.
    uint64_t offset(size_t key) const noexcept {
        const auto *r = entry(key);
        if (!r) return 0;
        const auto slot = word(r);
        if (!slot || slot > per_layer_) return 0;
        return physical(uint32_t(key / (L::parts * L::experts)), slot - 1) + (key % L::parts) * L::stride;
    }

    bool agrees(size_t key, XXH128_hash_t hash) const noexcept {
        const auto *r = entry(key);
        if (!r || !word(r)) return false;
        const auto *p = r + 16 + (key % L::parts) * 16;
        return hash.low64 == get(p, 8) && hash.high64 == get(p + 8, 8);
    }

private:
    const uint8_t *entry(size_t key) const noexcept {
        const auto layer = key / (L::parts * L::experts);
        if (layer >= range_.count) return nullptr;
        return pages_[layer][key / L::parts % L::experts].data();
    }
    uint64_t physical(uint32_t relative, uint32_t ordinal) const noexcept {
        return payload() + (relative * per_layer_ + ordinal) * expert_bytes;
    }
    static uint64_t get(const uint8_t *src, unsigned n) noexcept {
        uint64_t value = 0;
        for (unsigned i = 0; i < n; ++i) value |= uint64_t(src[i]) << (8 * i);
        return value;
    }
    static uint32_t word(const uint8_t *src) noexcept { return uint32_t(get(src, 4)); }
    static void put(uint8_t *dst, uint64_t value, unsigned n) noexcept {
        for (unsigned i = 0; i < n; ++i) dst[i] = uint8_t(value >> (8 * i));
    }
    L range_;
    uint32_t per_layer_ = 0;
    uint64_t source_bytes_ = 0;
    Digest source_sha_{};
    std::unique_ptr<Directory[]> pages_;
};
} // namespace mca::llama
