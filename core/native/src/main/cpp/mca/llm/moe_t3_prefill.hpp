#pragma once

#include "t3_prompt.hpp"

namespace mca::llama {

// One owner per cache. Bank geometry and fence support are checked at load.
class MoeT3Prefill final {
    bool enabled_ = false;
    T3Prompt prompt_;

public:
    static constexpr size_t h4_stride = 2048 * 512 / 32 * 18;
    static constexpr size_t h4_layers = 27;
    static constexpr size_t h4_experts = 160;

    bool configure(bool ready, size_t layers, const MoeTransferPool &pool, bool h4 = false) {
        prompt_.set_stride(h4 ? h4_stride : MoeTileLayout::stride);
        enabled_ = ready && layers == (h4 ? h4_layers : MoeTileLayout::layers) && pool.workers() != 0;
        return enabled_;
    }

    bool enabled() const { return enabled_; }
    const T3Prompt &stats() const { return prompt_; }

    // Evaluate the current microbatch each time. All-logits verification
    // (including widths above seven) must keep its original scheduling.
    bool use(int64_t tokens, uint32_t outputs, size_t misses, bool cpu) const {
        return enabled_ && tokens > 8 && outputs < tokens && misses && !cpu;
    }

    void bulk(MoeTransferPool &pool, MoeTransferPool::Segment *jobs, size_t count,
              size_t misses, bool rolling) {
        if (rolling) {
            if (count == misses * MoeTileLayout::parts && prompt_.submit(pool, jobs, count)) return;
            ++prompt_.fallback;
        }
        pool.submit(jobs, count);
    }
};

} // namespace mca::llama
