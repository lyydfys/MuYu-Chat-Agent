#include "htp-repack.h"
#if !defined(__arm__) && !defined(__aarch64__) && !defined(__clang__)
#define __fp16 uint16_t
#endif
#include "htp/mmid-sparse.h"
#include "htp-mca-partition.h"

#include <algorithm>
#include <array>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <numeric>
#include <random>
#include <vector>

using IDs = std::array<int32_t, 64>;
using Part = std::array<int32_t, 16>;

static void require(bool ok, const char * why);

struct MockCopies {
    uint32_t mask = 0;
    uint32_t assist_mask = 0;
    unsigned assists = 0;
    unsigned joins = 0;
    bool launched = false;

    static uint32_t query(void * opaque, bool assist) {
        auto & self = *static_cast<MockCopies *>(opaque);
        require(!self.joins, "no poll after join");
        if (assist) {
            ++self.assists;
            self.mask |= self.assist_mask;
        }
        return self.mask;
    }
    static void join(void * opaque, bool launched) {
        auto & self = *static_cast<MockCopies *>(opaque);
        ++self.joins;
        self.launched = launched;
    }
};

struct MockSession {
    uint32_t last_error = HTP_STATUS_OK;
    bool response_ready = true, probe = true, fail = false;
    unsigned submissions = 0;
    std::vector<Part> ops;

    void enqueue_op(const htp_opnode & node) {
        require(node.kparams<htp_mm_kernel_params>()->flags & HTP_MM_FLAG_Q2K_PARTIAL, "partition flag");
        Part params;
        std::memcpy(params.data(), node.params, sizeof(params));
        ops.push_back(params);
    }
    void flush_async() {
        ++submissions;
        if (fail) last_error = HTP_STATUS_INTERNAL_ERR;
    }
    bool can_probe() const { return probe; }
    bool prefix_finished() const { return response_ready; }
};

static void test_ready_fence() {
    mca_htp::ExpertFence fence;
    ggml_cgraph graph{};
    graph.uid = 7;
    uint16_t ids[] = {2, 4, 9, 12, 20, 21};
    MockCopies copies;
    require(fence.bind(&graph, MockCopies::join, &copies, ids, 6, MockCopies::query), "bind ready fence");
    require(fence.matches(&graph) && fence.mask() == 63, "graph identity and bounded mask");
    graph.uid++;
    require(!fence.matches(&graph), "recycled graph has different identity");
    require(!fence.bind(&graph, MockCopies::join, &copies, ids, 6, MockCopies::query), "no replacement before join");
    require(!fence.bind(nullptr, nullptr, ids, nullptr, 0, nullptr), "no release by other owner");
    require(fence.snapshot(false) == 0, "initial zero ready");
    copies.mask = 64;
    require(!fence.snapshot(false), "invalid snapshot promotes nothing");
    copies.mask = (1u << 1) | (1u << 4);
    require(fence.snapshot(false) == copies.mask && !copies.assists, "nonblocking mask read");
    copies.assist_mask = (1u << 2) | (1u << 5);
    const auto assisted = fence.snapshot(true);
    const auto group = fence.select(assisted);
    require(group.count == 4 && group.slots[0] == 4 && group.slots[1] == 9 &&
            group.slots[2] == 20 && group.slots[3] == 21, "ready slots preserve route order");
    const auto rest = fence.select(fence.mask() ^ assisted);
    require(rest.count == 2 && rest.slots[0] == 2 && rest.slots[1] == 12, "pending slots preserve route order");
    const uint16_t duplicate[] = {2, 4, 2};
    mca_htp::ExpertFence invalid;
    require(!invalid.bind(&graph, MockCopies::join, &copies, duplicate, 3, MockCopies::query), "duplicate slots");
    require(!invalid.bind(&graph, MockCopies::join, &copies, ids, 25, MockCopies::query), "oversized group");
    fence.complete(true);
    fence.complete(false);
    require(copies.joins == 1 && copies.launched && !fence.join, "join releases fence exactly once");
}

static bool schedule(MockSession & q, MockCopies & copies, mca_htp::ReadyState & stats,
                     const uint16_t * slots, unsigned count, bool grouped, bool dynamic = true) {
    mca_htp::ExpertFence fence;
    ggml_cgraph graph{};
    graph.uid = 19;
    require(fence.bind(&graph, MockCopies::join, &copies, slots, count, dynamic ? MockCopies::query : nullptr),
            "schedule bind");
    htp_opnode gate{}, down{};
    gate.kparams<htp_mm_kernel_params>()->flags = HTP_MM_FLAG_Q2K_SPARSE;
    down.kparams<htp_mm_kernel_params>()->flags = HTP_MM_FLAG_Q2K_SPARSE;
    int64_t tick = 0;
    auto clock = [&]() { return (tick++) * 150; };
    const bool submitted = mca_htp_submit_experts(q, fence, stats, gate, grouped ? &down : nullptr, clock);
    require(copies.joins == 1 && copies.launched == submitted && !fence.join, "all work joined");
    require(q.submissions <= 2 && copies.assists <= 1, "bounded submission and worker help");
    return submitted;
}

static void seed_cost(mca_htp::ReadyState & stats) {
    for (auto & cost : stats.costs) {
        cost.observe(1200);
        cost.observe(1100);
        cost.observe(1300);
    }
}

static void test_ready_scheduling_policy() {
    const uint16_t slots[] = {1, 3, 6, 8, 11, 14, 18, 24};
    auto run = [&](uint32_t initial, uint32_t assisted, bool response, bool learn,
                   bool grouped, bool probe = true, bool dynamic = true) {
        mca_htp::ReadyState stats;
        if (learn) seed_cost(stats);
        MockCopies copies{initial, assisted};
        MockSession q;
        q.response_ready = response;
        q.probe = probe;
        const bool submitted = schedule(q, copies, stats, slots, 8, grouped, dynamic);
        require(stats.eligible == unsigned(dynamic), "only ready-capable fences tracked");
        if (!submitted) {
            require(q.ops.empty() && !q.submissions && stats.collapsed == 1, "all ready skips split");
        } else {
            require(q.ops.size() == (2 + stats.extra) * (grouped ? 2 : 1), "complete projection groups");
            require(q.submissions == 1 + stats.extra, "final group remains batched with graph");
        }
        if (stats.extra) {
            require(q.ops[2][15] == -3 && q.ops[4][15] == -3 && q.ops[2][2] == 6 + (8 << 16) &&
                    q.ops[2][3] == 11, "mid group is ordered and excludes first promotions");
        }
        return stats;
    };
    auto early = run(3, 28, true, true, true);
    require(early.extra == 1 && early.extra_slots == 3 && early.promoted == 2, "measured extra group");
    require(!run(3, 28, true, false, true).extra, "history required");
    require(!run(3, 28, false, true, true).extra, "busy DSP");
    require(!run(3, 28, true, true, false).extra, "ungrouped operation");
    require(!run(3, 28, true, true, true, false).extra, "unavailable DSP probe");
    require(!run(3, 0, true, true, true).extra, "no extra slots ready");
    require(!run(3, 252, true, true, true).extra, "all remaining slots ready");
    require(run(255, 0, true, true, true).collapsed == 1, "fully ready path");
    require(!run(255, 0, true, true, true, true, false).collapsed, "legacy fence always uses both groups");
    mca_htp::ReadyState stats;
    MockCopies copies;
    MockSession failed;
    failed.fail = true;
    require(schedule(failed, copies, stats, slots, 8, true) && failed.ops.size() == 2, "error skips tail after join");
    mca_htp::TailCost noisy;
    noisy.observe(500);
    noisy.observe(300);
    require(!noisy.useful(10), "cold tail predictor");
    noisy.observe(120);
    require(!noisy.useful(210), "extra submit must amortize tail");
}

static void test_projection_pipeline(const htp_opnode & pair, ggml_tensor * down) {
    ggml_tensor * banks[] = {pair.inputs[0]->view_src, pair.inputs[1]->view_src, down->view_src};
    ggml_cgraph graph{};
    graph.uid = 123;
    const uint16_t slots[] = {0, 1, 2};
    struct Copies : MockCopies {
        unsigned waits = 0;
        static uint32_t gate(void * opaque) {
            auto & self = *static_cast<Copies *>(opaque);
            require(!self.joins, "front barrier precedes final join");
            ++self.waits;
            return 7u ^ self.mask;
        }
    };
    struct Queue : MockSession {
        Copies * copies = nullptr;
        unsigned fail_at = 0;
        void flush_async() {
            require(copies->joins == 0, "asynchronous submission before down join");
            fail = submissions + 1 == fail_at;
            MockSession::flush_async();
        }
    };
    for (unsigned mode = 0; mode < 8; ++mode) {
        Copies copies;
        Queue queue;
        queue.copies = &copies;
        queue.fail_at = mode == 1 ? 1 : mode == 2 ? 2 : 0;
        queue.response_ready = mode != 3;
        copies.mask = mode == 4 ? 3 : 0;
        mca_htp::ExpertFence fence;
        auto bind = [&] {
            return fence.bind_staged(&graph, Copies::join, &copies, slots, 3, Copies::query, Copies::gate, banks);
        };
        require(bind() && !bind(), "one staged owner per graph");
        auto node = pair;
        if (mode == 5) node.outputs[1] = down;
        if (mode == 6) node.inputs[1] = down;
        if (mode == 7) std::swap(node.inputs[0], node.inputs[1]);
        int64_t tick = 0;
        mca_htp::ReadyState stats;
        require(mca_htp_submit_experts(queue, fence, stats, node, nullptr, [&] { return ++tick; }),
                "split consumer");
        const bool early = mode == 0 || mode == 2 || mode == 7;
        require(copies.waits == unsigned(mode != 1 && mode != 5 && mode != 6), "guarded first barrier");
        require(copies.joins == 1 && !fence.gate && !fence.owner, "failure and success release once");
        require(stats.gate_flushes == unsigned(early) && queue.submissions == 1 + unsigned(early),
                "no extra flush on alias, busy DSP, error or short tail");
        require((queue.last_error != HTP_STATUS_OK) == (queue.fail_at != 0), "preserve submit failure");
        require(queue.ops.size() == (mode == 1 ? 1u : 2u), "no third projection pass");
        if (mode != 1) {
            require(queue.ops[0][15] == -queue.ops[1][15] && queue.ops[0][15] > 0 &&
                    std::equal(queue.ops[0].begin()+2, queue.ops[0].begin()+14, queue.ops[1].begin()+2),
                    "complementary partitions preserve the same slot order");
        }
    }
}

static void test_ready_alias_guard() {
    ggml_init_params params{};
    params.mem_size = 8 * 1024 * 1024;
    auto * ctx = ggml_init(params);
    require(ctx != nullptr, "test tensor storage");
    auto weight = [&](int in, int out) {
        auto * bank = ggml_new_tensor_3d(ctx, GGML_TYPE_Q2_K, in, out, 4);
        ggml_set_name(bank, "moe_cache.hvx5.test");
        auto * w = ggml_view_3d(ctx, bank, in, out, 3, bank->nb[1], bank->nb[2], 0);
        ggml_set_name(w, "moe_cache.view");
        return w;
    };
    auto * a = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 2048, 1, 6);
    auto * ids = ggml_new_tensor_2d(ctx, GGML_TYPE_I32, 8, 6);
    auto * gate = ggml_mul_mat_id(ctx, weight(2048, 512), a, ids);
    auto * up = ggml_mul_mat_id(ctx, weight(2048, 512), a, ids);
    auto * glu = ggml_swiglu_split(ctx, gate, up);
    auto * down_w = weight(512, 2048);
    auto * out = ggml_mul_mat_id(ctx, down_w, glu, ids);
    ggml_hexagon_tensor_set_flags(gate, HTP_TENSOR_FUSEABLE);
    ggml_hexagon_tensor_set_flags(up, HTP_TENSOR_FUSEABLE);
    htp_opnode pair(HTP_OP_MUL_MAT_ID_NX, gate);
    pair.fused = {up};
    pair.inputs = {gate->src[0], up->src[0], a, ids};
    pair.outputs = {gate, up};
    pair.kparams<htp_mm_kernel_params>()->n_weights = 2;
    htp_opnode down(HTP_OP_MUL_MAT_ID, out);
    down.fused = {glu};
    down.inputs = {down_w, gate, ids, up};
    down.outputs = {out};
    auto * kp = down.kparams<htp_mm_kernel_params>();
    kp->kernel_type = HTP_MM_KERNEL_HVX_QUANT_ROW;
    kp->flags = HTP_MM_FLAG_Q2K_STREAM | HTP_MM_FLAG_Q2K_SPARSE | HTP_MM_FLAG_Q2K_COMPACT;
    kp->n_prefetch = 16;
    auto * pair_kp = pair.kparams<htp_mm_kernel_params>();
    pair_kp->kernel_type = kp->kernel_type;
    pair_kp->flags = kp->flags;
    pair_kp->n_prefetch = 8;
    kp->glu_op = HTP_OP_GLU_SWIGLU;
    test_projection_pipeline(pair, down_w);
    require(mca_htp_can_group_down(pair, down), "separate gate, up and down storage");
    auto * saved = out->data;
    out->data = gate->data;
    require(!mca_htp_can_group_down(pair, down), "down must preserve next gate rows");
    out->data = a->data;
    require(!mca_htp_can_group_down(pair, down), "down must preserve next activation");
    out->data = saved;
    down.inputs[2] = ggml_new_tensor_2d(ctx, GGML_TYPE_I32, 8, 6);
    require(!mca_htp_can_group_down(pair, down), "mismatched routing cannot group");
    down.inputs[2] = ids;
    ggml_set_name(down_w->view_src, "moe_cache.hvx4.test");
    require(!mca_htp_can_group_down(pair, down), "legacy bank keeps ordinary down");
    ggml_free(ctx);
}

static void test_ready_split_equivalence(const IDs & ids, unsigned n, const std::vector<int> & misses,
                                         std::mt19937 & rng) {
    std::vector<uint16_t> slots;
    for (int slot : misses) slots.push_back(uint16_t(slot));
    const uint32_t mask = (uint32_t(1) << slots.size()) - 1;
    MockCopies copies{uint32_t(rng()) & mask, uint32_t(rng()) & mask};
    const uint32_t initial = copies.mask;
    MockSession q;
    mca_htp::ReadyState stats;
    seed_cost(stats);
    if (!schedule(q, copies, stats, slots.data(), unsigned(slots.size()), true)) {
        require(initial == mask, "collapse only when every copy is complete");
        return;
    }
    std::array<unsigned, 64> writes{};
    for (size_t stage = 0; stage < q.ops.size(); stage += 2) {
        const auto & p = q.ops[stage];
        require(q.ops[stage + 1][14] == HTP_MM_GROUP_TAG &&
                std::equal(p.begin() + 2, p.end(), q.ops[stage + 1].begin() + 2), "gate/up and down agree");
        htp_mmid_sparse scratch{};
        htp_mmid_mapping mapping{};
        require(htp_mmid_sparse_map(&mapping, &scratch, ids.data(), n, 65536, p.data()), "DSP accepts group");
        const uint32_t ready = !stage ? initial : (stage + 2 == q.ops.size() ? mask : copies.mask);
        for (unsigned i = 0; i < mapping.n_selected; ++i) {
            const unsigned row = mapping.selected_rows[i];
            require(row < n * 8 && ++writes[row] == 1, "single write to original token and rank");
            const auto slot = std::find(slots.begin(), slots.end(), ids[row]);
            if (slot != slots.end()) require(ready & (uint32_t(1) << (slot - slots.begin())), "no unready read");
        }
    }
    for (unsigned r = 0; r < n * 8; ++r) require(writes[r] == 1, "all routed rows retained");
}

static void require(bool ok, const char *why) {
    if (!ok) {
        std::fprintf(stderr, "invalid expert mapping: %s\n", why);
        std::exit(1);
    }
}

// Independent scalar gather/scatter reference. Check original coordinates,
// stable first occurrence, no duplicate weights and exact partition coverage.
static unsigned check(const IDs &ids, unsigned n, const std::vector<int> &missing, int tag, int sign) {
    Part p{};
    p[14] = tag;
    p[15] = sign * int(missing.size());
    for (size_t i = 0; i < missing.size(); ++i) {
        p[2 + i / 2] |= int32_t(uint32_t(missing[i]) << (16 * (i & 1)));
    }
    htp_mmid_sparse scratch;
    htp_mmid_mapping m{};
    const bool ok = htp_mmid_sparse_map(&m, &scratch, ids.data(), n, 65536, sign ? p.data() : nullptr);
    const bool grouped = sign && tag == HTP_MM_GROUP_TAG;
    std::vector<int> active;
    std::array<unsigned, 64> counts{};
    unsigned rows = 0;
    for (unsigned r = 0; r < 8 * n; ++r) {
        const bool miss = std::find(missing.begin(), missing.end(), ids[r]) != missing.end();
        if (sign && ((sign < 0) != miss)) continue;
        require(ok && m.mapping_stride == 8 && !m.n_skipped && m.ids_data == ids.data(), "header");
        auto j = std::find(active.begin(), active.end(), ids[r]) - active.begin();
        if (size_t(j) == active.size()) active.push_back(ids[r]);
        require(size_t(j) < m.n_active && m.active[j] == uint32_t(ids[r]), "weight order");
        auto row = m.matrix_rows[j * m.mapping_stride + counts[j]++];
        require(row.i1 == r % 8 && row.i2 == r / 8, "scatter");
        if (grouped) require(m.selected_rows && m.selected_rows[rows] == r, "fused activation order");
        ++rows;
    }
    require(ok == (rows > 0 || grouped), "empty group");
    if (!ok) return 0;
    require(m.n_active == active.size(), "one slot per unique weight");
    require(m.n_selected == (grouped ? rows : 0) && bool(m.selected_rows) == grouped, "row count");
    for (unsigned j = 0; j < m.n_active; ++j) require(m.matrix_row_counts[j] == counts[j], "weight reuse");
    return rows;
}

int main() {
    test_ready_fence();
    test_ready_scheduling_policy();
    test_ready_alias_guard();
    std::mt19937 rng(42);
    IDs ids{};
    std::vector<int> slots(65536);
    std::iota(slots.begin(), slots.end(), 0);
    std::vector<int> collisions;
    for (auto s : slots) if ((uint32_t(s) * 0x9e3779b1u >> 25) == 127) collisions.push_back(s);
    unsigned cases = 0;
    for (unsigned n = 1; n <= 8; ++n) {
        for (unsigned round = 0; round < 256; ++round) {
            // Include a full wraparound chain with 64 distinct experts.
            if (!round) std::copy_n(collisions.begin(), 8 * n, ids.begin());
            else {
                for (unsigned i = 0; i < 64; ++i) std::swap(slots[i], slots[i + rng() % (65536 - i)]);
                const unsigned pool = 8 + rng() % 57;
                for (unsigned row = 0; row < n; ++row) {
                    std::shuffle(slots.begin(), slots.begin() + pool, rng);
                    std::copy_n(slots.begin(), 8, ids.begin() + 8 * row);
                }
            }
            std::vector<int> misses(ids.begin(), ids.begin() + 8 * n);
            std::sort(misses.begin(), misses.end());
            misses.erase(std::unique(misses.begin(), misses.end()), misses.end());
            std::shuffle(misses.begin(), misses.end(), rng);
            const unsigned max_count = std::min<unsigned>(unsigned(misses.size()), HTP_MM_PARTITION_MAX);
            misses.resize(round % 3 ? 1 + rng() % max_count : max_count);
            test_ready_split_equivalence(ids, n, misses, rng);
            require(check(ids, n, {}, 0, 0) == 8 * n, "all rows");
            for (int tag : {HTP_MM_GROUP_TAG, HTP_MM_PARTITION_TAG}) {
                const auto hit = check(ids, n, misses, tag, 1);
                const auto miss = check(ids, n, misses, tag, -1);
                require(hit + miss == n * 8, "two disjoint projections");
            }
            cases += 5;
        }
    }
    htp_mmid_sparse scratch{};
    htp_mmid_mapping m{};
    std::iota(ids.begin(), ids.end(), 0);
    Part p{};
    p[14] = HTP_MM_GROUP_TAG;
    auto invalid = [&](int count) {
        p[15] = count;
        return !htp_mmid_sparse_map(&m, &scratch, ids.data(), 8, 64, p.data());
    };
    require(invalid(0) && invalid(25) && invalid(-25) && invalid(INT32_MIN), "descriptor count");
    require(invalid(2) && invalid(-2), "duplicate pending slot");
    p[2] = 64;
    require(invalid(1) && invalid(-1), "pending slot outside bank");
    p[2] = 1;
    p[14] = 0;
    require(invalid(1), "wrong tag");
    ids[0] = -1;
    require(!htp_mmid_sparse_map(&m, &scratch, ids.data(), 8, 64, nullptr), "invalid id");
    ids.fill(0);
    require(!htp_mmid_sparse_map(&m, &scratch, ids.data(), 8, 64, nullptr), "overflow rows");
    std::printf("Checked ready-fence scheduling, alias guards, %u random schedules, and %u sparse maps with exact row coverage and malformed descriptor rejection\n",
                cases / 5, cases);
}
