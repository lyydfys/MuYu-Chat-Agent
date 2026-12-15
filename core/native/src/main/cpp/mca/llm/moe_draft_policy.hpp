#pragma once

#include <algorithm>
#include <array>
#include <cstdint>

namespace mca::llm {

// A request-local controller. Choose an action before sampling a proposal.
// Width 0 still injects the committed anchor into the draft KV. The upper
// bound remains the user-selected value and the model's rollback window.
class MoeDraftPolicy {
public:
    struct Counters {
        uint64_t upload_bytes = 0;
        uint64_t plan_us = 0;
        // Android thermal service: -1 unknown, 2 moderate, 3 severe.
        int thermal = -1;
    };

    static constexpr int limit = 7;
    static constexpr unsigned window = 48;

    void reset(int maximum, bool enable) {
        *this = {};
        if (!enable || maximum < 2 || maximum > limit) return;
        ceiling_ = maximum;
        best_ = width_ = std::min(3, maximum);
    }

    bool enabled() const { return ceiling_ > 0; }
    int choose(int allowed) const { return enabled() ? std::min(width_, allowed) : allowed; }
    bool due() const { return enabled() && (!initialized_ || steps_ >= window); }
    unsigned switches() const { return switches_; }
    int width() const { return width_; }
    uint64_t switch_us() const { return switch_us_; }

    // The first step after changing graph shape can pay planning/resize
    // costs. Include it in the observed time and amortize switches by using
    // a fixed window. Do not learn from shortened terminal batches.
    void observe(int width, unsigned accepted, uint64_t elapsed_us, uint64_t target_us) {
        if (!initialized_ || width != width_ || accepted > unsigned(width) || !elapsed_us) return;
        if (steps_ == 0 && switched_) first_us_ = elapsed_us;
        elapsed_ += elapsed_us;
        target_ += target_us;
        committed_ += 1 + accepted;
        ++steps_;
    }

    void update(Counters now) {
        if (!due()) return;
        if (!initialized_) {
            initialized_ = true;
            before_ = now;
            best_ = std::min(width_, thermal_cap(now.thermal));
            switch_to(best_);
            return;
        }
        const double average = double(elapsed_) / steps_;
        const double first_extra = std::max(0., double(first_us_) - average);
        switch_us_ += uint64_t(first_extra);
        const double plan = delta(now.plan_us, before_.plan_us) / double(steps_);
        const double uploads = delta(now.upload_bytes, before_.upload_bytes) / (1048576. * committed_);
        const double accepted = width_ > 0 ? double(committed_ - steps_) / (width_ * steps_) : 0.;
        const double cost = double(elapsed_) / committed_;
        auto &record = history_[width_];
        record.cost = record.seen ? .33 * record.cost + .67 * cost : cost;
        record.bytes = uploads;
        record.seen = ++rounds_;
        // A large new graph overhead or sustained memory traffic raises the
        // evidence needed for another change, without counting costs twice.
        const bool expensive = first_extra > average * .5 || plan > average * .05;
        const bool heavy = uploads > 64. && target_ > .8 * elapsed_;
        const double margin = expensive ? .08 : .035;
        const int cap = thermal_cap(now.thermal);
        if (best_ > cap) best_ = cap;
        if (width_ <= cap && (width_ == best_ || !history_[best_].seen ||
                rounds_ - history_[best_].seen > 6 ||
                record.cost < history_[best_].cost * (1. - margin))) {
            best_ = width_;
        }
        int next = best_;
        if (width_ > cap) {
            next = cap;
        } else if (width_ == best_) {
            const bool weak = width_ && accepted < .30;
            const bool slow = width_ && accepted < .48 && heavy;
            const bool strong = accepted >= (heavy ? .69 : .56) && !expensive;
            const int direction = (weak || slow) ? -1 : (strong || !width_) ? 1 : 0;
            const int probe = std::clamp(width_ + direction, 0, cap);
            const auto &candidate = history_[probe];
            // A window without drafts has no acceptance signal. Probe one
            // token at the next safe boundary instead of waiting for six
            // single-token windows before detecting a return to code.
            if (probe != width_ && (!width_ || !candidate.seen || rounds_ - candidate.seen >= 6 ||
                    candidate.cost < record.cost * (1. - margin) || weak ||
                    (direction < 0 && candidate.bytes < .75 * uploads && candidate.cost <= cost))) {
                next = probe;
            } else if (width_ && !expensive && rounds_ % 8 == 0 && accepted < .56) {
                next = width_ - 1;
            }
        }
        before_ = now;
        steps_ = committed_ = 0;
        target_ = elapsed_ = first_us_ = 0;
        switch_to(next);
    }

private:
    static uint64_t delta(uint64_t end, uint64_t start) { return end > start ? end - start : 0; }
    int thermal_cap(int status) const {
        return std::min(ceiling_, status >= 4 ? 0 : status >= 3 ? 2 : status == 2 ? 3 : limit);
    }
    void switch_to(int width) {
        switched_ = width != width_;
        if (switched_) ++switches_;
        width_ = width;
    }
    struct Record {
        double cost = 0, bytes = 0;
        unsigned seen = 0;
    };
    std::array<Record, limit + 1> history_{};
    Counters before_;
    uint64_t target_ = 0, elapsed_ = 0, first_us_ = 0, switch_us_ = 0;
    unsigned steps_ = 0, committed_ = 0, rounds_ = 0, switches_ = 0;
    int ceiling_ = 0, best_ = 0, width_ = 0;
    bool initialized_ = false, switched_ = false;
};

} // namespace mca::llm
