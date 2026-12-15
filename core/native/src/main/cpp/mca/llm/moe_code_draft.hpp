#pragma once

#include <algorithm>
#include <cstdint>
#include <vector>

namespace mca::llm {

// Request-local. Only copy a continuation of an exact suffix from the already
// committed part of this reply. The target sampler verifies every proposal.
// Keep the verification shape fixed between the two cached graph sizes.
class CodeDraft {
public:
    void propose(const std::vector<int32_t> &history, int32_t pending, long long completion,
                 int width, std::vector<int32_t> &out) {
        out.clear();
        if (cooldown_ > 0) {
            --cooldown_;
            return;
        }
        if (width < 1 || width > 8 || completion < 2) return;
        const int n = static_cast<int>(std::min<long long>({completion - 1, 4096,
                                                           static_cast<long long>(history.size())}));
        const int min_suffix = 4 + std::min(4, misses_) + (width > 2 ? 2 : 0);
        if (n < min_suffix + width) return;
        const int32_t *tokens = history.data() + history.size() - n;
        int best = min_suffix - 1;
        int continuation = -1;
        int votes = 0;
        int rival = 0;
        for (int end = n - width - 1; end >= best - 1; --end) {
            if (tokens[end] != pending) continue;
            int len = 1;
            while (len <= end && len < 24 && tokens[end - len] == tokens[n - len]) ++len;
            if (len < best || len < min_suffix) continue;
            if (len > best) {
                best = len;
                continuation = end + 1;
                votes = 1;
                rival = 0;
            } else if (std::equal(tokens + end + 1, tokens + end + 1 + width, tokens + continuation)) {
                ++votes;
            } else {
                ++rival;
            }
        }
        if (continuation < 0 || votes <= rival || (best < min_suffix + 2 && votes < 2)) return;
        out.assign(tokens + continuation, tokens + continuation + width);
    }

    void observe(int drafted, int accepted) {
        if (drafted <= 0) return;
        if (accepted == drafted) {
            misses_ = std::max(0, misses_ - 2);
        } else if (accepted * 2 < drafted) {
            misses_ = std::min(5, misses_ + 1);
            cooldown_ = (1 << misses_) - 1;
        }
    }

private:
    int misses_ = 0;
    int cooldown_ = 0;
};

} // namespace mca::llm
