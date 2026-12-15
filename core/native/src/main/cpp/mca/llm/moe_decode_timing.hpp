#pragma once

#include <chrono>
#include <cstdint>

namespace mca::llm {

// One generation, under the same engine lock that owns decode and snapshots.
// Gaps include all client work and scheduling between calls. Sampling can
// include a wait for asynchronous logits from the preceding forward pass.
struct MoeDecodeTiming {
    std::uint64_t calls = 0;
    std::uint64_t active_us = 0;
    std::uint64_t gap_us = 0;
    std::uint64_t sample_us = 0;
    std::uint64_t target_us = 0;
    std::uint64_t draft_us = 0;
    std::uint64_t inject_us = 0;
    std::uint64_t rollback_us = 0;
    std::uint64_t previous_end = 0;
    std::uint64_t width_switches = 0;
    std::uint64_t switch_excess_us = 0;
    std::uint64_t width_steps[8]{};
    int thermal = -1;
};

// The sampler can wait on async work. Attribute wall time to the API call
// that waited for it without adding device barriers to the decode loop.
class MoePhaseTiming {
public:
    explicit MoePhaseTiming(MoeDecodeTiming *stats) : stats_(stats) {
        if (stats_) start_ = Clock::now();
    }

    void finish(std::uint64_t MoeDecodeTiming::*field) {
        if (!stats_) return;
        const auto now = Clock::now();
        stats_->*field += std::chrono::duration_cast<std::chrono::microseconds>(now - start_).count();
        start_ = now;
    }

private:
    using Clock = std::chrono::steady_clock;
    MoeDecodeTiming *stats_;
    Clock::time_point start_{};
};

class MoeDecodeCall {
public:
    explicit MoeDecodeCall(MoeDecodeTiming *stats) : stats_(stats), start_(stats ? now() : 0) {
        if (!stats_) return;
        ++stats_->calls;
        if (stats_->previous_end) stats_->gap_us += start_ - stats_->previous_end;
    }

    void sampled() {
        if (stats_) stats_->sample_us += now() - start_;
    }
    void begin_target() {
        if (stats_) target_start_ = now();
    }
    void end_target() {
        if (stats_) stats_->target_us += now() - target_start_;
    }

    ~MoeDecodeCall() {
        if (!stats_) return;
        stats_->previous_end = now();
        stats_->active_us += stats_->previous_end - start_;
    }

    MoeDecodeCall(const MoeDecodeCall &) = delete;
    MoeDecodeCall &operator=(const MoeDecodeCall &) = delete;

private:
    static std::uint64_t now() {
        return std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::steady_clock::now().time_since_epoch()).count();
    }

    MoeDecodeTiming *stats_;
    std::uint64_t start_;
    std::uint64_t target_start_ = 0;
};

} // namespace mca::llm
