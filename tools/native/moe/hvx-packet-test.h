// The reference is the existing expanded Q8 quantizer and 32x1 dot.
// Test original row positions, full scale bits and signed pair sums.
static int same_packet(const struct hvx_mmid_packet * p, const uint8_t * expanded) {
    for (unsigned t = 0; t < 8; ++t) {
        const uint8_t * tile = expanded + t * HTP_MM_ACT_TILE_SIZE_Q8_1;
        for (unsigned j = 0; j < 8; ++j)
            if (memcmp(p->q + 8 * t + j, tile + j * 128, 4)) return 0;
        if (memcmp(&p->scale, tile + 8 * 128, 4) || memcmp(&p->sums[t], tile + 9 * 128, 4)) return 0;
    }
    return 1;
}

static int verify_packets(unsigned k, bool f16, unsigned count) {
    enum { NROWS = 8, GROUPS = 3, GUARD = 128, ROW = GROUPS * 128 };
    static ALIGN uint8_t raw[NROWS * 8 * 512 * 4];
    static ALIGN uint8_t actual[NROWS * 8 * 512 / 256 * 384 + GUARD];
    static ALIGN uint8_t result[8 * NROWS * ROW + GUARD], reference[sizeof result];
    static struct htp_ops_context op;
    const unsigned proj = k == 512 ? 1 : 2;
    const unsigned n = proj == 1 ? 2048 : 512;
    const unsigned n1 = proj == 1 ? 8 : 1;
    const unsigned n_rows = n1 * NROWS;
    const unsigned elem = f16 ? 2 : 4, bytes = k * elem;
    const unsigned step = k / 32 * 336;
    const unsigned stride = k / 256 * sizeof(struct hvx_mmid_packet);
    struct htp_tensor act = { .type = f16 ? HTP_TYPE_F16 : HTP_TYPE_F32, .ne = {k, n1, NROWS, 1} };
    struct htp_tensor w = { .type = HTP_TYPE_Q2_K, .ne = {k, n, 11, 1} };
    struct htp_tensor dst = { .type = act.type, .data = (uintptr_t) result,
        .ne = {n, 8, NROWS, 1}, .nb = {elem, ROW, 8 * ROW, 8 * NROWS * ROW} };
    for (unsigned i = 0; i < proj; ++i) {
        op.src[i] = &w;
        op.dsts[i] = &dst;
    }
    struct htp_mm_kernel_params kp = {
        .n_prefetch = 2u << ((count - 1) % 4), .tile_size = 336, .aligned_tile_size = 384,
        .flags = HTP_MM_FLAG_Q2K_STREAM | HTP_MM_FLAG_Q2K_COMPACT | HTP_MM_FLAG_Q2K_SPARSE,
    };
    static uint32_t slots[] = { 3 };
    uint32_t row_count = 9;
    struct htp_mm_context mm = {
        .octx = &op, .act = &act, .act_nrows = n_rows, .active_slots = slots,
        .n_active = 1, .mapping_stride = 8, .matrix_row_counts = &row_count,
        .mm_div_ne11 = init_fastdiv_values(n1),
        .vtcm_act = actual, .vtcm_act_raw = raw, .vtcm_act_raw_stride = bytes,
        .vtcm_act_size_per_hvx = n_rows * stride, .vtcm_src0_size_per_hvx = sizeof banks,
        .vtcm_dst_size_per_hvx = sizeof stage,
    };
    struct mmid_row_mapping rows[NROWS];
    for (unsigned i = 0; i < NROWS; ++i) {
        rows[i].i1 = proj == 1 ? i : (i + 3) % 8;
        rows[i].i2 = i;
    }
    if (hvx_mmid_prepare_packets(&mm, &kp, proj) || mm.packet_act) return 1;
    row_count = count;
    kp.flags |= HTP_MM_FLAG_FWHT;
    if (hvx_mmid_prepare_packets(&mm, &kp, proj) || mm.packet_act) return 1;
    kp.flags &= ~HTP_MM_FLAG_FWHT;
    kp.scale_mask = 1;
    if (hvx_mmid_prepare_packets(&mm, &kp, proj) || mm.packet_act) return 1;
    kp.scale_mask = 0;
    --mm.vtcm_act_size_per_hvx;
    if (hvx_mmid_prepare_packets(&mm, &kp, proj) || mm.packet_act) return 1;
    ++mm.vtcm_act_size_per_hvx;
    if (!hvx_mmid_prepare_packets(&mm, &kp, proj) || mm.vtcm_act_stride != stride) return 1;
    struct htp_thread_trace trace = {0};
    dma_ring ring = { .capacity = 32 };
    dma_queue q = { .ring0 = &ring };
    htp_thread_t th = { .trace = &trace, .dma_q = &q };
    prepare(k);
    uint8_t * source = (uint8_t *) packed;
    for (unsigned g = 0; g < GROUPS; ++g) {
        for (unsigned i = 0; i < k / 32; ++i)
            memcpy(source + g * step + i * 336, weights + i * 384, 336);
        source[g * step + 11] ^= g;
    }
    memset(actual, 0x62, sizeof actual);
    memset(reference, 0x7a, sizeof reference);
    for (unsigned i = 0; i < n_rows * k; ++i) {
        float x = (int32_t) random_bits() / 536870912.f;
        if (i < 256) x = 0;
        else if (i < 512) x = (i & 1) ? -65504.0f : 65504.0f;
        else if (i < 768) x = (i & 1) ? -0.0001f : 0.0001f;
        if (f16) ((__fp16 *) raw)[i] = x;
        else ((float *) raw)[i] = x;
    }
    for (unsigned i = 0; i < 5; ++i) hvx_mmid_packet_quant(&th, 5, i, &mm);
    for (unsigned i = 0; i < GUARD; ++i) if (actual[n_rows * stride + i] != 0x62) return 1;
    hvx_tiled_store_row_fn_t store = resolve_hvx_tiled_store_row_fn(elem, false, 4);
    for (unsigned r = 0; r < count; ++r) {
        const unsigned a = rows[r].i1 % n1 + rows[r].i2 * n1;
        const unsigned d = rows[r].i1 + rows[r].i2 * 8;
        if (f16) quantize_row_f16_q8_1_s16_tiled((const __fp16 *) raw + a * k, activations[0], k);
        else quantize_row_f32_q8_1_s16_tiled((float *) raw + a * k, activations[0], k);
        for (unsigned b = 0; b < k / 256; ++b) {
            if (!same_packet((const struct hvx_mmid_packet *) (actual + a * stride) + b,
                             activations[0] + b * 10240)) {
                printf("activation packet row=%u block=%u\n", r, b);
                return 1;
            }
        }
        for (unsigned g = 0; g < GROUPS; ++g) {
            for (unsigned t = 0; t < k / 32; ++t)
                memcpy(weights + t * 384, source + g * step + t * 336, 336);
            tiled_vec_dot_q2_k_32x1(k, reference + d * ROW + g * 32 * elem,
                                    weights, activations[0], 32, NULL, store);
        }
    }
    for (unsigned mode = 0; mode < 2; ++mode) {
        ring.capacity = mode ? 32 : 8;
        eager_reads = (count & 1) != 0;
        memset(result, 0x7a, sizeof result);
        struct hvx_mmid_q2_k_stream stream = {0};
        if (!hvx_mmid_q2_k_strip(&mm, &th, &kp, &dst, rows, count, (uintptr_t) source, 0,
                GROUPS, NULL, 0, store, (uint8_t *) banks, stage, &stream)) return 1;
        if (!!stream.pending.count != !!mode) return 1;
        hvx_mmid_q2_k_finish(&stream, &mm, &th, stage);
        if (head != tail || memcmp(result, reference, sizeof reference)) {
            for (unsigned i = 0; i < sizeof result; ++i) {
                if (result[i] != reference[i]) {
                    printf("packet stream=%u row=%u byte=%u got=%02x expected=%02x fifo=%u/%u\n",
                           mode, i / ROW, i % ROW, result[i], reference[i], head, tail);
                    break;
                }
            }
            return 1;
        }
    }
    return 0;
}

static int packet_suite(void) {
    unsigned cases = 0;
    for (unsigned k = 512; k <= K_MAX; k *= 4) {
        for (unsigned f16 = 0; f16 <= 1; ++f16) {
            for (unsigned n = 1; n <= 8; ++n) {
                if (verify_packets(k, f16, n)) {
                    printf("packet mismatch k=%u f16=%u rows=%u\n", k, f16, n);
                    return 1;
                }
                cases += 2;
            }
        }
    }
    printf("packet cases=%u\n", cases);
    if (verify_paged_workers()) return 1;
    return 0;
}
