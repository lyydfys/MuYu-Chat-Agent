#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>

namespace mca::llama::lco_window {

constexpr int experts = 160;
constexpr int layers = 27;
constexpr std::size_t mib = 1u << 20;
constexpr std::size_t plane = 450560;
constexpr std::size_t stride = 3 * plane;
// Each of the three HTP banks has one padded slot and a guard page.
constexpr std::size_t bank_bytes = (experts + 1) * stride + 3 * 4096;
constexpr std::size_t max_bytes = layers * bank_bytes;

struct Plan {
    int resident = 0;
    std::size_t shared = 0;
};

// Preserve a useful demand cache for the prefix when the tail cannot
// cover every layer. The original cache owner still handles those misses.
inline Plan plan(std::size_t bytes) {
    if (bytes >= max_bytes) return {layers, 0};
    constexpr auto minimum = 4 * bank_bytes;
    if (bytes < minimum + bank_bytes) return {0, bytes};
    const int count = int((bytes - minimum) / bank_bytes);
    return {count, bytes - count * bank_bytes};
}

inline int budget(int ceiling, std::int64_t available, int context, bool draft) {
    if (ceiling <= 4096 || context <= 0 || context > 16384) return 0;
    const auto reserve = 1536 + std::max(128, (context + 31) / 32) + (draft ? 640 : 0);
    constexpr int minimum = int((5 * bank_bytes + mib - 1) / mib);
    if (available < reserve + minimum) return 0;
    constexpr int full = int((max_bytes + mib - 1) / mib);
    return int(std::min<std::int64_t>({available - reserve, ceiling, full}));
}

// LES1 interleaves projections per expert. Each source pointer already
// includes its projection offset. Never bulk-copy a strided tensor.
template<class Stop, class Pack>
bool populate(Stop stop, Pack pack) {
    for (int expert = 0; expert < experts; ++expert) {
        if (stop()) return false;
        for (int part = 0; part < 3; ++part) {
            pack(part, expert * stride, expert * plane, plane);
        }
    }
    return true;
}

} // namespace mca::llama::lco_window
