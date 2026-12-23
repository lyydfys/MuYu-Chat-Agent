#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace mca::llm {

// Request-local proposal. A match must cover the pending token and have a
// complete continuation in committed output. The prompt is never copied.
class DraftHistory {
public:
    static constexpr unsigned feature = 0x2;
    static constexpr int window = 4096;
    static constexpr int max_match = 48;

    void begin(size_t prompt_size) {
        start_ = prompt_size;
        cooldown_ = 0;
        pending_width_ = 0;
        copies_ = 0;
        copied_ = 0;
        accepted_ = 0;
    }

    bool propose(const std::vector<int32_t> &history, int32_t pending, int width, int vocab,
                 std::vector<int32_t> &out) {
        pending_width_ = 0;
        if (cooldown_ > 0) {
            --cooldown_;
            return false;
        }
        if (history.size() <= start_ || !out.empty() || width < 1 || width > 7 ||
            pending < 0 || pending >= vocab) return false;
        const int n = int(std::min<size_t>(history.size() - start_, window));
        const int minimum = 4 + width;
        if (n < minimum + width) return false;
        const int32_t *tokens = history.data() + history.size() - n;
        int best = minimum - 1;
        const int32_t *next = nullptr;
        for (int end = n - 1 - width; end >= best; --end) {
            if (tokens[end] != pending) continue;
            int length = 1;
            while (length <= end && length < max_match &&
                   tokens[end - length] == tokens[n - length]) ++length;
            if (length > best) {
                best = length;
                next = tokens + end + 1;
            }
        }
        if (!next) return false;
        // Count support for the winning continuation independent of scan order.
        // A competing continuation within two tokens of the best is ambiguous.
        int votes = 0;
        for (int end = n - 1 - width; end >= minimum - 1; --end) {
            if (tokens[end] != pending) continue;
            const bool same = std::equal(next, next + width, tokens + end + 1);
            const int preceding = (same ? minimum : std::max(minimum, best - 2)) - 1;
            if (end < preceding || !std::equal(tokens + end - preceding, tokens + end,
                                                tokens + n - preceding)) continue;
            if (!same) return false;
            ++votes;
        }
        if (best < minimum + 4 && votes < 2) return false;
        for (int i = 0; i < width; ++i) if (next[i] < 0 || next[i] >= vocab) return false;
        out.assign(next, next + width);
        pending_width_ = width;
        ++copies_;
        copied_ += unsigned(width);
        return true;
    }

    bool accept(int accepted) {
        if (!pending_width_) return false;
        accepted_ += unsigned(std::max(0, std::min(accepted, pending_width_)));
        // A false match at a branch should not force another copy immediately.
        if (accepted < pending_width_) cooldown_ = accepted == 0 ? 8 : 2;
        pending_width_ = 0;
        return true;
    }

    unsigned copies() const { return copies_; }
    unsigned copied() const { return copied_; }
    unsigned accepted() const { return accepted_; }

private:
    size_t start_ = size_t(-1);
    int cooldown_ = 0;
    int pending_width_ = 0;
    unsigned copies_ = 0;
    unsigned copied_ = 0;
    unsigned accepted_ = 0;
};

} // namespace mca::llm
