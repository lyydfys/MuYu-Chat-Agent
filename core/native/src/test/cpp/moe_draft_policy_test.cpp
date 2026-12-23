#include "../../main/cpp/mca/llm/moe_draft_policy.hpp"
#include "../../main/cpp/mca/llm/moe_decode_timing.hpp"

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

using Io = mca::llm::MoeDraftIoPolicy;

struct Rolling {
    Policy policy;
    Policy::Counters counters;
    explicit Rolling(int maximum, uint64_t prefill = 0, bool sustain = false) {
        policy.reset(maximum, sustain ? Policy::MetadataMode::sustain_v1 : Policy::MetadataMode::joint_v2);
        counters.hits = counters.misses = counters.transfer_wait_us = counters.plan_us = prefill;
        policy.update(counters);
    }
    void step(int accepted, unsigned wall, unsigned wait, const Io::Confidence &confidence = {}) {
        auto *io = policy.io();
        const int proposed = policy.choose(7);
        const int verify = io->verify_width(proposed, confidence);
        io->observe(proposed, verify, std::min(verify, accepted), wall, wall - 5000, confidence);
        counters.hits += 200;
        counters.misses += 40 * (verify + 1);
        counters.transfer_wait_us += wait;
        counters.plan_us += 100;
        require(policy.due(), "snapshot every completed verification");
        policy.update(counters);
        require(!policy.due(), "one snapshot consumes one completed verification");
    }
};

static void check_rolling_policy() {
    using Mode = Policy::MetadataMode;
    require(Policy::metadata_mode("joint-v2", 8) == Mode::joint_v2 &&
            Policy::metadata_mode("joint-v2x", 9) == Mode::disabled &&
            Policy::metadata_mode("joint-v2", 7) == Mode::disabled, "exact v2 metadata");
    for (int invalid : {-1, 0, 1, 8}) {
        Policy policy;
        policy.reset(invalid, Mode::joint_v2);
        require(!policy.io() && !policy.enabled(), "no unsupported proposal width");
    }
    Policy baseline;
    baseline.reset(7, Policy::runtime_mode("", -1, true, 7));
    require(!baseline.enabled() && baseline.choose(7) == 7 && baseline.choose(2) == 2,
            "full-width baseline respects the remaining rollback window");
    require(Policy::runtime_mode("joint-v2", 8, true, 7) == Mode::joint_v2 &&
            Policy::runtime_mode("", -1, true, 5) == Mode::joint_v2 &&
            Policy::runtime_mode("", -1, false, 7) == Mode::disabled &&
            Policy::runtime_mode("", -1, true, 1) == Mode::disabled &&
            Policy::runtime_mode("fixed", 5, true, 7) == Mode::disabled &&
            Policy::runtime_mode("sustain-v1", 10, true, 5) == Mode::sustain_v1,
            "explicit policies override the full-width default and narrower drafts preserve I/O scheduling");
    require(Policy::dspark_mode("joint-v1", 8) == Mode::joint_v1 &&
            Policy::dspark_mode("window-v1", 9) == Mode::window_v1 &&
            Policy::dspark_mode("joint-v2", 8) == Mode::disabled &&
            Policy::dspark_mode("sustain-v1", 10) == Mode::disabled &&
            Policy::dspark_mode(nullptr, -1) == Mode::disabled,
            "DSpark only accepts an explicit match-compatible policy");
    Rolling narrow(3);
    for (int i = 0; i < 10; ++i) narrow.step(0, 200000, 180000);
    require(narrow.policy.width() == 1, "width three may contract under exposed I/O and rejection");
    for (int i = 0; i < 64; ++i) narrow.step(3, 90000, 1000);
    require(narrow.policy.width() == 3, "recover after I/O pressure within the user ceiling");
    Rolling full(7), prefilled(7, 9000000000ULL);
    for (int i = 0; i < 10; ++i) {
        full.step(7, 180000, 10000);
        prefilled.step(7, 180000, 10000);
        require(full.policy.width() == prefilled.policy.width(), "prefill is never charged to verification");
    }
    require(full.policy.width() == 7 && full.policy.choose(2) == 2 && full.policy.choose(0) == 0,
            "long accepted prefixes widen without exceeding generation or context budget");
    for (int i = 0; i < 16; ++i) full.step(7, 350000, 190000);
    require(full.policy.width() == 5 && full.policy.io()->fallbacks() == 1,
            "two slow windows return to measured reference");
    Io::Confidence weak;
    weak.rows = 5;
    weak.before.fill(.01);
    weak.after.fill(.01);
    require(full.policy.io()->verify_width(5, weak) == 5, "fallback suspends intra-block trimming");
    for (int i = 0; i < 16; ++i) {
        full.step(7, 180000, 10000);
        require(full.policy.width() == 5, "reference held for two full windows");
    }

    Rolling cold(7);
    for (int i = 0; i < 10; ++i) cold.step(0, 200000, 170000);
    require(cold.policy.width() == 3, "persistent misses and short accepted prefixes reduce verification");
    auto *io = cold.policy.io();
    const auto samples = io->observations();
    io->observe(1, 1, 1, 20000, 5000, {});
    cold.policy.update(cold.counters);
    require(io->observations() == samples && cold.policy.width() == 3, "ignore clipped terminal batch");
    cold.counters = {};
    cold.step(0, 200000, 170000);
    require(io->observations() == samples && cold.policy.width() == 7, "counter reset uses static cap");
    for (auto pair : {std::pair<int, int>{2, 3}, {3, 2}, {4, 0}, {5, 0}, {0, 5}}) {
        cold.counters.thermal = pair.first;
        cold.step(0, 100000, 8000);
        require(cold.policy.width() == pair.second, "thermal cap and recovery");
    }
    cold.policy.reset(5, Mode::joint_v2);
    require(cold.policy.io()->observations() == 0 && cold.policy.io()->needs_thermal() &&
            cold.policy.io()->fallbacks() == 0 && !cold.policy.switches(), "new request clears v2 history");
    cold.policy.reset(7, Mode::joint_v1);
    require(!cold.policy.io() && cold.policy.joint(), "old metadata cannot retain v2");
}

static void check_prefix_decision(bool sustain = false) {
    Rolling trial(7, 0, sustain);
    for (int i = 0; i < 10; ++i) trial.step(5, 180000, 60000);
    auto *io = trial.policy.io();
    require(io->width() == 7, "setup for seven-row verification");
    struct Candidate { int id; double p; };
    const std::array<Candidate, 2> row{{{0, .997}, {1, .003}}};
    // Exhaust the 128 draw sequences. For any boundary k, all draws
    // with identical first k proposals must agree on admitting k+1.
    std::array<int, 128> chosen{};
    for (int bits = 0; bits < 128; ++bits) {
        Io::Confidence c;
        for (int i = 0; i < 7; ++i) c.append((bits >> i) & 1, row);
        chosen[bits] = io->verify_width(7, c);
    }
    require(chosen[0] == 7 && chosen[7] == 3 && chosen[24] == 5,
            "confident, weak early, weak late prefixes use distinct shapes");
    for (int bits = 0; bits < 128; ++bits) {
        for (int k = 0; k < 7; ++k) {
            const int prefix = bits & ((1 << k) - 1);
            require((chosen[bits] > k) == (chosen[prefix] > k),
                    "never admit based on the draw at the boundary or a later draw");
        }
    }
    require(io->verify_width(7, {}) == 7 && io->verify_width(4, {}) == 4,
            "missing scores and clipped blocks retain original widths");
}

static void check_sustained_mode() {
    using Mode = Policy::MetadataMode;
    require(Policy::metadata_mode("sustain-v1", 10) == Mode::sustain_v1 &&
            Policy::metadata_mode("sustain-v1", 9) == Mode::disabled &&
            Policy::metadata_mode("sustain-v1x", 11) == Mode::disabled, "exact sustained policy metadata");
    mca::llm::MoeSustainControl s;
    require(s.cap(7) == 7 && s.workers() == 3 && !s.lookahead(), "cold request");
    s.temperature(0);
    for (int j = 0; j < 16; ++j) s.step(100000, 90000, 40000, 50, 0, 4, false);
    require(s.workers() == 5 && s.lookahead(), "pressure on demand reads grows the team");
    s.step(0, 0, 0, 0, 0, 0, true);
    require(!s.lookahead() && s.cap(7) == 5 && s.workers() <= 3, "memory reclamation brake");
    for (int j = 0; j < 32; ++j) s.step(100000, 90000, 200, 50, 150, 4, false);
    require(s.workers() == 2 && !s.lookahead() && s.cap(7) == 7, "no wasted workers on warm hits");
    for (int j = 0; j < 16; ++j) s.step(200000, 180000, 90000, 100, 0, 4, false);
    require(s.brakes() == 1 && s.guard() && !s.lookahead(), "two slow windows");
    s.temperature(2);
    require(s.workers() <= 2 && s.cap(7) == 3, "moderate");
    s.temperature(3);
    require(s.workers() == 1 && s.cap(7) == 2, "severe");
    s.temperature(4);
    require(s.workers() == 0 && s.cap(7) == 0, "critical");
    for (int reading : {0, 0, -1, 0, 0, 7, 1, 1}) s.temperature(reading);
    require(s.cap(7) == 0, "unknown temperature breaks a cooling streak");
    s.temperature(1);
    require(s.cap(7) == 5 && s.rises() == 3, "only three confirmed lower readings recover");

    Rolling live(7, 10000000, true);
    auto *io = live.policy.io();
    require(io && io->sustain() && !io->needs_thermal(), "sustained mode after prefill");
    live.counters.thermal = 3;
    for (int i = 1; i < 8; ++i) live.step(4, 180000, 16000);
    require(io->needs_thermal() && io->sustain()->level() == -1, "only real sensor polls change state");
    live.step(4, 180000, 16000);
    require(io->width() == 2 && io->sustain()->workers() == 1, "sensor poll drives both budgets");
    live.counters.thermal = 0;
    for (int i = 1; i < 24; ++i) live.step(2, 150000, 10000);
    require(io->width() == 2 && io->sustain()->level() == 3, "reused counters are not fresh polls");
    live.step(2, 150000, 10000);
    require(io->sustain()->level() == 0 && io->width() == 5, "cooling restores reference");
    live.policy.reset(5, Mode::joint_v2);
    require(!live.policy.io()->sustain(), "legacy scheduler cannot retain sustained state");
}

int main() {
    check_sustained_mode();
    check_prefix_decision(true);
    check_rolling_policy();
    check_prefix_decision();
    using Mode = Policy::MetadataMode;
    require(Policy::metadata_mode("window-v1", 9) == Mode::window_v1,
            "read the legacy adaptive metadata tag");
    require(Policy::metadata_mode("joint-v1", 8) == Mode::joint_v1,
            "read the explicit joint-policy metadata tag");
    require(Policy::metadata_mode("joint-v1x", 9) == Mode::disabled &&
            Policy::metadata_mode(nullptr, 8) == Mode::disabled &&
            Policy::metadata_mode("window-v1", -1) == Mode::disabled,
            "reject unknown, null and invalid metadata values");
    mca::llm::MoeDecodeTiming timing;
    for (int width : {3, 3, 7, 3, 3, -1, 8, 0}) timing.observe_width(width);
    require(timing.width_switches == 3 && timing.width_steps[3] == 4 &&
            timing.width_steps[7] == 1 && timing.width_steps[0] == 1, "verified width transitions");
    timing = {};
    timing.observe_width(5);
    require(timing.width_switches == 0 && timing.width_steps[3] == 0, "width reset across generations");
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
    // Resident DSpark has no cache transfers or sampled draft probabilities.
    // Exercise both ends of the range using just verified prefix lengths.
    for (bool accept_all : {false, true}) {
        Simulation resident(7);
        resident.policy.reset(7, Policy::dspark_mode("joint-v1", 8));
        resident.policy.update({});
        for (int i = 0; i < 3; ++i) {
            const int width = resident.policy.width();
            require(width >= 1 && width <= 7, "resident DSpark width bounds");
            resident.run(accept_all ? width : 0, 100 + width * 10, 0, 0, 0, 0);
        }
        require(resident.policy.width() == (accept_all ? 7 : 1),
                "resident DSpark adapts without cache traffic");
    }
    Simulation joint(7);
    joint.policy.reset(7, true, true);
    joint.policy.update({});
    require(joint.policy.choose(4) == 4 && joint.policy.width() == 5, "honor remaining context");
    joint.run(5, 300);
    require(joint.policy.width() == 6, "successful prefixes extend one step");
    joint.run(1, 330, 0, 480);
    require(joint.policy.width() <= 5 && joint.policy.width() >= 4, "poor prefixes trim expensive suffix");
    joint.run(1, 250, 0, 200, 3);
    require(joint.policy.width() == 2, "thermal limit dominates history");
    joint.run(2, 210, 0, 200, 4);
    require(joint.policy.width() == 0, "emergency thermal limit");
    joint.run(0, 150);
    require(joint.policy.width() == 1, "recovery from anchor-only window");
    joint.policy.reset(7, true, true);
    require(joint.policy.width() == 5 && !joint.policy.switches(), "new request clears prefix history");
    auto decision = [](float q, uint64_t missing, uint64_t upload, uint64_t verify) {
        Policy scheduler;
        scheduler.reset(5, true, true);
        scheduler.update({});
        float probs[] = {q, q, q, q, q};
        for (unsigned i = 0; i < Policy::window; ++i) {
            scheduler.observe(5, i < 12 ? 5 : 3, 250000, verify, probs);
            require(scheduler.width() == 5, "no per-draw truncation");
        }
        scheduler.update({0, 0, 0, missing, upload});
        return scheduler.width();
    };
    require(decision(.99999f, 0, 0, 225000) == 5, "high q preserves the long block");
    require(decision(.005f, 0, 0, 225000) == 3, "weak confidence trims the suffix");
    require(decision(.99999f, 9600, 10800000, 225000) == 3, "miss time pressures verification");
    require(decision(.99999f, 9600, 10800000, 50000) == 5, "overlap cannot exceed verify time");
    require(decision(.99999f, 0, 10800000, 225000) == 5, "stale timers without misses");
    auto measured = [](unsigned projection_hits, bool reset) {
        Policy scheduler;
        scheduler.reset(7, true, true);
        scheduler.update({});
        for (unsigned i = 0; i < Policy::window; ++i) {
            scheduler.observe(5, 5, 250000, 225000);
        }
        Policy::Counters c{};
        c.misses = 200 * Policy::window;
        c.hits = 800 * Policy::window;
        c.upload_us = 90000 * Policy::window;
        scheduler.update(c);
        require(scheduler.width() == 6, "learn marginal verification cost from adjacent widths");
        for (unsigned i = 0; i < Policy::window; ++i) {
            scheduler.observe(6, i < 22 ? 6 : 4, 290000, 261000);
        }
        c.misses += 300 * Policy::window;
        c.hits += 800 * Policy::window;
        c.upload_us += 104400 * Policy::window;
        c.victim_projection_hits = projection_hits * Policy::window;
        scheduler.update(reset ? Policy::Counters{} : c);
        return scheduler.width();
    };
    require(measured(0, false) == 4, "new cold experts and slower target shorten the block");
    require(measured(300, false) == 5, "RAM projection hits reduce the measured cold slope");
    require(measured(0, true) == 5, "counter reset discards the stale traffic slope");
    std::puts("Draft window policy bounded, pressure-aware and resettable");
}
