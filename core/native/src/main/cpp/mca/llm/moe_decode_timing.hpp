#pragma once

#include <algorithm>
#include <chrono>
#include <cstdint>
#if defined(MCA_Q4_LAB) && defined(__ANDROID__)
#include <sys/resource.h>
#endif

namespace mca::llm {

// Diagnostic process counters at phase boundaries, never on each token.
// Linux inblock is per-process block I/O, not a device wear measurement.
struct MoeProcessUsage {
    std::uint64_t minor_faults = 0, major_faults = 0, input_blocks = 0;
    std::uint64_t user_us = 0, kernel_us = 0;
    bool valid = false;

    static MoeProcessUsage capture() {
#if defined(MCA_Q4_LAB) && defined(__ANDROID__)
        rusage usage{};
        if (getrusage(RUSAGE_SELF, &usage) == 0) {
            auto us = [](timeval t) { return std::uint64_t(t.tv_sec) * 1000000 + t.tv_usec; };
            return {std::uint64_t(usage.ru_minflt), std::uint64_t(usage.ru_majflt),
                    std::uint64_t(usage.ru_inblock), us(usage.ru_utime), us(usage.ru_stime), true};
        }
#endif
        return {};
    }

    MoeProcessUsage since(const MoeProcessUsage &before) const {
        if (!valid || !before.valid || minor_faults < before.minor_faults ||
                major_faults < before.major_faults || input_blocks < before.input_blocks ||
                user_us < before.user_us || kernel_us < before.kernel_us) return {};
        return {minor_faults - before.minor_faults, major_faults - before.major_faults,
                input_blocks - before.input_blocks, user_us - before.user_us,
                kernel_us - before.kernel_us, true};
    }
};

// Context counters are cumulative, including prior requests and prefill.
// Only expose a phase when both of its boundaries were captured.
struct MoeTraffic {
    std::uint64_t hits = 0, misses = 0, bytes = 0, wait_us = 0, plan_us = 0;
    bool valid = false;

    template<typename Counters>
    static MoeTraffic capture(const Counters &c) {
        return {c.hits, c.misses, c.upload_bytes, c.transfer_wait_us, c.plan_us, true};
    }

    MoeTraffic since(const MoeTraffic &before) const {
        if (!valid || !before.valid || hits < before.hits || misses < before.misses ||
                bytes < before.bytes || wait_us < before.wait_us || plan_us < before.plan_us) return {};
        return {hits - before.hits, misses - before.misses, bytes - before.bytes,
                wait_us - before.wait_us, plan_us - before.plan_us, true};
    }
};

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
    bool io_adaptive = false;
    bool sustain = false;
    unsigned thermal_rises = 0, sustain_brakes = 0;
    int thermal_guard = -1;
    std::uint64_t proposal_tokens = 0;
    std::uint64_t trimmed_steps = 0;
    std::uint64_t trimmed_tokens = 0;
    std::uint64_t io_observations = 0;
    std::uint64_t io_fallbacks = 0;
    // Value read from the actual target sampler for rejection sampling.
    // -1 means this request has not proposed a stochastic block.
    std::int64_t sampler_seed = -1;
    MoeTraffic before_prefill, before_decode, after_decode;
    MoeProcessUsage usage_prefill_start, usage_decode_start, usage_snapshot;
    std::uint64_t width_steps[8]{};
    int thermal = -1;
    int previous_width = -1;

    // Count the widths actually verified, including early ends and changes
    // within one policy window. Excess time is a separate policy estimate.
    void observe_width(int width, int proposed = -1) {
        if (width < 0 || width >= 8) return;
        proposal_tokens += std::max(width, proposed);
        if (proposed > width) {
            ++trimmed_steps;
            trimmed_tokens += proposed - width;
        }
        if (previous_width >= 0 && previous_width != width) ++width_switches;
        ++width_steps[width];
        previous_width = width;
    }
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
