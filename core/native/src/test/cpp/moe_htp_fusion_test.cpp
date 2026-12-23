// Real ggml DAG + host HTP solver, lowering and fusion. No DSP transport.
#include "htp-fusion.h"
#include "htp-kparams.h"
#include "htp-mca-pages.h"
#include "htp-mca-partition.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <vector>

int opt_mm_select = 3, opt_mm_fwht = 0, opt_fa_select = 3, opt_fa_split = 1, opt_li_select = 2;
int opt_gdn_select = 2, opt_ssm_select = 2, opt_ar_select = 2, opt_ar_scatter = 1;
int opt_opfusion = 1, opt_oplower = 1, opt_rt_repack = 1, opt_verbose = 0;
struct ggml_hexagon_session {
    unsigned hvx = 6;
    unsigned hmx = 1;
    unsigned devices = 1;
    size_t vtcm = 8 * 1024 * 1024;
};
uint32_t htp_session_mdev_count(const ggml_hexagon_session * s) { return s->devices; }
uint32_t htp_session_n_hvx(const ggml_hexagon_session * s) { return s->hvx; }
uint32_t htp_session_n_hmx(const ggml_hexagon_session * s) { return s->hmx; }
size_t htp_session_vtcm_size(const ggml_hexagon_session * s) { return s->vtcm; }
const char * htp_session_name(const ggml_hexagon_session *) { return "offline"; }
std::string htp_opnode::name() const { return node ? node->name : "empty"; }

static void check(bool yes, const char * reason) {
    if (!yes) {
        std::fprintf(stderr, "hexagon verification failed: %s\n", reason);
        std::abort();
    }
}

struct Fixture {
    ggml_hexagon_session session;
    ggml_backend_buffer_type buft{};
    ggml_backend_buffer buffer{};
    ggml_context * ctx;
    ggml_cgraph * graph;
    ggml_tensor * act, * ids, * gate, * up, * glu, * result;
    mca_htp::VerifyReasons reasons;
    std::vector<htp_opnode> nodes;
    std::vector<ggml_tensor *> retained;

    explicit Fixture(int tokens, bool extra = false) {
        // Logical 2048x512, 512x2048, top-8 HEXQ2K. Expert views address
        // runtime slots, with one extra physical slot for cache management.
        ctx = ggml_init({24 * 1024 * 1024, nullptr, false});
        check(ctx != nullptr, "context");
        graph = ggml_new_graph_custom(ctx, 128, false);
        buffer.buft = &buft;
        buffer.usage = GGML_BACKEND_BUFFER_USAGE_COMPUTE;
        act = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 2048, 1, tokens);
        ids = ggml_new_tensor_2d(ctx, GGML_TYPE_I32, 8, tokens);
        auto w = [&](int k, int n) {
            auto * bank = ggml_new_tensor_3d(ctx, GGML_TYPE_Q2_K, k, n, 10);
            ggml_set_name(bank, "moe_cache.hvx5.offline");
            check(bank->nb[2] == 344064, "projection stride from HEXQ2K");
            auto * view = ggml_view_3d(ctx, bank, k, n, 9, bank->nb[1], bank->nb[2], 0);
            ggml_set_name(view, "moe_cache.view");
            ggml_hexagon_tensor_set_flags(view, HTP_TENSOR_WEIGHT | HTP_TENSOR_TILED);
            return view;
        };
        gate = ggml_mul_mat_id(ctx, w(2048, 512), act, ids);
        up = ggml_mul_mat_id(ctx, w(2048, 512), act, ids);
        glu = ggml_swiglu_split(ctx, gate, up);
        result = ggml_mul_mat_id(ctx, w(512, 2048), glu, ids);
        ggml_set_output(result);
        ggml_build_forward_expand(graph, result);
        if (extra) ggml_build_forward_expand(graph, ggml_silu(ctx, glu));
        for (int i = 0; i < graph->n_nodes; ++i) graph->nodes[i]->buffer = &buffer;
    }

    void lower(bool f16) {
        ggml_backend_graph_optimize_params params{};
        params.user_data = this;
        params.add_alloc_dep = [](void * context, ggml_tensor * t, ggml_tensor * end) {
            auto * self = static_cast<Fixture *>(context);
            check(end == self->result, "lifetime ends at down");
            self->retained.push_back(t);
        };
        mca_htp::retain_group_inputs(graph, &params);
        opt_oplower = f16;
        htp_lower_reset_graph(graph);
        htp_fusion_tag_graph(graph);
        for (int i = 0; i < graph->n_nodes; ++i) {
            auto * t = graph->nodes[i];
            if (ggml_op_is_empty(t->op)) continue;
            htp_opnode node(htp_op_remap(t), t);
            check(htp_kparams_solve(&session, node), "production solver");
            if (nodes.empty() || !htp_fusion_try_fuse(&session, nodes.back(), node))
                nodes.push_back(std::move(node));
        }
        htp_fusion_optimize_nodes(&session, graph, nodes);
        htp_lower_graph(&session, graph, nodes);
    }
    void fuse() { htp_fusion_verify_nodes(&session, graph, nodes, false, &reasons); }
    ~Fixture() { ggml_free(ctx); }
};

static void verify_pages(const htp_opnode & pair, const htp_opnode & down, bool fused = true) {
    mca_htp::ExpertPlanes pages;
    ggml_tensor planes[HTP_MM_MAX_PAGES][3]{};
    for (unsigned p = 0; p < 3; ++p) {
        const auto * bank = p < 2 ? pair.inputs[p]->view_src : down.inputs[0]->view_src;
        pages.base[p] = bank;
        for (unsigned k = 0; k < HTP_MM_MAX_PAGES; ++k) {
            auto & t = planes[k][p];
            t = *bank;
            t.ne[2] = HTP_MM_PAGE_SLOTS;
            t.nb[3] = t.nb[2] * t.ne[2];
            pages.planes[k][p] = &t;
        }
    }
    for (unsigned count = 1; count <= HTP_MM_MAX_PAGES; ++count) {
        pages.count = count;
        for (const auto * plan : { &pair, &down }) {
            auto physical = *plan;
            const auto flags = plan->kparams<htp_mm_kernel_params>()->flags;
            check(pages.attach(physical), "attach real solver page descriptors");
            check(physical.kparams<htp_mm_kernel_params>()->flags == (flags | HTP_MM_FLAG_Q2K_PAGES),
                  "attach preserves selected kernel");
            const unsigned width = plan == &pair ? 2 : 1;
            check(physical.inputs.size() == htp_mmid_page_input(width - 1, count - 1) + 1,
                  "descriptor count");
            for (unsigned p = 0; p < width; ++p) {
                for (unsigned k = 0; k < count; ++k) {
                    check(physical.inputs[htp_mmid_page_input(p, k)] == &planes[k][width == 2 ? p : 2],
                          "physical plane follows projection");
                }
            }
            if (width == 2) {
                for (unsigned k = count; k < HTP_MM_MAX_PAGES; ++k)
                    check(!physical.inputs[htp_mmid_page_input(0, k)], "unused plane is absent");
            }
            const unsigned logical_inputs = width == 2 || fused ? 4 : 3;
            check(plan->inputs.size() == logical_inputs && plan->kparams<htp_mm_kernel_params>()->flags == flags &&
                  !(flags & HTP_MM_FLAG_Q2K_PAGES) &&
                  std::equal(plan->inputs.begin(), plan->inputs.end(), physical.inputs.begin()),
                  "cached plan and logical inputs unchanged");
            check(!pages.attach(physical), "cannot attach twice");
        }
    }
}

static void full_submission(int tokens, bool f16, unsigned mode) {
    Fixture f(tokens);
    f.session.hmx = mode != 0;
    opt_mm_select = mode == 2 ? 2 : 3;
    f.lower(f16);
    f.fuse();
    check(f.retained.empty() && f.nodes.size() == 3 && f.nodes[0].opcode == HTP_OP_MUL_MAT_ID_NX &&
          f.nodes[1].opcode == HTP_OP_GLU_SWIGLU && f.nodes[2].opcode == HTP_OP_MUL_MAT_ID,
          "full submissions retain the original projection and SwiGLU graph");
    for (unsigned j : {0u, 2u}) {
        const auto * kp = f.nodes[j].kparams<htp_mm_kernel_params>();
        check(!kp->glu_op && !(kp->flags & HTP_MM_FLAG_Q2K_PARTIAL), "no verification flags in a full submission");
        if (mode && tokens > 8) {
            check(kp->n_hmx && kp->kernel_type ==
                  (mode == 2 ? HTP_MM_KERNEL_HMX_F16_2D : HTP_MM_KERNEL_HMX_W8A8_2D),
                  "normal prefill HMX selection preserved");
        } else {
            check(!kp->n_hmx && (kp->kernel_type == HTP_MM_KERNEL_HVX_QUANT_BLOCK ||
                  kp->kernel_type == HTP_MM_KERNEL_HVX_QUANT_ROW), "single token and no-HMX selection");
        }
    }
    verify_pages(f.nodes[0], f.nodes[2], false);
    opt_mm_select = 3;
}

static void execute(int tokens, bool f16, unsigned hvx) {
    Fixture f(tokens);
    f.session.hvx = hvx;
    f.lower(f16);
    check(f.retained.size() == 3 && std::count(f.retained.begin(), f.retained.end(), f.act) == 1,
          "gate, up and activation retained");
    check(f.nodes.size() == 3 && f.nodes[0].opcode == HTP_OP_MUL_MAT_ID_NX, "real NX projection");
    const auto * intermediate = f.nodes[1].dst();
    check(intermediate->type == (f16 ? GGML_TYPE_F16 : GGML_TYPE_F32), "selected activation precision");
    check((f.nodes[2].inputs[1] == f.glu && intermediate == f.glu) == !f16,
          "old pointer guard rejects independent F16 descriptors");
    f.fuse();
    check(f.reasons.counts[mca_htp::DownCandidates] == 1 &&
          f.reasons.counts[mca_htp::DownAccepted] == 1 && f.nodes.size() == 2, "down fusion accepted");
    auto & pair = f.nodes[0];
    auto & down = f.nodes[1];
    if (f16) {
        for (int i : {1, 3}) {
            check(std::any_of(down.dummy.begin(), down.dummy.end(),
                  [&](const auto & d) { return d.get() == down.inputs[i]; }), "lowered input owner survives erase");
        }
    }
    check(mca_htp_can_group_down(pair, down), "grouping accepted");
    verify_pages(pair, down);
    auto swapped = pair;
    std::swap(swapped.node, swapped.fused[0]);
    std::swap(swapped.inputs[0], swapped.inputs[1]);
    std::swap(swapped.outputs[0], swapped.outputs[1]);
    check(mca_htp_can_group_down(swapped, down), "up-first order");
    std::swap(swapped.outputs[0], swapped.outputs[1]);
    check(!mca_htp_can_group_down(swapped, down), "incorrect producer order");
    auto * addr = f.result->data;
    for (const auto * source : {pair.outputs[0], pair.outputs[1], pair.inputs[2], pair.inputs[3]}) {
        f.result->data = source->data;
        check(mca_htp_group_reason(pair, down) == mca_htp::GroupAlias, "live input alias rejected");
    }
    f.result->data = addr;
    auto forged = *down.inputs[1];
    forged.src[0] = f.up->src[0];
    down.inputs[1] = &forged;
    check(!mca_htp_can_group_down(pair, down), "same address, different logical producer");
}

int main() {
    for (int n = 2; n <= 8; ++n)
        for (bool half : {false, true})
            for (unsigned hvx : {4u, 6u, 8u}) execute(n, half, hvx);
    for (int n : {1, 9, 16, 31, 32})
        for (bool half : {false, true})
            for (unsigned mode : {0u, 2u, 3u}) full_submission(n, half, mode);
    std::puts("HEXQ2K full submissions: 30 graphs, 180 page bindings, HVX and HMX F16/W8A8");
    using namespace mca_htp;
    auto refuse = [](VerifyReason reason, auto perturb) {
        Fixture f(6);
        f.lower(true);
        perturb(f);
        const auto original = f.nodes[2].inputs[1];
        f.fuse();
        check(f.nodes.size() == 3 && f.nodes[2].inputs[1] == original &&
              f.nodes[2].fused.empty() && f.reasons.counts[reason] == 1 &&
              f.reasons.counts[DownCandidates] == 1 && !f.reasons.counts[DownAccepted],
              "refusal leaves execution graph intact");
    };
    refuse(DownKernel, [](Fixture & f) { f.nodes[2].kparams<htp_mm_kernel_params>()->n_hmx = 1; });
    refuse(DownKernel, [](Fixture & f) { f.nodes[2].kparams<htp_mm_kernel_params>()->scale_mask = 1; });
    refuse(DownPattern, [](Fixture & f) { f.nodes[1].opcode = HTP_OP_GLU_GEGLU; });
    refuse(DownLayout, [](Fixture & f) { f.ids->nb[1] += 4; });
    refuse(DownType, [](Fixture & f) { f.result->type = GGML_TYPE_I32; });
    refuse(DownUses, [](Fixture & f) { ggml_set_output(f.glu); });
    {
        Fixture f(3);
        f.lower(true);
        f.nodes.erase(f.nodes.begin(), f.nodes.begin() + 2);
        f.fuse();
        check(f.nodes.size() == 1 && f.reasons.counts[DownPattern] == 1 &&
              !f.reasons.counts[DownAccepted], "orphan down is not a fusion");
    }
    {
        Fixture f(5, true);
        f.lower(false);
        f.fuse();
        check(f.retained.empty() && f.reasons.counts[DownUses] == 1, "second consumer");
    }
    {
        Fixture f(5);
        f.lower(true);
        f.session.devices = 2;
        f.fuse();
        check(f.nodes.size() == 3 && !f.reasons.counts[DownCandidates], "multi-device bypass");
        f.session.devices = 1;
        opt_opfusion = HTP_FUSE_MUL_MAT_ID_NX;
        f.fuse();
        check(f.nodes.size() == 3 && !f.reasons.counts[DownCandidates], "disabled fusion bypass");
    }
    std::puts("HEXQ2K production solve/lower/fuse: 42 graphs (21 F16), 252 page bindings, alias, use count and fallback checks passed");
}
