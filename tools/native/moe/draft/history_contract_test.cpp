#include "moe_draft_history.hpp"

#include <cstdint>
#include <vector>

namespace {

std::vector<int32_t> fixture(int width, int second_context) {
    const int minimum = 4 + width;
    std::vector<int32_t> context;
    for (int i = 0; i < minimum + 2; ++i) context.push_back(1000 + i);
    constexpr int32_t pending = 77;
    std::vector<int32_t> continuation;
    for (int i = 0; i < width; ++i) continuation.push_back(2000 + i);

    std::vector<int32_t> history = context;
    history.push_back(pending);
    history.insert(history.end(), continuation.begin(), continuation.end());
    for (int i = 0; i < width + 2; ++i) history.push_back(3000 + i);
    history.insert(history.end(), context.end() - second_context, context.end());
    history.push_back(pending);
    history.insert(history.end(), continuation.begin(), continuation.end());
    history.insert(history.end(), context.begin(), context.end());
    return history;
}

bool proposes(int width, int second_context) {
    mca::llm::DraftHistory history;
    history.begin(0);
    std::vector<int32_t> proposal;
    return history.propose(fixture(width, second_context), 77, width, 4096, proposal);
}

} // namespace

int main() {
    for (int width = 1; width <= 7; ++width) {
        const int minimum = 4 + width;
        // A second occurrence one token below the required context must not
        // count as a confidence vote for a single stronger occurrence.
        if (proposes(width, minimum - 2)) return 1;
        // Two occurrences with complete minimum-length context may authorize
        // a short match, matching the offline reference selector.
        if (!proposes(width, minimum - 1)) return 2;
    }
    return 0;
}
