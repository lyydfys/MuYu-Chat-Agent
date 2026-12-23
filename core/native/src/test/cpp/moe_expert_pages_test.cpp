#include "../../main/cpp/mca/llm/moe_expert_pages.hpp"
#include "../../main/cpp/mca/llm/moe_lookahead.hpp"

#include <array>
#include <cstdio>
#include <cstdlib>
#include <random>

using namespace mca::llama;
using L = MoeTileLayout;
using Plan = MoePagePlan;
using Pages = MoeExpertPages;
using Directory = std::array<int32_t, L::experts>;
constexpr int32_t base_slots = 1760;
constexpr size_t mib = 1u << 20;

static void expect(bool yes, const char *message) {
    if (yes) return;
    std::fprintf(stderr, "MoE page test: %s\n", message);
    std::abort();
}

static int64_t memory = 4096;
static bool armed = false, refuse = false, accept_probe = true;
static unsigned binds = 0;
static int64_t available() { return memory; }
static bool bind(ggml_backend_t, ggml_tensor *const *banks, ggml_tensor *const *planes,
                 unsigned count, uint64_t *submitted) {
    if (submitted) { *submitted = binds; return true; }
    if (!banks) { armed = false; return true; }
    if (!count) return accept_probe;
    expect(!armed && count == 1 && planes, "one outstanding binding");
    if (refuse) return false;
    for (unsigned p = 0; p < 3; ++p) {
        const auto &t = *planes[p];
        expect(t.data && !(uintptr_t(t.data) % 128) && t.buffer == planes[0]->buffer &&
               ggml_backend_buffer_get_usage(t.buffer) == GGML_BACKEND_BUFFER_USAGE_WEIGHTS &&
               t.ne[0] == L::width(p) && t.ne[1] == L::rows(p) && t.ne[2] == 44 && t.ne[3] == 1 &&
               t.nb[2] == L::stride && ggml_nbytes(&t) == 44ul * L::stride, "real allocation geometry");
        expect(static_cast<uint8_t *>(t.data) == static_cast<uint8_t *>(planes[0]->data) + p * 44 * L::stride,
               "separate projection planes");
    }
    ++binds;
    armed = true;
    return true;
}

static void physical() {
    ggml_context_ptr ctx(ggml_init({8 * ggml_tensor_overhead(), nullptr, true}));
    ggml_tensor *banks[3];
    for (unsigned p = 0; p < 3; ++p)
        banks[p] = ggml_new_tensor_3d(ctx.get(), GGML_TYPE_Q2_K, L::width(p), L::rows(p), base_slots + 1);
    Directory base{};
    base.fill(base_slots);
    std::array<int32_t, 256> ids{};
    for (int i = 0; i < 256; ++i) ids[i] = i;
    auto make = [&] {
        return std::make_unique<Pages>(nullptr, ggml_backend_cpu_buffer_type(), bind, 52 * mib, available);
    };
    auto p = make();
    auto prepare = [&](unsigned layer, size_t n, int thermal = 0) {
        return p->prepare(layer, banks, ids.data(), n, base.data(), base_slots, thermal);
    };
    expect(p->plan().limit() == 1 && !prepare(40, 48), "invalid layer");
    accept_probe = false;
    expect(!prepare(0, 48) && !p->disabled(), "cold handshake delayed until positive response");
    accept_probe = true;
    expect(!prepare(0, 7) && !prepare(0, 65) && !p->bytes(), "unsupported shapes do not allocate");
    base.fill(128);
    expect(!prepare(0, 256) && !prepare(0, 8) && !prepare(0, 48) && !p->bytes(),
           "no allocation for warm shared hits");
    base.fill(base_slots);
    expect(!prepare(0, 48, 3) && !p->bytes(), "no hot growth");
    expect(prepare(0, 48) && p->route().n_fill == 44 && p->route().n_base == 4 && armed,
           "first real page with shared spills");
    expect(p->plan().contains(0, 0) && !p->plan().contains(1, 0), "layer isolation");
    for (unsigned part = 0; part < 3; ++part) {
        for (unsigned k = 0; k < 44; ++k) {
            auto *dst = static_cast<uint8_t *>(p->destination(0, part, k));
            dst[0] = uint8_t(44 * part + k);
            dst[L::stride - 1] = uint8_t(255 - dst[0]);
        }
    }
    for (unsigned i = 44; i < 48; ++i) base[i] = i + 100;
    expect(prepare(0, 48) && p->route().n_hit == 44 && !p->route().n_fill, "page hits");
    const auto *map = p->publish(base.data());
    for (unsigned i = 0; i < 48; ++i) {
        expect(map[i] == int(i < 44 ? i + base_slots : i + 100), "published map");
        expect(base[i] == int(i < 44 ? base_slots : i + 100), "LRU is immutable");
    }
    for (unsigned part = 0; part < 3; ++part) for (unsigned k = 0; k < 44; ++k) {
        auto *dst = static_cast<const uint8_t *>(p->destination(0, part, k));
        expect(dst[0] == 44 * part + k && dst[L::stride - 1] + dst[0] == 255, "retained payload");
    }
    expect(prepare(0, 8) && armed && p->route().n_hit == 8, "anchor consumes a resident page");
    for (unsigned rows : {9u, 16u, 31u, 32u}) {
        expect(prepare(0, rows * 8) && p->route().n_hit == 44 &&
               p->route().n_base == rows * 8 - 44 && !p->route().n_fill, "resident prefill page");
    }
    expect(!prepare(0, 7) && !armed && !p->plan().contains(0, 0) && p->plan().contains(0, 8), "bypass");
    expect(!prepare(0, 1) && !p->plan().contains(0, 0), "no partial batch");
    expect(prepare(0, 16) && p->route().n_fill == 7 && p->route().n_hit == 9, "refill only invalid keys");
    memory = 0;
    for (int i = 0; i < 130; ++i) prepare(0, 16);
    expect(!p->bytes() && !armed && p->stats().shrinks == 1, "invalid reading reclaims pages");
    memory = 6000;
    for (int i = 0; i < 1300 && !p->bytes(); ++i) prepare(0, 16);
    expect(p->bytes() == 44 * mib && p->stats().grows == 2 && p->stats().peak == 44 * mib, "regrow");
    expect(p->submissions() == binds && armed, "stats query does not detach active layer");
    refuse = true;
    expect(!prepare(0, 16) && !p->bytes() && !armed && p->disabled(), "physical mapping refusal reclaims");
    refuse = false;
    expect(!prepare(0, 16) && p->stats().failures == 1, "no stale page map");
    p = make();
    accept_probe = false;
    for (unsigned i = 0; i < L::layers; ++i) expect(!prepare(i, 16), "legacy firmware");
    expect(p->disabled() && !p->bytes(), "legacy firmware keeps ordinary banks");
    accept_probe = true;
}

static void random_routes() {
    Plan plan;
    plan.configure(8192 * mib);
    plan.pressure(10000, 0);
    expect(plan.limit() == 120 && plan.target() == 120, "120 physical pages max");
    for (unsigned i = 0; i < 40; ++i) {
        for (unsigned k = 0; k < 3; ++k) expect(plan.added(i), "3 additional per layer");
        expect(!plan.added(i), "limit per layer");
    }
    expect(plan.count() * Plan::slots + base_slots == 7040, "total W176 capacity");
    std::array<std::array<int, Plan::capacity>, 40> owners{};
    for (auto &row : owners) row.fill(-1);
    std::mt19937 rng(42);
    Plan::Route out;
    Directory base;
    base.fill(base_slots);
    int32_t bad[] = {-1, 256};
    expect(!plan.plan(0, bad, 1, base.data(), base_slots, true, out) &&
           !plan.plan(0, bad + 1, 1, base.data(), base_slots, true, out) &&
           !plan.plan(0, bad, Plan::routes + 1, base.data(), base_slots, true, out), "reject malformed metadata");
    unsigned long long positions = 0;
    for (int round = 0; round < 20000; ++round) {
        const unsigned il = rng() % 40;
        auto &keys = owners[il];
        const unsigned n = round < 10000 ? 16 + (rng() % 7) * 8 : (1 + rng() % 32) * 8;
        std::array<int32_t, Plan::routes> ids{};
        std::array<bool, 256> selected{};
        base.fill(base_slots);
        for (unsigned i = 0; i < n; ++i) {
            int e = ids[i] = int(rng() % 256);
            selected[e] = true;
            if (!plan.contains(il, e) && !(rng() % 5)) base[e] = e;
        }
        expect(plan.plan(il, ids.data(), n, base.data(), base_slots, true, out), "valid plan");
        expect(out.n_base + out.n_hit + out.n_fill == std::count(selected.begin(), selected.end(), true),
               "each unique expert assigned once");
        for (unsigned i = 0; i < out.n_fill; ++i) {
            auto f = out.fills[i];
            int k = f.slot - base_slots;
            expect(k >= 0 && k < int(keys.size()), "reservation in local range");
            expect(keys[k] < 0 || !selected[keys[k]], "no selected victim");
            expect(f.displaced == (keys[k] < 0 ? -1 : int(il * 256) + keys[k]), "exact displaced key");
            keys[k] = f.expert;
        }
        for (unsigned i = 0; i < out.n_base; ++i) {
            int e = out.base[i];
            expect(out.map[e] == -1 && !plan.contains(il, e), "disjoint shared/page sources");
            base[e] = e;
        }
        for (unsigned i = 0; i < n; ++i) {
            const int e = ids[i], s = out.map[e];
            expect(s < 0 ? base[e] == e : keys[s - base_slots] == e, "same projection identity and row order");
        }
        positions += n;
    }
    plan.pressure(1450, 0, true);
    expect(plan.target() < 120 && plan.constrained(), "even allocation errors honor pressure");
    plan.pressure(1279, 0);
    while (plan.count()) {
        int layer = plan.reclaim_layer();
        expect(layer >= 0, "shrink victim");
        plan.remove_last(layer);
    }
    expect(plan.reclaim_layer() == -1 && !plan.count(), "reclaim complete");
    for (unsigned i = 0; i < 40; ++i) for (int e = 0; e < 256; ++e)
        expect(!plan.contains(i, e), "no zombie expert");
    std::printf("page/base identity verified for %llu positions\n", positions);
}

static void hints() {
    MoeLookahead h;
    int32_t hot[] = {4, 4, 4}, cold[] = {5};
    auto yes = [](unsigned layer, unsigned expert) { return layer == 3 && expert == 4; };
    auto no = [](unsigned, unsigned) { return false; };
    auto attempt = [&] {
        h.evicted(3 * 256 + 4);
        expect(!h.ahead(2, false, yes, yes) && !h.ahead(2, true, no, yes) &&
               !h.ahead(2, true, yes, no), "gates do not consume a request");
        return h.ahead(2, true, yes, yes);
    };
    h.observe(3, hot, 3);
    expect(attempt() && !attempt(), "one outstanding hint");
    h.observe(3, hot, 3);
    expect(h.requests() == 1 && h.hits() == 1, "one hit per distinct hint");
    for (int i = 0; i < 26; ++i) h.observe(3, hot, 3);
    for (int i = 0; i < 36; ++i) { attempt(); h.observe(3, cold, 1); }
    expect(h.requests() == 8 && h.backoffs() == 1, "low precision backs off");
    for (int reverse = 0; reverse < 2; ++reverse) {
        MoeLookahead ordered;
        int32_t mix[] = {4, 4, 4, 5, 5, 5, 5, 5};
        ordered.observe(3, mix, 8);
        ordered.evicted(3 * 256 + (reverse ? 4 : 5), reverse != 0);
        ordered.evicted(3 * 256 + (reverse ? 5 : 4), reverse == 0);
        expect(ordered.ahead(2, true, yes, yes), "indexed expert precedes hotter unindexed expert");
    }
}

int main() {
    physical();
    random_routes();
    hints();
    std::puts("MoE pressure, backing lifetime, routing and read-ahead passed");
}
