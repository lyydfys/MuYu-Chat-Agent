// Exercise the actual sparse map, fused quantizer and one output tile of
// the down worker. Compare to ungrouped standalone GLU + Q8 + scalar-row
// projection. Every expert repeats across tokens at a different position.
static int verify_partition(unsigned nt, bool f16, bool packet) {
    enum { K = 512, M = 64, E = 8, W = 3, STEP = K / 32 * 336, STRIDE = K / 32 * 1280 };
    static ALIGN uint8_t gate[M * K * 4], up[M * K * 4], tmp[M * K * 4];
    static ALIGN uint8_t expected[M * STRIDE], actual[M * STRIDE], work[W * 4096];
    static ALIGN uint8_t refs[M][128], outputs[M][128];
    const unsigned rows = 8 * nt, bytes = K * (f16 ? 2 : 4);
    const unsigned elem = f16 ? 2 : 4;
    int32_t ids[M];
    uint64_t missing = 0;
    prepare(K);
    for (unsigned slot = 0; slot < E; ++slot) {
        for (unsigned j = 0; j < K / 32; ++j) {
            uint8_t * tile = (uint8_t *) packed + slot * STEP + j * 336;
            memcpy(tile, weights + j * 384, 336);
            tile[13] ^= slot;
        }
    }
    for (unsigned i = 0; i < rows; ++i) {
        ids[i] = (i + 5 * (i / 8)) % E;
        if (ids[i] == 2 || ids[i] == 4 || ids[i] == 7) missing |= 1ull << i;
    }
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
    memset(expected, 0xcd, rows * STRIDE);
    memset(actual, 0xcd, rows * STRIDE);
    memset(refs, 0xd3, sizeof refs);
    memset(outputs, 0xd3, sizeof outputs);
    if (f16) {
        swiglu_f16((const _Float16 *) gate, (const _Float16 *) up, (_Float16 *) tmp, rows, &glu);
        quantize_f16_q8_1_s16_tiled_kernel(tmp, expected, NULL, K, rows, bytes, STRIDE);
    } else {
        swiglu_f32((const float *) gate, (const float *) up, (float *) tmp, rows, &glu);
        quantize_f32_q8_1_s16_tiled_kernel(tmp, expected, NULL, K, rows, bytes, STRIDE);
    }
    hvx_tiled_store_row_fn_t store = resolve_hvx_tiled_store_row_fn(elem, false, 4);
    for (unsigned r = 0; r < rows; ++r) {
        for (unsigned j = 0; j < K / 32; ++j) {
            memcpy(weights + j * 384, (uint8_t *) packed + ids[r] * STEP + j * 336, 336);
        }
        tiled_vec_dot_q2_k_32x1(K, refs[r], weights, expected + r * STRIDE, 32, NULL, store);
    }
    static struct htp_context hctx;
    struct htp_ops_context * op = &hctx.octx;
    op->ctx = &hctx;
    struct htp_tensor w = { .data = (uintptr_t) packed, .type = HTP_TYPE_Q2_K,
        .ne = { K, 32, E, 1 }, .nb = {84, 168, STEP, E * STEP} };
    struct htp_tensor x = { .data = (uintptr_t) gate, .type = f16 ? HTP_TYPE_F16 : HTP_TYPE_F32,
        .ne = { K, 8, nt, 1 }, .nb = {elem, bytes, 8 * bytes, rows * bytes} };
    struct htp_tensor y = x;
    y.data = (uintptr_t) up;
    struct htp_tensor out = { .data = (uintptr_t) outputs, .type = x.type,
        .ne = {32, 8, nt, 1}, .nb = {elem, 128, 8 * 128, rows * 128} };
    op->src[0] = &w;
    op->src[1] = &x;
    op->src[3] = &y;
    op->dst = &out;
    struct htp_mm_kernel_params * kp = (struct htp_mm_kernel_params *) op->kernel_params;
    *kp = (struct htp_mm_kernel_params) {
        .n_prefetch = 2, .tile_size = 336, .aligned_tile_size = 384, .glu_op = HTP_OP_GLU_SWIGLU,
        .flags = HTP_MM_FLAG_Q2K_STREAM | HTP_MM_FLAG_Q2K_COMPACT | HTP_MM_FLAG_Q2K_SPARSE | HTP_MM_FLAG_Q2K_PARTIAL,
    };
    dma_ring ring = { .capacity = 32 };
    dma_queue q = { .ring0 = &ring };
    struct htp_thread_trace trace = {0};
    htp_thread_t th = { .trace = &trace, .dma_q = &q };
    struct htp_mm_context ctx = {
        .octx = op, .act = &x, .act_nrows = rows, .vtcm_src0 = (uint8_t *) banks,
        .vtcm_src0_size_per_hvx = nt == 2 ? 12288 : 98304, .vtcm_dst = work, .store_row = store,
        .vtcm_dst_size_per_hvx = 4096, .vtcm_act = actual, .vtcm_act_stride = STRIDE,
        .mm_div_ne11 = init_fastdiv_values(8), .src0_nrows_per_hvx = 32, .src0_row_end = 32,
        .vec_dot_32x1 = tiled_vec_dot_q2_k_32x1,
    };
    if (packet) {
        ctx.packet_act = true;
        ctx.vtcm_act_stride = K / 256 * sizeof(struct hvx_mmid_packet);
    }
    static struct htp_mmid_sparse sparse;
    struct htp_mmid_mapping map = {0};
    int32_t part[16] = { [2] = 2 | (4 << 16), [3] = 7, [14] = HTP_MM_GROUP_TAG };
    eager_reads = f16;
    for (unsigned pass = 0; pass < 2; ++pass) {
        part[15] = pass ? -3 : 3;
        if (!htp_mmid_sparse_map(&map, &sparse, ids, nt, E, part)) return 1;
        ctx.selected_rows = map.selected_rows;
        ctx.n_selected = map.n_selected;
        ctx.active_slots = map.active;
        ctx.n_active = map.n_active;
        ctx.matrix_rows = map.matrix_rows;
        ctx.mapping_stride = map.mapping_stride;
        ctx.matrix_row_counts = map.matrix_row_counts;
        group_sources[0] = (uintptr_t) gate;
        group_sources[1] = (uintptr_t) up;
        group_stride = bytes;
        group_count = rows;
        group_allowed = pass ? missing : ((UINT64_MAX >> (64 - rows)) ^ missing);
        group_seen[0] = group_seen[1] = 0;
        for (unsigned i = 0; i < W; ++i) hvx_mmid_swiglu_quant(&th, W, i, &ctx);
        group_stride = 0;
        if (head != tail || group_seen[0] != group_allowed || group_seen[1] != group_allowed) return 1;
        group_weights = (uintptr_t) packed;
        group_step = STEP;
        weight_seen = 0;
        const unsigned delayed = (1u << 2) | (1u << 4) | (1u << 7);
        weight_allowed = pass ? delayed : (255u ^ delayed);
        hvx_mm_id_tiled(&th, 1, 0, &ctx);
        group_step = 0;
        if (head != tail || weight_seen != weight_allowed) return 1;
        for (unsigned r = 0; r < rows; ++r) {
            if (!pass && (missing & (1ull << r))) {
                for (unsigned j = 0; j < 128; ++j) if (outputs[r][j] != 0xd3) return 1;
            } else {
                if (memcmp(refs[r], outputs[r], 128)) return 1;
                if (packet) {
                    for (unsigned b = 0; b < K / 256; ++b)
                        if (!same_packet((const struct hvx_mmid_packet *) (actual + r * ctx.vtcm_act_stride) + b,
                                         expected + r * STRIDE + b * 10240)) return 1;
                } else if (memcmp(expected + r * STRIDE, actual + r * STRIDE, STRIDE)) return 1;
            }
        }
    }
    for (unsigned i = 0; i < E; ++i) part[2 + i / 2] = (int32_t) ((i & ~1u) | ((i | 1u) << 16));
    part[15] = E;
    if (!htp_mmid_sparse_map(&map, &sparse, ids, nt, E, part) || map.n_selected || map.n_active) return 1;
    part[15] = -E;
    if (!htp_mmid_sparse_map(&map, &sparse, ids, nt, E, part) || map.n_selected != rows) return 1;
    part[2] = 0;
    if (htp_mmid_sparse_map(&map, &sparse, ids, nt, E, part)) return 1;
    return 0;
}

static int verify_partitions(void) {
    unsigned cases = 0;
    for (unsigned n = 2; n <= 8; ++n) {
        for (unsigned f16 = 0; f16 <= 1; ++f16) {
            printf("partition tokens=%u f16=%u\n", n, f16);
            for (unsigned packet = 0; packet <= 1; ++packet) {
                if (verify_partition(n, f16, packet)) return 1;
                ++cases;
            }
        }
    }
    printf("partition cases=%u\n", cases);
    return 0;
}
