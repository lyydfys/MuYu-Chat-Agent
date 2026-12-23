#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace mca::llm {

// One in-memory checkpoint per loaded pair, guarded by the engine mutex.
// Full sequence state includes attention KV, GDN and PLE history. DFlash2
// has already projected the prefix features into its own KV at this point.
class DFlashPrefix {
public:
    using Tokens = std::vector<int32_t>;
    static constexpr size_t budget = 96u << 20;

    static size_t boundary(size_t count, size_t threshold, size_t ubatch) {
        if (!threshold || count <= threshold || threshold > 512 || !ubatch) return 0;
        // Save only at an existing microbatch boundary. Leave at least one
        // prompt token to recompute the logits for the new sampler.
        const size_t limit = std::min(count - 1, std::max<size_t>(64, threshold));
        const size_t n = limit - limit % ubatch;
        return n >= threshold ? n : 0;
    }

    static bool extends(const Tokens &tokens, const Tokens &prefix, size_t threshold) {
        return threshold && prefix.size() >= threshold && prefix.size() < tokens.size() &&
               std::equal(prefix.begin(), prefix.end(), tokens.begin());
    }

    void clear() noexcept { *this = {}; }
    size_t size() const { return prefix_.size(); }
    size_t bytes() const { return data_.size() + size() * sizeof(int32_t); }
    bool matches(const Tokens &tokens, size_t threshold) const {
        return extends(tokens, prefix_, threshold);
    }

    template<class Write>
    bool capture(const Tokens &tokens, size_t n, size_t target, size_t draft, Write write) noexcept {
        clear();
        if (!n || n >= tokens.size() || n > 512 || !target || !draft) return false;
        const size_t available = budget - n * sizeof(int32_t);
        if (target >= available || draft > available - target) return false;
        try {
            data_.resize(target + draft);
            if (write(false, data_.data(), target) == target &&
                write(true, data_.data() + target, draft) == draft) {
                prefix_.assign(tokens.begin(), tokens.begin() + n);
                split_ = target;
                return true;
            }
        } catch (...) {
            // A cache miss must not turn a successful prefill into an error.
        }
        clear();
        return false;
    }

    template<class Read, class Check, class Reset>
    bool restore(Read read, Check check, Reset reset) {
        if (!size()) return false;
        const size_t draft = data_.size() - split_;
        try {
            if (read(false, data_.data(), split_) == split_ &&
                read(true, data_.data() + split_, draft) == draft && check(size())) return true;
        } catch (...) {}
        clear();
        reset(); // never let a partially restored pair reach decode
        return false;
    }

private:
    Tokens prefix_;
    std::vector<uint8_t> data_;
    size_t split_ = 0;
};

} // namespace mca::llm
