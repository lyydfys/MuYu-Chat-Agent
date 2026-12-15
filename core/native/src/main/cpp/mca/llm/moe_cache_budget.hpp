#pragma once

#include <algorithm>
#include <cstdint>
#include <fstream>
#include <string>

namespace mca::llama {

inline int64_t available_memory_mib() {
    std::ifstream info("/proc/meminfo");
    std::string key;
    while (info >> key) {
        if (key == "MemAvailable:") {
            int64_t kib = 0;
            if (info >> kib && kib > 0) return kib / 1024;
            break;
        }
        std::getline(info, key);
    }
    return 0;
}

// The user's load signature describes the ceiling. Pick the byte budget only
// after dense tensors have been allocated. Never resize a live graph's banks.
// Reserve space for concurrent mapped tensors and for reclaimable source pages,
// allowing another context attempt at a smaller budget on allocation failure.
inline int expert_budget_mib(int ceiling, int64_t available, int64_t window, int context, bool sidecar) {
    if (ceiling <= 0) return 0;
    const int64_t kv = std::max<int64_t>(128, (static_cast<int64_t>(context) + 31) / 32);
    const int64_t reserve = 1536 + kv + (sidecar ? 640 : 0);
    const int64_t mapped = window > 0 ? window - 512 - kv / 2 : ceiling;
    const int64_t host = available > 0 ? available - reserve : ceiling;
    const int64_t room = std::min(mapped, host);
    if (room >= ceiling) return ceiling;
    return static_cast<int>(std::min<int64_t>(ceiling, std::max<int64_t>(320, room / 64 * 64)));
}

inline int smaller_expert_budget(int current) {
    if (current <= 320) return 0;
    return std::max(320, current / 256 * 128);
}

} // namespace mca::llama
