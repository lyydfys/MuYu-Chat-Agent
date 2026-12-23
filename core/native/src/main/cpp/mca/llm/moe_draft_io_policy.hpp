#pragma once

#include "moe_draft_horizon.hpp"
#include "moe_sustain_control.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

namespace mca::llm {

struct MoeDraftCounters {
    uint64_t upload_bytes = 0;
    uint64_t plan_us = 0;
    // Android thermal service. -1 unknown, 2 moderate, 3 severe.
    int thermal = -1;
    uint64_t misses = 0;
    uint64_t upload_us = 0;
    uint64_t hits = 0;
    uint64_t victim_projection_hits = 0;
    uint64_t transfer_wait_us = 0;
    uint64_t page_shrinks = 0;
};

// joint-v2. One request, one controller, one outstanding verification.
// The outer action selects the next DFlash block before any draws. Within
// that block the verifier may stop after 3 or 5 proposals. It must admit
// row j BEFORE consulting the sampled token in that row. The draft's q and
// the target rejection sampler remain unchanged.
class MoeDraftIoPolicy {
public:
    static constexpr int limit = 7;

    struct Confidence {
        // For each position, mean over the distribution BEFORE its draw,
        // and estimated conditional acceptance AFTER observing the draw.
        std::array<double, limit> before{}, after{};
        int rows = 0;

        // Called only for a complete block of normalized, validated rows.
        template<typename Row>
        void append(int token, const Row &row) {
            if (rows >= limit) return;
            for (const auto &candidate : row) {
                const double p = DraftHorizon::conditional(candidate.p);
                before[rows] += candidate.p * p;
                if (candidate.id == token) after[rows] = p;
            }
            ++rows;
        }
    };

    void reset(int maximum, bool sustain = false) {
        *this = {};
        if (maximum < 2 || maximum > limit) return;
        maximum_ = maximum;
        sustain_ = sustain;
        cap_ = maximum;
        width_ = std::min(maximum, 5);
    }

    bool enabled() const { return maximum_ > 0; }
    int width() const { return width_; }
    unsigned observations() const { return observations_; }
    unsigned fallbacks() const { return fallbacks_; }
    unsigned switches() const { return switches_; }
    uint64_t switch_us() const { return switch_us_; }
    bool due() const { return enabled() && (!anchored_ || pending_.ready); }
    bool needs_thermal() const { return !anchored_ || (ticks_ + 1) % (sustain_ ? 8 : 16) == 0; }
    const MoeSustainControl *sustain() const { return sustain_ ? &control_ : nullptr; }

    void observe(int proposed, int verified, unsigned accepted, uint64_t wall_us,
                 uint64_t target_us, const Confidence &confidence) {
        if (!anchored_ || pending_.ready) return;
        // Record even a clipped step as a boundary. Its traffic must never
        // leak into the next complete observation.
        pending_ = {true, proposed, verified, accepted, wall_us, target_us, confidence};
    }

    // A snapshot is taken before the first proposal (after prefill), then
    // once at each completed step. Thermal polling is less frequent.
    void update(MoeDraftCounters now) {
        if (!due()) return;
        if (sustain_) {
            if (needs_thermal()) control_.temperature(now.thermal);
            if (anchored_ && pending_.proposed == width_ && pending_.verified >= 1 &&
                pending_.verified <= width_ && pending_.accepted <= unsigned(pending_.verified) &&
                now.misses >= before_.misses && now.transfer_wait_us >= before_.transfer_wait_us &&
                now.victim_projection_hits >= before_.victim_projection_hits) {
                control_.step(pending_.wall, pending_.target,
                        now.transfer_wait_us - before_.transfer_wait_us, now.misses - before_.misses,
                        now.victim_projection_hits - before_.victim_projection_hits,
                        pending_.accepted, now.page_shrinks > before_.page_shrinks);
            }
        }
        const int cap = sustain_ ? control_.cap(maximum_) : std::min(maximum_, now.thermal >= 4 ? 0 :
                now.thermal == 3 ? 2 : now.thermal == 2 ? 3 : maximum_);
        if (anchored_) {
            ++ticks_;
            if (cap == cap_ && width_ > 0) ingest(now);
        }
        if (cap != cap_) {
            cap_ = cap;
            clear_estimates();
            select(std::min(cap_, 5));
        }
        pending_ = {};
        anchored_ = true;
        before_ = now;
    }

    int verify_width(int proposed, const Confidence &confidence) const {
        if (!ready() || cooldown_ || proposed != width_ || proposed < 5 ||
                confidence.rows != proposed) return proposed;
        double survival = 1.;
        for (int i = 0; i < proposed; ++i) {
            // i rows have been admitted. Row i's distribution can depend
            // on their draws. Its own draw and all later rows are hidden.
            if (i == 3 || i == 5) {
                const int next = std::min(i + 2, proposed);
                const double first = survival * calibrated(i, confidence.before[i]);
                const double benefit = first * (next > i + 1 ? 1. + conditional(i + 1) : 1.);
                const double cost = verify_cost(next) - verify_cost(i) +
                        switch_penalty(next) - switch_penalty(i);
                // Avoid repeated shape flips on near ties. Both the shape
                // and the confidence threshold exclude the current draw.
                const double margin = sustain_ ? (control_.guard() ? .045 : .02) * wall_ : 0.;
                if (benefit * token_cost() + margin < cost) return i;
            }
            survival *= calibrated(i, confidence.after[i]);
        }
        return proposed;
    }

private:
    struct Step {
        bool ready = false;
        int proposed = 0, verified = 0;
        unsigned accepted = 0;
        uint64_t wall = 0, target = 0;
        Confidence confidence;
    };

    struct Position {
        double trials = 0., successes = 0., bias = 0., scores = 0.;
    };

    struct Shape {
        double work = 0., misses = 0.;
        unsigned count = 0, last = 0;
    };

    // Discard the first two timings after a cold start or discontinuity.
    // The following short window is long enough to amortize a graph change
    // without holding an expensive shape throughout a whole paragraph.
    static constexpr unsigned warmup = 2, period = 8;
    static constexpr double decay = .94;
    static double blend(double a, double b, double weight) { return a + weight * (b - a); }
    static double work_scale(int k) { return 1. + .05 * k; }
    bool ready() const { return samples_ >= warmup + period; }
    double token_cost() const { return wall_ / std::max(1., delivery_); }

    void clear_estimates() {
        samples_ = 0;
        positions_ = {};
        shapes_ = {};
        previous_ = -1;
        work_ = misses_ = service_ = other_ = delivery_ = wall_ = penalty_ = 0.;
        proposal_value_ = 0.;
        scored_ = trims_ = 0;
        window_us_ = window_tokens_ = 0;
        baseline_ = 0.;
        slower_ = cooldown_ = 0;
        streak_ = 0;
    }

    void select(int next) {
        if (next != width_) ++switches_;
        width_ = next;
    }

    void ingest(const MoeDraftCounters &now) {
        const auto &s = pending_;
        if (s.proposed != width_ || s.verified < 1 || s.verified > width_ ||
                s.accepted > unsigned(s.verified)) return;
        if (now.hits < before_.hits || now.misses < before_.misses ||
                now.transfer_wait_us < before_.transfer_wait_us || now.plan_us < before_.plan_us ||
                (now.hits == before_.hits && now.misses == before_.misses) ||
                !s.target || s.target > s.wall) {
            // Counters reset or unavailable. Use the caller's static
            // width until a fresh series of observations is available.
            clear_estimates();
            select(cap_);
            return;
        }
        ++observations_;
        ++samples_;
        const double misses = double(now.misses - before_.misses);
        const double wait = misses > 0. ?
                double(std::min(now.transfer_wait_us - before_.transfer_wait_us, s.target)) : 0.;
        learn_acceptance();
        if (samples_ <= warmup) return;
        window_us_ += s.wall;
        window_tokens_ += 1 + s.accepted;
        learn_cost(misses, wait, double(now.plan_us - before_.plan_us));
        if (s.confidence.rows == s.proposed) {
            ++scored_;
            trims_ += s.proposed > s.verified;
            // Value of the option to try a wider block, retaining the
            // ability to truncate it when the prefix is uncertain.
            const int next = wider();
            if (next > width_) {
                double p = 1.;
                for (int i = 0; i < width_; ++i) p *= calibrated(i, s.confidence.after[i]);
                double extra = p * conditional(width_);
                if (next > width_ + 1) extra *= 1. + conditional(width_ + 1);
                proposal_value_ += std::max(0., extra * token_cost() -
                        (verify_cost(next) - verify_cost(width_)));
            }
        }
        if ((samples_ - warmup) % period == 0) {
            if (!fallback()) plan();
            window_us_ = window_tokens_ = 0;
            proposal_value_ = 0.;
            scored_ = trims_ = 0;
        }
    }

    // Compare delivered tokens, including graph changes, with the most
    // recent full, untrimmed reference block on this request. Two slow
    // windows in a row suspend both widening and trimming. Re-measure
    // the reference after the workload changes before considering a retry.
    bool fallback() {
        const int reference = std::min(5, cap_);
        const double actual = double(window_us_) / window_tokens_;
        if (width_ == reference && !trims_) {
            baseline_ = actual;
            slower_ = 0;
        } else if (baseline_ > 0. && actual > 1.12 * baseline_) {
            ++slower_;
        } else {
            slower_ = 0;
        }
        if (cooldown_) {
            --cooldown_;
            return true;
        }
        if (slower_ < 2) return false;
        ++fallbacks_;
        slower_ = 0;
        cooldown_ = 2;
        streak_ = 0;
        select(reference);
        return true;
    }

    void learn_acceptance() {
        const auto &s = pending_;
        for (int i = 0; i < limit; ++i) {
            auto &pos = positions_[i];
            pos.trials *= decay;
            pos.successes *= decay;
            pos.bias *= decay;
            pos.scores *= decay;
            // Positions after the first rejection were never tried.
            if (i >= s.verified || unsigned(i) > s.accepted) continue;
            const double accepted = unsigned(i) < s.accepted ? 1. : 0.;
            pos.trials += 1.;
            pos.successes += accepted;
            if (s.confidence.rows == s.proposed) {
                pos.bias += accepted - s.confidence.after[i];
                pos.scores += 1.;
            }
        }
    }

    double calibrated(int i, double score) const {
        const auto &p = positions_[i];
        return std::clamp(score + p.bias / (16. + p.scores), .01, .998);
    }

    double conditional(int i) const {
        // Pool only *reached* positions as a weak prior for sparse tails.
        double success = 3., trials = 4.;
        for (const auto &p : positions_) {
            success += p.successes;
            trials += p.trials;
        }
        const auto &p = positions_[i];
        return (p.successes + 3. * success / trials) / (p.trials + 3.);
    }

    void learn_cost(double misses, double wait, double plan) {
        const auto &s = pending_;
        const int k = s.verified;
        auto &shape = shapes_[k];
        const double weight = 1. / std::min(12u, samples_ - warmup);
        // Target wall already contains the exposed wait. Never add upload
        // time (which also counts preparation and overlapping transfers).
        double work = s.target - wait;
        if (previous_ >= 0 && previous_ != k && work_ > 0.) {
            const double baseline = shape.count ? shape.work : work_ * work_scale(k);
            const double excess = std::clamp(std::max(plan, work - baseline), 0.,
                                             std::min(work, .25 * s.wall));
            penalty_ = blend(penalty_, excess, .25);
            switch_us_ += uint64_t(excess);
            work -= excess;
        }
        previous_ = k;
        const double shape_weight = 1. / std::min(8u, ++shape.count);
        shape.work = blend(shape.work, work, shape_weight);
        shape.misses = blend(shape.misses, misses, shape_weight);
        shape.last = samples_;
        work_ = blend(work_, work / work_scale(k), weight);
        // The global pool has no fixed per-layer window cliff. Estimate
        // its demand growth per verification row and learn the actual
        // nonlinear union separately for each recently observed shape.
        misses_ = blend(misses_, misses / (k + 1.), weight);
        if (misses > 0.) service_ = blend(service_, wait / misses, weight);
        other_ = blend(other_, double(s.wall - s.target), weight);
        delivery_ = blend(delivery_, 1. + s.accepted, weight);
        wall_ = blend(wall_, double(s.wall), weight);
    }

    double verify_cost(int k) const {
        const auto &shape = shapes_[k];
        const double evidence = !shape.count ? 0. :
                std::min(.75, shape.count / (shape.count + 3.)) /
                        (1. + (samples_ - shape.last) / 24.);
        const double demand = blend(misses_ * (k + 1), shape.misses, evidence);
        return blend(work_ * work_scale(k), shape.work, evidence) + service_ * demand;
    }

    double switch_penalty(int k) const {
        return k == previous_ ? 0. : std::max(.012 * wall_, penalty_);
    }

    int wider() const { return std::min(cap_, width_ < 3 ? 3 : width_ < 5 ? 5 : 7); }
    double expected_cost(int k) const {
        double n = 1., survival = 1.;
        for (int i = 0; i < k; ++i) {
            survival *= conditional(i);
            n += survival;
        }
        return (verify_cost(k) + other_ + switch_penalty(k) / period) / n;
    }

    void plan() {
        if (cap_ < 2) return;
        // Even a width-three user cap can be I/O bound. Compare the
        // exposed stall with committed progress, never a sampled draft ID.
        if (width_ <= 3 && service_ * misses_ * (width_ + 1) > .45 * wall_ &&
                delivery_ < 1.6 && width_ > 1 && expected_cost(1) < .90 * expected_cost(width_)) {
            select(1);
            streak_ = 0;
            return;
        }
        if (width_ == cap_ && cap_ <= 3) return;
        const int up = wider();
        const int down = width_ > 5 ? 5 : std::min(3, width_);
        const double current = expected_cost(width_);
        const double gain = (current - expected_cost(up)) / current;
        const double saving = (current - expected_cost(down)) / current;
        // A wide DFlash block has a small extra draft cost but can still
        // verify just its prefix. Keep that option while it is used.
        const bool useful = scored_ && proposal_value_ > .025 * wall_ * scored_;
        const bool redundant = !scored_ || trims_ * 4 >= 3 * scored_;
        int direction = 0;
        if (down < width_ && saving > .06 && redundant) direction = -1;
        else if (up > width_ && (gain > .03 || useful)) direction = 1;
        const bool strong = direction < 0 ? saving > .14 : gain > .1;
        if (direction && (strong || streak_ == direction)) {
            select(direction > 0 ? up : down);
            direction = 0;
        }
        streak_ = direction;
    }

    int maximum_ = 0, cap_ = 0, width_ = 0, previous_ = -1, streak_ = 0;
    unsigned ticks_ = 0, samples_ = 0, observations_ = 0, switches_ = 0;
    unsigned scored_ = 0, trims_ = 0;
    unsigned slower_ = 0, cooldown_ = 0, fallbacks_ = 0;
    uint64_t window_us_ = 0, window_tokens_ = 0;
    double baseline_ = 0.;
    uint64_t switch_us_ = 0;
    double work_ = 0., misses_ = 0., service_ = 0., other_ = 0.;
    double delivery_ = 0., wall_ = 0., penalty_ = 0., proposal_value_ = 0.;
    std::array<Position, limit> positions_{};
    std::array<Shape, limit + 1> shapes_{};
    MoeDraftCounters before_{};
    Step pending_{};
    bool anchored_ = false;
    bool sustain_ = false;
    MoeSustainControl control_;
};

} // namespace mca::llm
