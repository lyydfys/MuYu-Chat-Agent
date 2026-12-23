// Arithmetic belongs to the HVX simulator test. Here run real GGML views,
// HTP shape solvers, generic fusion and lowering before the late rewrite.
#include "htp-fusion.h"
#include "htp-kparams.h"
#include "htp/dflash2-conv.h"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <vector>

int opt_mm_select = 3, opt_mm_fwht = 0, opt_fa_select = 3, opt_fa_split = 1, opt_li_select = 2;
int opt_gdn_select = 2, opt_ssm_select = 2, opt_ar_select = 2, opt_ar_scatter = 1;
int opt_opfusion = 1, opt_oplower = 1, opt_rt_repack = 1, opt_verbose = 0;
struct ggml_hexagon_session {
    unsigned hvx = 6, devices = 1;
    size_t vtcm = 8 * 1024 * 1024;
};
uint32_t htp_session_mdev_count(const ggml_hexagon_session * s) { return s->devices; }
uint32_t htp_session_n_hvx(const ggml_hexagon_session * s) { return s->hvx; }
uint32_t htp_session_n_hmx(const ggml_hexagon_session *) { return 1; }
size_t htp_session_vtcm_size(const ggml_hexagon_session * s) { return s->vtcm; }
const char * htp_session_name(const ggml_hexagon_session *) { return "offline"; }
std::string htp_opnode::name() const { return node ? node->name : "empty"; }

namespace {
using T = ggml_tensor;
constexpr int C = 16;

void check(bool condition, const char * message) {
    if (!condition) {
        std::fprintf(stderr, "DFlash2 failure: %s\n", message);
        std::exit(1);
    }
}

struct Fixture {
    ggml_hexagon_session session;
    ggml_backend_buffer_type buft{};
    ggml_backend_buffer buffer{};
    ggml_context * ctx;
    ggml_cgraph * graph;
    int H, G, rows, length;
    std::vector<htp_opnode> nodes;
    std::vector<T *> dyn, pre, sums, blocks, coeffs, weights, delays, inputs, outputs;
    std::vector<std::pair<T *, T *>> retained;

    explicit Fixture(int n, int len, int pairs = 1, bool no_alloc = false, int hidden = 2048)
        : H(hidden), G(hidden / C), rows(n), length(len) {
        ctx = ggml_init({64u << 20, nullptr, no_alloc});
        check(ctx != nullptr, "context");
        graph = ggml_new_graph_custom(ctx, 2048, false);
        buffer.buft = &buft;
        buffer.usage = GGML_BACKEND_BUFFER_USAGE_COMPUTE;
        T * x = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, H, n);
        T * proj = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, H, 4 * G);
        T * body = ggml_new_tensor_2d(ctx, GGML_TYPE_Q4_0, H, H);
        ggml_hexagon_tensor_set_flags(proj, HTP_TENSOR_WEIGHT | HTP_TENSOR_TILED);
        ggml_hexagon_tensor_set_flags(body, HTP_TENSOR_WEIGHT | HTP_TENSOR_TILED);
        for (int i = 0; i < pairs; ++i) {
            T * base = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, H, 2, 2);
            T * norm = ggml_rms_norm(ctx, x, 1e-6f);
            inputs.push_back(norm);
            T * dynamic = ggml_mul_mat(ctx, proj, norm);
            dyn.push_back(dynamic);
            T * a = make_side(norm, dynamic, base, 0);
            pre.push_back(a);
            T * middle = ggml_mul_mat(ctx, body, a);
            blocks.push_back(middle);
            T * b = make_side(middle, dynamic, base, 1);
            sums.push_back(b);
            x = ggml_add(ctx, b, x);
            outputs.push_back(x);
        }
        ggml_set_output(x);
        ggml_build_forward_expand(graph, x);
    }

    T * make_side(T * x, T * dyn, T * base, int side) {
        int n = rows / length;
        auto * seq = ggml_reshape_3d(ctx, x, H, length, n);
        auto * d = ggml_reshape_4d(ctx, dyn, G, 2, 2, rows);
        auto * slice = ggml_view_3d(ctx, d, G, 2, rows, d->nb[1], d->nb[3], side * d->nb[2]);
        coeffs.push_back(slice);
        auto * copy = ggml_reshape_4d(ctx, ggml_cont(ctx, slice), 1, G, 2, rows);
        auto * repeat = ggml_repeat_4d(ctx, copy, C, G, 2, rows);
        auto * plane = ggml_view_1d(ctx, base, 2 * H, side * base->nb[2]);
        auto * w = ggml_add(ctx, repeat, ggml_reshape_4d(ctx, plane, C, G, 2, 1));
        weights.push_back(w);
        T * terms[2]{};
        for (int tap = 0; tap < 2; ++tap) {
            T * value = seq;
            if (tap) {
                auto * prefix = ggml_view_3d(ctx, seq, H, length - 1, n, seq->nb[1], seq->nb[2], 0);
                value = ggml_pad_ext(ctx, prefix, 0, 0, 1, 0, 0, 0, 0, 0);
                delays.push_back(value);
            }
            auto * view = ggml_view_4d(ctx, w, C, G, 1, rows, w->nb[1], w->nb[2], w->nb[3], tap * w->nb[2]);
            auto * filter = ggml_reshape_2d(ctx, ggml_cont(ctx, view), H, rows);
            terms[tap] = ggml_mul(ctx, filter, ggml_reshape_2d(ctx, value, H, rows));
        }
        return ggml_add(ctx, terms[0], terms[1]);
    }

    void retain() {
        ggml_backend_graph_optimize_params params{};
        params.user_data = this;
        params.add_alloc_dep = [](void * obj, T * t, T * until) {
            static_cast<Fixture *>(obj)->retained.emplace_back(t, until);
        };
        htp_fusion_retain_dflash2(graph, &params);
    }

    void lower(bool fp16, bool nx = true) {
        opt_oplower = fp16;
        opt_opfusion = nx ? 1 : HTP_FUSE_DFLASH2_CONV;
        retain();
        for (int i = 0; i < graph->n_nodes; ++i) graph->nodes[i]->buffer = &buffer;
        htp_lower_reset_graph(graph);
        htp_fusion_tag_graph(graph);
        for (int i = 0; i < graph->n_nodes; ++i) {
            T * t = graph->nodes[i];
            if (ggml_op_is_empty(t->op)) continue;
            htp_opnode node(htp_op_remap(t), t);
            check(htp_kparams_solve(&session, node), "unfused solver");
            if (nodes.empty() || !htp_fusion_try_fuse(&session, nodes.back(), node))
                nodes.push_back(std::move(node));
        }
        htp_fusion_optimize_nodes(&session, graph, nodes);
        htp_lower_graph(&session, graph, nodes);
    }

    int fuse() {
        htp_fusion_dflash2_nodes(&session, graph, nodes);
        return int(std::count_if(nodes.begin(), nodes.end(), [](const auto & n) {
            return n.opcode == HTP_OP_DFLASH2_CONV;
        }));
    }

    ~Fixture() { ggml_free(ctx); }
};

void valid(int rows, int length, bool half, bool nx, int count, int hidden = 2048) {
    Fixture f(rows, length, count, false, hidden);
    f.lower(half, nx);
    check(f.retained.size() == size_t(4 * count), "four lifetimes per projection");
    for (int i = 0; i < count; ++i) {
        check(f.retained[4 * i] == std::make_pair(f.inputs[i], f.pre[i]), "pre activation lifetime");
        check(f.retained[4 * i + 3] == std::make_pair(f.dyn[i], f.outputs[i]), "dynamic survives body");
    }
    const auto before = f.nodes.size();
    check(f.fuse() == count * 2, "all pre/post convolutions");
    check(f.nodes.size() + (nx ? 16 : 17) * count == before, "only matched operations removed");
    int pairs = 0;
    for (const auto & node : f.nodes) {
        if (node.opcode != HTP_OP_DFLASH2_CONV) continue;
        const auto * kp = node.kparams<htp_dflash2_params>();
        const int step = pairs / 2;
        const bool post = (pairs++ % 2) != 0;
        check(kp->protocol == HTP_VERIFY_GROUP_VERSION && kp->block == unsigned(length) &&
              kp->side == unsigned(post), "protocol, length and direction");
        check(node.inputs.size() == (post ? 4 : 3) && node.outputs.size() == 1, "residual layout");
        check(node.inputs[0]->data == (post ? f.blocks[step] : f.inputs[step])->data, "hidden identity");
        check(node.inputs[1]->data == f.dyn[step]->data, "same projection");
        check(node.inputs[2]->type == GGML_TYPE_F32, "base precision");
        check(node.dst()->data == (post ? f.outputs[step] : f.pre[step])->data, "destination");
        check((node.inputs[1]->type == GGML_TYPE_F16) == half, "actual lowering retained");
    }
    const auto after = f.nodes.size();
    check(f.fuse() == 2 * count && after == f.nodes.size(), "idempotent rewrite");
}

void negatives() {
    for (unsigned mode = 0; mode < 10; ++mode) {
        Fixture f(8, 8);
        if (mode == 0) ggml_set_output(f.weights[0]);
        if (mode == 1) ggml_build_forward_expand(f.graph, ggml_silu(f.ctx, f.coeffs[0]));
        if (mode == 2) ggml_set_output(f.sums[0]);
        f.lower(true);
        if (mode == 3) f.session.devices = 2;
        if (mode == 4) f.session.vtcm = 1024;
        if (mode == 5) opt_opfusion = HTP_FUSE_BINARY_NX;
        if (mode == 6) f.coeffs[0]->view_offs += 4;
        if (mode == 7) f.delays[0]->op_params[8] = 1;
        if (mode == 8) f.weights[0]->src[1]->src[0]->view_offs += 4;
        if (mode == 9) f.session.hvx = 0;
        const int expected = mode == 2 ? 2 : (mode < 2 || (mode >= 6 && mode <= 8)) ? 1 : 0;
        check(f.fuse() == expected, "unsafe or disabled graph remains unfused");
        if (mode == 2) {
            for (const auto & node : f.nodes) {
                if (node.opcode == HTP_OP_DFLASH2_CONV) check(node.inputs.size() == 3, "observable sum");
            }
            check(f.nodes.back().opcode == HTP_OP_ADD, "residual kept separate");
        }
    }
}

void allocation_guards() {
    {
        Fixture f(8, 8, 10, true);
        check(!f.dyn[0]->data, "allocation pending");
        opt_opfusion = 1;
        f.retain();
        check(f.retained.size() == 40, "real preallocation phase");
    }
    {
        Fixture f(8, 8);
        f.lower(false);
        // An intervening body output reuses the dynamic projection storage.
        // A backend which did not retain it must keep the late convolution.
        for (auto & node : f.nodes) {
            if (node.node == f.blocks[0]) {
                auto overwritten = *node.dst();
                overwritten.data = f.dyn[0]->data;
                node.outputs[0] = node.add_dummy(overwritten);
            }
        }
        check(f.fuse() == 1, "dynamic overwrite between side and use");
    }
    {
        Fixture f(8, 8);
        f.lower(false);
        f.outputs[0]->data = static_cast<uint8_t *>(f.blocks[0]->data) + 128;
        check(f.fuse() == 1, "partial in-place overlap");
    }
    {
        Fixture f(8, 8);
        f.lower(false);
        f.outputs[0]->data = f.blocks[0]->data;
        check(f.fuse() == 2, "all input reads precede exact in-place store");
    }
    {
        Fixture f(8, 8);
        f.lower(true);
        auto * base = f.weights[0]->src[1]->src[0]->src[0];
        ggml_hexagon_tensor_set_flags(base, HTP_TENSOR_TILED);
        check(f.fuse() == 0, "tiled base must not be read as flat floats");
    }
    {
        Fixture f(8, 8);
        ggml_build_forward_expand(f.graph, ggml_silu(f.ctx, f.sums[0]));
        f.lower(true);
        check(f.fuse() == 2, "shared post side remains computable");
        for (const auto & node : f.nodes)
            if (node.opcode == HTP_OP_DFLASH2_CONV) check(node.inputs.size() == 3, "shared sum retained");
    }
}
} // namespace

int main() {
    for (int k = 1; k <= 7; ++k) {
        Fixture f(2, 2);
        auto * table = ggml_new_tensor_2d(f.ctx, GGML_TYPE_I32, 1, 80000);
        auto * indices = ggml_new_tensor_1d(f.ctx, GGML_TYPE_I32, 16 * k);
        auto * ids = ggml_get_rows(f.ctx, table, indices);
        htp_opnode gather(htp_op_remap(ids), ids);
        check(ids->type == GGML_TYPE_I32 && htp_kparams_solve(&f.session, gather),
              "DFlash2 I32 selector gather on HTP");
        auto supported = [&](T * op) {
            htp_opnode node(htp_op_remap(op), op);
            return htp_kparams_solve(&f.session, node);
        };
        auto * logits = ggml_new_tensor_2d(f.ctx, GGML_TYPE_F32, 248320, k);
        check(supported(ggml_top_k(f.ctx, logits, 16)), "full-vocabulary selector top-k");
        auto * rows = ggml_new_tensor_2d(f.ctx, GGML_TYPE_F32, 272, k + 1);
        check(supported(ggml_pad(f.ctx, rows, 2048 - 272, 0, 0, 0)), "packed lattice");
        if (k > 1) {
            auto * pred = ggml_new_tensor_3d(f.ctx, GGML_TYPE_F32, 256, 16, k - 1);
            auto * gate = ggml_new_tensor_3d(f.ctx, GGML_TYPE_F32, 256, 1, k - 1);
            auto * score = ggml_new_tensor_3d(f.ctx, GGML_TYPE_F32, 16, 16, k - 1);
            auto * unary = ggml_new_tensor_3d(f.ctx, GGML_TYPE_F32, 16, 1, k - 1);
            check(supported(ggml_mul(f.ctx, pred, gate)), "selector gate broadcast");
            check(supported(ggml_add(f.ctx, score, unary)), "selector unary broadcast");
        }
    }
    for (bool fp16 : {false, true}) for (bool nx : {false, true}) {
        for (int n = 2; n <= 8; ++n) valid(n, n, fp16, nx, 1);
        valid(8, 4, fp16, nx, 1);
        valid(8, 8, fp16, nx, 10);
        valid(8, 8, fp16, nx, 5, 3072);
        valid(8, 4, fp16, nx, 1, 3072);
    }
    {
        Fixture f(8, 8, 1, false, 2304);
        f.lower(true);
        check(f.fuse() == 0, "unaligned hidden size remains unfused");
    }
    {
        Fixture f(8, 8, 1, false, 4608);
        f.lower(true);
        check(f.fuse() == 0, "oversized hidden size remains unfused");
    }
    negatives();
    allocation_guards();
    std::puts("DFlash2 host: 44 valid graphs including 4 with 20 convolutions and 8 at 3072 channels, 18 guards");
}
