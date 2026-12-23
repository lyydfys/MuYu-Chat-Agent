#pragma once

#include <algorithm>
#include <cstdint>

namespace mca::llm {

// Request-local outer loop for sustain-v1. The existing causal width
// controller estimates the value of a longer verified prefix; this loop
// budgets CPU participation, read-ahead and the permitted shapes. No
// proposal or target probabilities are altered here.
class MoeSustainControl {
public:
    void temperature(int reading) {
        if (reading < 0 || reading > 6) {
            cool_readings_ = 0; // unavailable is never a cooling event
            return;
        }
        if (level_ < 0 || reading >= level_) {
            if (reading > level_ && level_ >= 0) ++rises_;
            level_ = reading;
            cool_readings_ = 0;
        } else if (++cool_readings_ >= 3) {
            // Require three real polls, not three repeated snapshots.
            level_ = reading;
            cool_readings_ = 0;
        }
    }

    void step(uint64_t wall, uint64_t target, uint64_t wait, uint64_t misses,
              uint64_t recovered_parts, unsigned accepted, bool reclaimed) {
        if (reclaimed) quiet_ = 32;
        if (!wall || !target || target > wall || accepted > 7) return;
        const unsigned delivered = 1 + accepted;
        wall_ += wall;
        target_ += target;
        wait_ += std::min(wait, target);
        cold_ += misses - std::min(misses, recovered_parts / 3);
        tokens_ += delivered;
        if (quiet_) --quiet_;
        if (++steps_ < 8) return;

        // Compare like-sized windows by committed tokens, not draft
        // acceptance. Reserve full transfer parallelism for actual stalls.
        const double cost = double(wall_) / tokens_;
        const double blocked = double(wait_) / target_;
        const double cold = double(cold_) / tokens_;
        const bool slow = reference_ > 0. && cost > 1.20 * reference_;
        if (!reference_ || cost < reference_) reference_ = cost;
        else reference_ += .06 * (cost - reference_);
        if (blocked < .08 || (slow && blocked < .18)) {
            if (team_ > 2) --team_;
        } else if (blocked > .24 && team_ < 5) {
            ++team_;
        }
        // A temporary drop in delivery can be a topic change. Only curb
        // graph churn after two windows, and expire the guard on its own.
        slower_ = slow ? slower_ + 1 : 0;
        if (slower_ >= 2) {
            quiet_ = 24;
            slower_ = 0;
            ++brakes_;
        }
        want_hint_ = blocked >= .15 && cold >= 2.;
        steps_ = tokens_ = 0;
        wall_ = target_ = wait_ = cold_ = 0;
    }

    int cap(int maximum) const {
        const int allowed = level_ >= 4 ? 0 : level_ == 3 ? 2 : level_ == 2 ? 3 :
                            (level_ == 1 || quiet_) ? 5 : maximum;
        return std::min(maximum, allowed);
    }
    unsigned workers() const {
        if (level_ >= 4) return 0;
        if (level_ == 3) return 1;
        return std::min(team_, level_ == 2 ? 2u : level_ == 1 || quiet_ ? 3u : 5u);
    }
    bool lookahead() const { return want_hint_ && !quiet_ && level_ >= 0 && level_ <= 1; }
    bool guard() const { return quiet_ || level_ >= 1; }
    int level() const { return level_; }
    unsigned rises() const { return rises_; }
    unsigned brakes() const { return brakes_; }

private:
    int level_ = -1;
    unsigned team_ = 3, steps_ = 0, tokens_ = 0, quiet_ = 0, cool_readings_ = 0;
    unsigned rises_ = 0, brakes_ = 0, slower_ = 0;
    uint64_t wall_ = 0, target_ = 0, wait_ = 0, cold_ = 0;
    double reference_ = 0.;
    bool want_hint_ = false;
};

} // namespace mca::llm
