#pragma once

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include "moe_draft_io_policy.hpp"

namespace mca::llm {

// A request-local controller. Choose an action before sampling a proposal.
// Width 0 still injects the committed anchor into the draft KV. The upper
// bound remains the user-selected value and the model's rollback window.
class MoeDraftPolicy {
public:
    enum class MetadataMode { disabled, window_v1, joint_v1, joint_v2, sustain_v1 };

    static MetadataMode metadata_mode(const char *value, int bytes) {
        if (!value || bytes < 0) return MetadataMode::disabled;
        if (bytes == 9 && std::memcmp(value, "window-v1", 9) == 0) return MetadataMode::window_v1;
        if (bytes == 8 && std::memcmp(value, "joint-v1", 8) == 0) return MetadataMode::joint_v1;
        if (bytes == 8 && std::memcmp(value, "joint-v2", 8) == 0) return MetadataMode::joint_v2;
        if (bytes == 10 && std::memcmp(value, "sustain-v1", 10) == 0) return MetadataMode::sustain_v1;
        return MetadataMode::disabled;
    }

    // At full width a shorter proposal still pays for the target pass.
    // Keep that graph fixed unless the draft explicitly requests a controller.
    // Narrower mapped drafts retain the rolling I/O policy.
    static MetadataMode runtime_mode(const char *value, int bytes, bool mapped, int maximum) {
        if (bytes < 0 && mapped && maximum >= 2 && maximum < limit) return MetadataMode::joint_v2;
        return metadata_mode(value, bytes);
    }

    // A Markov proposal may have no distribution rows. Only use policies
    // that support match verification, and require an explicit opt-in.
    static MetadataMode dspark_mode(const char *value, int bytes) {
        const auto mode = metadata_mode(value, bytes);
        return mode == MetadataMode::window_v1 || mode == MetadataMode::joint_v1
                ? mode : MetadataMode::disabled;
    }

    using Counters = MoeDraftCounters;

    static constexpr int limit = MoeDraftIoPolicy::limit;
    static constexpr unsigned window = 48;

    void reset(int maximum, MetadataMode mode) {
        reset(maximum, mode == MetadataMode::window_v1 || mode == MetadataMode::joint_v1,
              mode == MetadataMode::joint_v1);
        if (mode == MetadataMode::joint_v2 || mode == MetadataMode::sustain_v1)
            io_.reset(maximum, mode == MetadataMode::sustain_v1);
    }

    void reset(int maximum, bool enable, bool joint = false) {
        *this = {};
        if (!enable || maximum < 2 || maximum > limit) return;
        ceiling_ = maximum;
        joint_ = joint;
        best_ = width_ = std::min(joint ? 5 : 3, maximum);
    }

    MoeDraftIoPolicy *io() { return io_.enabled() ? &io_ : nullptr; }
    bool enabled() const { return ceiling_ > 0 || io_.enabled(); }
    int choose(int allowed) const { return enabled() ? std::min(width(), allowed) : allowed; }
    bool due() const { return io_.enabled() ? io_.due() : enabled() && (!initialized_ || steps_ >= window); }
    unsigned switches() const { return io_.enabled() ? io_.switches() : switches_; }
    int width() const { return io_.enabled() ? io_.width() : width_; }
    uint64_t switch_us() const { return io_.enabled() ? io_.switch_us() : switch_us_; }
    bool joint() const { return joint_; }

    // The first step after changing graph shape can pay planning/resize
    // costs. Include it in the observed time and amortize switches by using
    // a fixed window. Do not learn from shortened terminal batches.
    void observe(int width, unsigned accepted, uint64_t elapsed_us, uint64_t target_us,
                 const float *draw_q = nullptr) {
        if (!initialized_ || width != width_ || accepted > unsigned(width) || !elapsed_us) return;
        if (steps_ == 0 && switched_) first_us_ = elapsed_us;
        elapsed_ += elapsed_us;
        target_ += target_us;
        committed_ += 1 + accepted;
        if (joint_) {
            for (unsigned i = 1; i <= accepted; ++i) ++survival_[i];
            // A sampled token's q estimates conditional survival. Only learn
            // AFTER validation. Never discard an unfavorable random draw.
            if (draw_q && width) {
                double prefix = 1.;
                std::array<double, limit + 1> estimated{};
                for (int i = 1; i <= width; ++i) {
                    prefix *= DraftHorizon::conditional(draw_q[i - 1]);
                    estimated[i] = prefix;
                }
                if (prefix > 0.) {
                    ++scored_;
                    for (int i = 1; i <= width; ++i) confidence_[i] += estimated[i];
                }
            }
        }
        ++steps_;
    }

    void update(Counters now) {
        if (io_.enabled()) return io_.update(now);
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
        if (joint_) {
            const auto misses = delta(now.misses, before_.misses);
            const auto hits = delta(now.hits, before_.hits);
            // The Q2_K host tier counts gate/up/down separately. One
            // projection hit avoids one third of a full expert transfer
            // from the source, including partly resident experts.
            const double recovered = std::min(double(misses),
                    delta(now.victim_projection_hits, before_.victim_projection_hits) / 3.);
            const double busy = misses && target_ ?
                    std::min(1., delta(now.upload_us, before_.upload_us) / double(target_)) : 0.;
            // All three projections for one logical expert share a slot.
            // Keep host-tier hits separate from absent device slots. The
            // cold count is a pressure signal, not a physical read count.
            record.routes = (double(misses) + hits) / steps_;
            record.cold = (misses - recovered) / steps_;
            record.verify = double(target_) / steps_;
            record.steady = average - first_extra / steps_;
            const int next = choose_joint(cap, heavy, expensive, cost, busy);
            before_ = now;
            survival_.fill(0);
            confidence_.fill(0.);
            scored_ = 0;
            steps_ = committed_ = 0;
            target_ = elapsed_ = first_us_ = 0;
            switch_to(next);
            return;
        }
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
    // Compare only nearby windows on this request. Learn the added cost of
    // one verification row from wall time when the change in unique routes
    // agrees with the width change. A cold-cache spike at the *shorter*
    // width is a workload change, not evidence that extra rows are free.
    double marginal_cost(double prior, double busy) const {
        const auto &here = history_[width_];
        if (!here.routes || !here.steady || !here.verify) return prior;
        double weighted = 0., evidence = 0.;
        for (int i = 1; i <= ceiling_; ++i) {
            const auto &old = history_[i];
            if (i == width_ || !old.seen || rounds_ - old.seen > 3 ||
                !old.routes || !old.steady || !old.verify) continue;
            const double distance = width_ - i;
            const double routes = (here.routes - old.routes) / distance;
            const double cold = (here.cold - old.cold) / distance;
            if (routes <= 0. || cold < 0.) continue;
            const double wall = (here.steady - old.steady) / distance;
            const double verify = (here.verify - old.verify) / distance;
            if (wall <= 0. || verify <= 0.) continue;
            // Bound a noisy measurement. Never add upload time to target
            // time, which already includes the wait for missing weights.
            const double measured = std::clamp(wall / here.steady, .015, .20);
            const double locality = std::min(1., cold / routes);
            const double weight = (1. + busy * locality) / (rounds_ - old.seen);
            weighted += weight * measured;
            evidence += weight;
        }
        return (prior + weighted) / (1. + evidence);
    }

    // The i-th draft is useful only when the whole prefix survives. Estimate
    // saved work on shorter blocks from measured prefix counts. Forecast at
    // most one unseen position, discounted by observed conditional survival.
    // The initial slope is a conservative fraction of target verification,
    // not a throughput constant. Recently measured pairs override the prior.
    int choose_joint(int cap, bool heavy, bool expensive, double cost, double busy) const {
        if (width_ > cap) return cap;
        if (!width_) return std::min(1, cap);
        const int lo = std::max(1, width_ - 2);
        const int hi = std::min(cap, width_ + 1);
        const double avg = double(elapsed_) / steps_;
        const double ratio = std::min(1., double(target_) / elapsed_);
        // Uploads overlap verification. Use their share to interpolate
        // between a compute-bound and a traffic-bound marginal cost,
        // never add the two timers together.
        const double pressure = std::max(heavy ? .5 : 0., busy);
        const double slope = marginal_cost(
                std::clamp(ratio / (width_ + 7. - 5. * pressure), .035, .16), busy);
        const double switch_penalty = std::min(.12, double(switch_us_) /
                (std::max(1u, switches_) * double(elapsed_)));
        const double margin = (expensive ? .06 : .018) + switch_penalty;
        // Use the same posterior on both sides of a width comparison.
        // Actual accepted prefixes dominate the independent q calibration.
        auto prefix = [&](int i) {
            if (!i) return double(steps_);
            return (survival_[i] + .25 * confidence_[i]) * steps_ / (steps_ + .25 * scored_);
        };
        double current = steps_;
        for (int i = 1; i <= width_; ++i) current += prefix(i);
        double winner = cost * committed_ / current * (1. - margin);
        int next = width_;
        double output = steps_;
        for (int i = 1; i <= hi; ++i) {
            if (i <= width_) {
                output += prefix(i);
            } else {
                const double tail = prefix(width_);
                output += tail * (tail + 2.) / (prefix(width_ - 1) + 4.);
            }
            if (i < lo || i == width_) continue;
            double predicted = avg * (1. + slope * (i - width_)) * steps_ / output;
            const auto &candidate = history_[i];
            if (candidate.seen && rounds_ - candidate.seen <= 3) {
                predicted = .60 * predicted + .40 * candidate.cost;
            }
            if (predicted < winner) {
                winner = predicted;
                next = i;
            }
        }
        return next;
    }

    MoeDraftIoPolicy io_;
    bool joint_ = false;
    unsigned scored_ = 0;
    std::array<double, limit + 1> confidence_{};
    std::array<unsigned, limit + 1> survival_{};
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
        double routes = 0, cold = 0, verify = 0, steady = 0;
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
