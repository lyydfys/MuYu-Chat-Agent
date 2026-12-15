#include "../../main/cpp/mca/llm/moe_draft_policy.hpp"

#include <cstdio>
#include <cstdlib>

using Policy = mca::llm::MoeDraftPolicy;

static void require(bool ok, const char *message) {
    if (!ok) {
        std::fprintf(stderr, "%s\n", message);
        std::exit(1);
    }
}

struct Simulation {
    Policy policy;
    Policy::Counters counters;
    Simulation(int max, int thermal = 0) {
        policy.reset(max, true);
        counters.thermal = thermal;
        policy.update(counters);
    }
    void run(unsigned accepted, unsigned ms, unsigned extra_ms = 0,
             unsigned transfer_mib = 32, int thermal = 0, unsigned plan_ms = 1) {
        const int width = policy.width();
        for (unsigned i = 0; i < Policy::window; ++i) {
            require(!policy.due() && policy.choose(7) == width, "no mid-block switches");
            policy.observe(width, accepted, (ms + (i == 0 ? extra_ms : 0)) * 1000, ms * 900);
            counters.upload_bytes += uint64_t(transfer_mib) << 20;
            counters.plan_us += 1000 * plan_ms;
        }
        require(policy.due(), "window boundary");
        counters.thermal = thermal;
        policy.update(counters);
    }
};

int main() {
    Policy p;
    p.reset(4, false);
    require(!p.enabled() && p.choose(4) == 4, "preserve old GGUF");
    for (int n : {0, 1, 8}) {
        p.reset(n, true);
        require(!p.enabled() && !p.due(), "invalid or fixed width");
    }
    Simulation fast(5);
    require(fast.policy.choose(7) == 3 && fast.policy.choose(1) == 1 &&
            fast.policy.choose(0) == 0, "bounded by context and output cap");
    fast.run(2, 245);
    require(fast.policy.width() == 4, "try a wider verification");
    fast.run(3, 260);
    require(fast.policy.width() == 5, "profitable trial");
    fast.run(1, 340, 70);
    require(fast.policy.width() == 4 && fast.policy.switch_us() > 65000,
            "reject costly trial and account for switching");
    fast.run(4, 240, 0, 100, 3);
    require(fast.policy.width() <= 2, "thermal downshift");
    fast.run(1, 230, 0, 20, 4);
    require(fast.policy.width() == 0, "critical thermal status");
    fast.run(0, 100, 0, 20, 0);
    require(fast.policy.width() <= 1, "bounded recovery");
    Simulation cold(3);
    for (int i = 0; i < 3; ++i) cold.run(0, 300 - 60 * i);
    require(cold.policy.width() == 0, "fall back after sustained misses");
    cold.run(0, 110);
    require(cold.policy.width() == 1, "periodic retry");
    Simulation pressure(6);
    pressure.run(1, 260, 0, 160);
    require(pressure.policy.width() == 2, "large bytes per commit");
    Simulation plan(6);
    plan.run(3, 260, 0, 30, -1, 60);
    require(plan.policy.width() == 3, "planning overhead suppresses widening");
    plan.policy.reset(7, true);
    require(plan.policy.switches() == 0 && plan.policy.due() && plan.policy.width() == 3,
            "new request resets all history");
    plan.policy.update({0, 0, 4});
    require(plan.policy.choose(7) == 0, "hot start");
    std::puts("Draft window policy bounded, pressure-aware and resettable");
}
