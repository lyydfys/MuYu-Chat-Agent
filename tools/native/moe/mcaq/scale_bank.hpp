#pragma once
// Optional diagnostic scale bank. Authenticated against an independent digest
// and each original Q2_K matrix. Build before publishing any prepacked tiles.
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include <new>
#include <vector>

namespace mcaq {

class ScaleBank {
public:
    static constexpr size_t bytes = 344064;
    static constexpr size_t record = 36 + 4096*4;
    static constexpr size_t limit = 240;
    using Digest = std::array<uint8_t, 32>;

    template<class Hash, class Get>
    bool init(const uint8_t *data, size_t size, const Digest &trusted, Hash hash, Get source) {
        if (active() || !data || !size || size > limit*record || size % record ||
            hash(data, size) != trusted) return false;
        std::vector<uint8_t> matrices(size/record*bytes);
        std::vector<uint16_t> slots(40*256*3, 0);
        for (size_t n = 0; n < size/record; ++n) {
            const uint8_t *entry = data + n*record;
            const unsigned layer = entry[0], expert = entry[1], part = entry[2];
            if (entry[3] || layer >= 40 || part >= 3) return false;
            auto &slot = slots[index(layer,expert,part)];
            if (slot) return false;
            const auto *original = source(layer, expert, part);
            if (!original || std::memcmp(hash(original, bytes).data(), entry+4, 32)) return false;
            auto *dst = matrices.data() + n*bytes;
            std::memcpy(dst, original, bytes);
            for (size_t block = 0; block < 4096; ++block) {
                const uint8_t *s = entry + 36 + 4*block;
                if ((s[1] & 0x7c) == 0x7c || (s[3] & 0x7c) == 0x7c) return false;
                std::memcpy(dst + block*84 + 80, s, 4);
            }
            slot = uint16_t(n+1);
        }
        slots_.swap(slots);
        matrices_.swap(matrices);
        return true;
    }

    bool active() const noexcept { return !slots_.empty(); }
    size_t count() const noexcept { return matrices_.size()/bytes; }

    const uint8_t *lookup(unsigned layer, unsigned expert, unsigned part, const uint8_t *fallback) const noexcept {
        if (!active() || layer >= 40 || expert >= 256 || part >= 3) return fallback;
        const auto slot = slots_[index(layer,expert,part)];
        return slot ? matrices_.data() + (slot-1)*bytes : fallback;
    }

private:
    static size_t index(unsigned layer, unsigned expert, unsigned part) {
        return (layer*256 + expert)*3 + part;
    }
    std::vector<uint8_t> matrices_;
    std::vector<uint16_t> slots_;
};
} // namespace mcaq
