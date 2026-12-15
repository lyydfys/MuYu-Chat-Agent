#pragma once

#include <array>
#include <cstdint>
#include <cstring>
#include <string>

namespace mca::llama {

// Little-endian, expert-major. A sidecar can cover any contiguous subset
// of trunk layers. It has no effect on the original tensors or large batches.
struct MoeTileLayout {
    static constexpr uint32_t layers = 40;
    static constexpr uint32_t experts = 256;
    static constexpr uint32_t parts = 3;
    static constexpr uint32_t stride = 344064;
    static constexpr uint32_t header_bytes = 4096;
    static constexpr uint32_t width(uint32_t part) { return part == 2 ? 512 : 2048; }
    static constexpr uint32_t rows(uint32_t part) { return part == 2 ? 2048 : 512; }
    using Header = std::array<uint8_t, header_bytes>;

    static std::string name(uint32_t layer, uint32_t part) {
        constexpr const char *kinds[] = {"gate", "up", "down"};
        if (layer >= layers || part >= parts) return {};
        return "blk." + std::to_string(layer) + ".ffn_" + kinds[part] + "_exps.weight";
    }

    uint32_t first = 0;
    uint32_t count = 0;

    bool valid() const { return first < layers && count > 0 && count <= layers - first; }
    bool covers(uint32_t layer) const { return valid() && layer >= first && layer - first < count; }
    uint64_t size() const { return header_bytes + uint64_t(count) * experts * parts * stride; }

    uint64_t offset(uint32_t layer, uint32_t expert, uint32_t part) const {
        return header_bytes + ((uint64_t(layer - first) * experts + expert) * parts + part) * stride;
    }

    Header header() const {
        Header bytes{};
        std::memcpy(bytes.data(), "MCATQ2K1", 8);
        const uint32_t fields[] = {first, count, experts, parts, stride, header_bytes, 336, 256};
        for (uint32_t i = 0; i < 8; ++i) {
            for (int j = 0; j < 4; ++j) bytes[8 + i * 4 + j] = uint8_t(fields[i] >> (8 * j));
        }
        return bytes;
    }

    static MoeTileLayout parse(const Header &bytes, uint64_t length) {
        // Both fields must fit in the low byte. Canonical re-encoding also
        // rejects nonzero padding and unknown versions or quantizations.
        MoeTileLayout out{bytes[8], bytes[12]};
        if (!out.valid() || out.size() != length || bytes != out.header()) return {};
        return out;
    }
};

} // namespace mca::llama
