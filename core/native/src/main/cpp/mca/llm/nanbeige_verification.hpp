#pragma once

#include <algorithm>
#include <cmath>
#include <limits>

namespace mca::llm {

// Only uncommitted rows can be replayed in a streaming session. The first 48
// tokens anchor the two caches before a fenced code completion can speculate.
struct NanbeigeVerification {
    static constexpr int anchor = 48;
    bool enabled = false;
    bool code = false;
    int proposals = 0;
    int repairs = 0;
    int rows = 8;

    int choose(int allowed, int committed) const {
        if (!code || committed < anchor) return 0;
        return std::min(allowed, rows - 1);
    }

    void observe(int delivered) {
        if (++proposals < 4 || repairs) return;
        if (delivered <= rows / 2) rows = 4;
        else if (delivered >= rows - 1) rows = 8;
    }

    void repair(int committed) {
        ++repairs;
        rows = 8;
        if (committed <= anchor + 16 || repairs >= 2) code = false;
    }

    static bool uncertain(const float *logits, int count, bool boundary, int &best) {
        if (!logits || count < 2) return true;
        float first = -std::numeric_limits<float>::infinity(), second = first;
        for (int i = 0; i < count; ++i) {
            const float value = logits[i];
            if (std::isnan(value)) return true;
            if (value > first) {
                second = first;
                first = value;
                best = i;
            } else if (value > second) {
                second = value;
            }
        }
        return !std::isfinite(first) || first - second <= (boundary ? 0.60f : 0.35f);
    }
};

} // namespace mca::llm
