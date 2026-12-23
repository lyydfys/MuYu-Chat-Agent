// Included after the simulator's deferred DMA implementation. Compare the
// optimized workers with the actual standalone operators, byte for byte.
#include "glu-ops.c"
#if !defined(HVX_PARTITION_ONLY)
#include "gated-delta-net-ops.c"

static int verify_down(unsigned tokens, bool f16) {
    enum { K = 512, M = 64, W = 3, STRIDE = K / 32 * HTP_MM_ACT_TILE_SIZE_Q8_1 };
    static ALIGN uint8_t gate[M * K * 4], up[M * K * 4], tmp[M * K * 4];
    static ALIGN uint8_t expected[M * STRIDE], actual[M * STRIDE], work[W * 4096];
    const unsigned rows = 8 * tokens, bytes = K * (f16 ? 2 : 4);
    for (unsigned i = 0; i < rows * K; ++i) {
        const float x = (int32_t) random_bits() / 268435456.f;
        const float y = (int32_t) random_bits() / 536870912.f;
        if (f16) {
            ((_Float16 *) gate)[i] = x;
            ((_Float16 *) up)[i] = y;
        } else {
            ((float *) gate)[i] = x;
            ((float *) up)[i] = y;
        }
    }
    struct htp_glu_context glu = {
        .src0_row_size_aligned = bytes, .src1_row_size_aligned = bytes, .dst_row_size_aligned = bytes, .nc = K,
    };
    memset(expected, 0xcd, sizeof expected);
    memset(actual, 0xcd, sizeof actual);
    if (f16) {
        swiglu_f16((const _Float16 *) gate, (const _Float16 *) up, (_Float16 *) tmp, rows, &glu);
        quantize_f16_q8_1_s16_tiled_kernel(tmp, expected, NULL, K, rows, bytes, STRIDE);
    } else {
        swiglu_f32((const float *) gate, (const float *) up, (float *) tmp, rows, &glu);
        quantize_f32_q8_1_s16_tiled_kernel(tmp, expected, NULL, K, rows, bytes, STRIDE);
    }
    struct htp_tensor x = { .data = (uintptr_t) gate, .type = f16 ? HTP_TYPE_F16 : HTP_TYPE_F32 };
    struct htp_tensor y = { .data = (uintptr_t) up, .type = x.type };
    static struct htp_ops_context op;
    op.src[3] = &y;
    struct htp_thread_trace trace = {0};
    htp_thread_t th = { .trace = &trace };
    struct htp_mm_context ctx = {
        .octx = &op, .act = &x, .act_nrows = rows, .vtcm_src0 = (uint8_t *) banks,
        .vtcm_src0_size_per_hvx = (tokens & 1) ? 12288 : 98304, .vtcm_dst = work,
        .vtcm_dst_size_per_hvx = 4096, .vtcm_act = actual, .vtcm_act_stride = STRIDE,
    };
    eager_reads = tokens & 2;
    for (unsigned i = 0; i < W; ++i) hvx_mmid_swiglu_quant(&th, W, i, &ctx);
    if (head == tail && !memcmp(expected, actual, sizeof expected)) return 0;
    printf("swiglu mismatch tokens=%u f16=%d\n", tokens, f16);
    return 1;
}

static int verify_gdn(unsigned nt, bool f16, bool replay, bool eager) {
    enum { SV = 128, H = 5, W = 2, T = 8, P = 10, ROW = SV * SV, ATT = H * T * SV };
    static ALIGN uint8_t inputs[5][ATT * 4], scratch[W * 256 * 1024];
    static ALIGN float initial[2 * H * ROW], result[2][ATT + T * H * ROW];
    static ALIGN float pending[3][P * H * SV * 2];
    static struct htp_ops_context op;
    struct htp_tensor src[9] = {0}, dst = {0}, cache = {0};
    memset(&op, 0, sizeof op);
    for (unsigned i = 0; i < 5; ++i) {
        const unsigned width = i == 4 || (i == 3 && nt != 3) ? 1 : SV;
        const unsigned size = f16 && i < 3 ? 2 : 4;
        const unsigned nh = i < 2 ? 2 : H;
        src[i] = (struct htp_tensor) {
            .data = (uintptr_t) inputs[i], .type = size == 2 ? HTP_TYPE_F16 : HTP_TYPE_F32,
            .ne = {width, nh, nt, 1}, .nb = {size, width * size, nh * width * size, nt * nh * width * size},
        };
        for (unsigned j = 0; j < width * nh * nt; ++j) {
            const float v = (int32_t) random_bits() / 17179869184.f;
            if (size == 2) ((__fp16 *) inputs[i])[j] = v;
            else ((float *) inputs[i])[j] = v;
        }
        op.src[i] = &src[i];
    }
    for (unsigned i = 0; i < 2 * H * ROW; ++i) initial[i] = (int32_t) random_bits() / 8589934592.f;
    src[5].data = (uintptr_t) initial;
    op.src[5] = &src[5];
    op.dst = &dst;
    dst.type = f16 ? HTP_TYPE_F16 : HTP_TYPE_F32;
    op.dsts[1] = (nt & 1) ? &cache : NULL;
    struct htp_gdn_kernel_params p = {
        .S_v = SV, .H = H, .n_seqs = 1, .n_tokens = nt, .K = nt == 4 ? 1 : nt == 7 ? 3 : nt,
        .kda = nt == 3, .scale = 0.0883883476f, .state_seq_stride = H * ROW, .state_size_per_snap = H * ROW,
        .div_H = init_fastdiv_values(H), .div_q1 = init_fastdiv_values(2), .div_k1 = init_fastdiv_values(2),
        .div_rq3 = init_fastdiv_values(1), .div_rk3 = init_fastdiv_values(1),
    };
    const int32_t id = 1;
    const int32_t counts[] = { 0, 0, 0, 1, 3, 4, -1, 10, 17 };
    if (replay) {
        p.K = 1;
        for (unsigned i = 0; i < 3; ++i) {
            const unsigned width = i == 2 && !p.kda ? 1 : SV;
            const unsigned nh = i == 0 ? 2 : H;
            const unsigned n = i == 2 ? 2 * P : P;
            for (unsigned j = 0; j < n * nh * width; ++j) {
                pending[i][j] = (int32_t) random_bits() / 17179869184.f;
            }
            src[6 + i] = (struct htp_tensor) {
                .data = (uintptr_t) pending[i], .type = HTP_TYPE_F32, .ne = {width, nh, n, 1},
                .nb = {4, width * 4, nh * width * 4, n * nh * width * 4},
            };
            op.src[6 + i] = &src[6 + i];
        }
    }
    struct htp_gdn_context ctx = {
        .octx = &op, .kparams = &p, .vtcm_base = scratch, .nrows = H,
        .ids_data = !replay && (nt & 1) ? &id : NULL, .ids_type = HTP_TYPE_I32,
        .replay = replay, .keep = replay && nt != 4 && nt != 7, .n_rep_data = counts + nt, .n_pend = P,
        .load_q = f16 ? gdn_load_vec_f16_to_f32 : gdn_load_vec_f32,
        .load_k = f16 ? gdn_load_vec_f16_to_f32 : gdn_load_vec_f32,
        .load_v = f16 ? gdn_load_vec_f16_to_f32 : gdn_load_vec_f32,
        .store_out = f16 ? gdn_store_vec_f16 : gdn_store_vec_f32,
        .step_fn = p.kda ? gdn_step_kda_f32 : gdn_step_scalar_f32,
    };
    htp_gdn_vtcm_layout_build(&ctx.layout, SV, W);
    if (ctx.layout.total_bytes > sizeof scratch) return 1;
    struct htp_thread_trace trace = {0};
    htp_thread_t th = { .trace = &trace };
    eager_reads = eager;
    memset(result, 0xab, sizeof result);
    for (int pass = 0; pass < 2; ++pass) {
        dst.data = (uintptr_t) result[pass];
        cache.data = (uintptr_t) (result[pass] + ATT);
        memset(scratch, 0x5d + pass, sizeof scratch);
        work_queue_func_t task = pass ? gated_delta_net_f32_verify_thread : gated_delta_net_f32_pp_thread;
        for (unsigned i = 0; i < W; ++i) task(&th, W, i, &ctx);
        if (head != tail) return 1;
    }
    if (!memcmp(result[0], result[1], sizeof result[0])) return 0;
    printf("gdn mismatch tokens=%u f16=%d K=%u replay=%d keep=%d\n", nt, f16, (unsigned) p.K, replay, ctx.keep);
    return 1;
}
#endif
