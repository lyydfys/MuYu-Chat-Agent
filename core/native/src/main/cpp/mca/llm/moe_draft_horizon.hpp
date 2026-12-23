#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

namespace mca::llm {

// Diagnostic DFlash2 only. Conditional acceptance for a sampled proposal is
// E[min(p,q)] / E[q] in each bin, fitted on independent code tasks at T=0.6.
// Decisions concern future draws only. Neither q nor the verifier is changed.
class DraftHorizon {
public:
    static constexpr unsigned feature = 64;

    void reset() { *this = {}; }
    void start() { survival_ = 1.; }

    static double conditional(double q) {
        static constexpr double edge[] = {.01, .035, .09, .16, .26, .4, .56, .72, .85, .93, .98, .995, .9999};
        static constexpr double rate[] = {.081, .151, .209, .257, .296, .350, .410, .478,
                                          .543, .651, .733, .839, .947, .994};
        if (!(q > 0. && q <= 1.)) return 0.;
        return rate[std::upper_bound(edge, edge + 13, q) - edge];
    }

    void drawn(double probability) { survival_ *= conditional(probability); }

    // Restrict changes to two verification shapes. Compare expected extra
    // accepted tokens against marginal verification and graph rebuild cost.
    // The next row is known, but its random number has not been drawn.
    bool stop(int drawn, int maximum, const float *next, int count) {
        if (drawn != 3 || maximum < 5 || maximum > 7 || !next || count != 16) return false;
        double mass = 0, expected = 0;
        for (int i = 0; i < count; ++i) {
            if (!(next[i] >= 0.f && next[i] <= 1.f)) return false;
            mass += next[i];
            expected += next[i] * conditional(next[i]);
        }
        if (std::abs(mass - 1.) > .0001) return false;
        double gain = survival_ * expected, sum = 0;
        for (int i = drawn; i < maximum; ++i) {
            sum += gain;
            gain *= .788; // prior mean from the calibration split
        }
        const double switch_cost = short_ ? .22 : -.22;
        short_ = sum < .285 * (maximum - drawn) + switch_cost;
        return short_;
    }

private:
    double survival_ = 1.;
    bool short_ = false;
};

} // namespace mca::llm
