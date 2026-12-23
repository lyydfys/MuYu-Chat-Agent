// Drive both production workers through base + three extension planes.
// Mimic DDR in the shim so the suite needs no 90 MiB dummy allocation.
// v81 starts beyond 4 GiB, which also makes a narrowing cast detectable.
static struct {
    dma_addr_t address[16];
    unsigned span, count, allowed, seen;
} page_probe;

static dma_addr_t resolve_page(dma_addr_t address, size_t ds, size_t ss, size_t bytes, size_t rows) {
    if (ds != 336 || ss != 336 || bytes != 336 || bytes * rows != page_probe.span) abort();
    for (unsigned i = 0; i < page_probe.count; ++i) {
        if (address != page_probe.address[i]) continue;
        const unsigned bit = 1u << i;
        if (!(page_probe.allowed & bit) || (page_probe.seen & bit)) abort();
        page_probe.seen |= bit;
        return (uintptr_t) ((uint8_t *) packed + i * page_probe.span);
    }
    abort();
}

static int verify_paged_worker(unsigned projections) {
    enum { E = 8, NT = 2, WORKERS = 8, ROW = 2048 * 4 };
    // First and last expert of the base and each 44-slot page.
    static const int32_t slots[E] = { 0, 1, 2, 45, 46, 89, 90, 133 };
    const unsigned k = projections == 1 ? 512 : 2048;
    const unsigned n = projections == 1 ? 2048 : 512;
    const unsigned groups = projections == 1 ? 1 : 2;
    const unsigned step = k / 32 * 336;
    const unsigned nx = projections == 1 ? 8 : 1;
    const unsigned span = groups * step;
    const dma_addr_t base = sizeof(dma_addr_t) == 8 ? (dma_addr_t) UINT64_C(0x360000000) : 0x60000000;
    static ALIGN float raw[E * NT * 512];
    static ALIGN uint8_t packets[E * NT * 2 * 384];
    static ALIGN uint8_t result[2][E * NT][ROW], reference[2][E * NT][ROW];
    static struct htp_context hctx;
    struct htp_ops_context * op = &hctx.octx;
    memset(op, 0, sizeof *op);
    op->ctx = &hctx;
    op->n_hvx = WORKERS;
    op->n_hvx_div = init_fastdiv_values(WORKERS);
    struct htp_mm_kernel_params * kp = (struct htp_mm_kernel_params *) op->kernel_params;
    *kp = (struct htp_mm_kernel_params) {
        .kernel_type = HTP_MM_KERNEL_HVX_QUANT_ROW,
        .n_prefetch = 4, .tile_size = 336, .aligned_tile_size = 384, .n_weights = projections,
        .flags = HTP_MM_FLAG_Q2K_STREAM | HTP_MM_FLAG_Q2K_COMPACT | HTP_MM_FLAG_Q2K_SPARSE |
                 HTP_MM_FLAG_Q2K_PARTIAL | HTP_MM_FLAG_Q2K_PAGES,
    };
    int32_t ids[E * NT];
    for (unsigned i = 0; i < E * NT; ++i) ids[i] = slots[(i + 3 * (i / E)) % E];
    struct htp_tensor act = { .type = HTP_TYPE_F32, .ne = { k, nx, NT, 1 } };
    struct htp_tensor routes = { .type = HTP_TYPE_I32, .size = sizeof ids, .ne = { E, NT, 1, 1 },
        .data = (uintptr_t) ids, .nb = {4, E * 4, E * NT * 4, E * NT * 4} };
    op->src[projections] = &act;
    op->src[projections + 1] = &routes;
    struct htp_tensor w[2][4], dst[2];
    page_probe.count = E * projections;
    page_probe.span = span;
    if (page_probe.count * span > sizeof packed) abort();
    prepare(k);
    for (unsigned p = 0; p < projections; ++p) {
        dst[p] = (struct htp_tensor) { .type = HTP_TYPE_F32, .data = (uintptr_t) result[p],
            .ne = {n, E, NT, 1}, .nb = {4, ROW, E * ROW, E * NT * ROW} };
        op->dsts[p] = &dst[p];
        for (unsigned j = 0; j < 4; ++j) {
            const unsigned count = j ? 44 : 2;
            const dma_addr_t addr = base + (4 * p + j) * 0x1000000;
            w[p][j] = (struct htp_tensor) {
                .data = addr, .size = 344064 * count, .type = HTP_TYPE_Q2_K,
                .flags = HTP_TENSOR_WEIGHT | (j ? 0 : HTP_TENSOR_TILED),
                .ne = {k, n, count, 1}, .nb = {84, k / 256 * 84, 344064, 344064 * count},
            };
            op->src[j ? 4 + 3 * p + j - 1 : p] = &w[p][j];
            page_probe.address[p * E + j * 2] = addr;
            page_probe.address[p * E + j * 2 + 1] = addr + (count - 1) * 344064;
        }
    }
    const uint32_t total = htp_mmid_slot_count(op->src, projections, kp);
    if (total != 134) return 1;
    for (unsigned i = 0; i < page_probe.count; ++i) {
        for (unsigned j = 0; j < groups * k / 32; ++j) {
            uint8_t * tile = (uint8_t *) packed + i * span + j * 336;
            memcpy(tile, weights + (j % (k / 32)) * 384, 336);
            tile[13] ^= 17 * i + j;
        }
    }
    for (unsigned i = 0; i < nx * NT * k; ++i) raw[i] = (int32_t) random_bits() / 1073741824.f;
    memset(result, 0x5a, sizeof result);
    memset(reference, 0x5a, sizeof reference);
    hvx_tiled_store_row_fn_t store = resolve_hvx_tiled_store_row_fn(4, false, 4);
    for (unsigned r = 0; r < E * NT; ++r) {
        const unsigned e = (r + 3 * (r / E)) % E;
        quantize_row_f32_q8_1_s16_tiled(raw + (r % nx + (r / E) * nx) * k, activations[0], k);
        for (unsigned p = 0; p < projections; ++p) {
            for (unsigned g = 0; g < groups; ++g) {
                const uint8_t * source = (uint8_t *) packed + (p * E + e) * span + g * step;
                for (unsigned j = 0; j < k / 32; ++j) memcpy(weights + j * 384, source + j * 336, 336);
                tiled_vec_dot_q2_k_32x1(k, reference[p][r] + g * 128, weights, activations[0], 32, NULL, store);
            }
        }
    }
    struct htp_mm_context mm = {
        .octx = op, .act = &act, .act_nrows = nx * NT, .vtcm_src0 = (uint8_t *) banks,
        .vtcm_src0_size_per_hvx = sizeof banks, .vtcm_dst = stage, .vtcm_dst_size_per_hvx = sizeof stage,
        .vtcm_act = packets, .vtcm_act_size_per_hvx = sizeof packets,
        .vtcm_act_raw = (uint8_t *) raw, .vtcm_act_raw_stride = k * 4, .mm_div_ne11 = init_fastdiv_values(nx),
        .src0_nrows_per_hvx = 32, .src0_row_end = n, .store_row = store,
    };
    dma_ring ring = { .capacity = 32 };
    dma_queue q = { .ring0 = &ring };
    struct htp_thread_trace trace = {0};
    htp_thread_t th = { .trace = &trace, .dma_q = &q };
    static struct htp_mmid_sparse sparse;
    struct htp_mmid_mapping map = {0};
    int32_t part[16] = { [2] = 1 | (45 << 16), [3] = 89 | (133 << 16), [14] = HTP_MM_GROUP_TAG };
    for (unsigned pass = 0; pass < 2; ++pass) {
        part[15] = pass ? -4 : 4;
        if (!htp_mmid_sparse_map(&map, &sparse, ids, NT, total, part)) return 1;
        mm.matrix_row_counts = map.matrix_row_counts;
        mm.matrix_rows = map.matrix_rows;
        mm.mapping_stride = map.mapping_stride;
        mm.active_slots = map.active;
        mm.n_active = map.n_active;
        if (!hvx_mmid_prepare_packets(&mm, kp, projections)) return 1;
        hvx_mmid_packet_quant(&th, 1, 0, &mm);
        page_probe.allowed = (pass ? 0xaaaa : 0x5555) & ((1u << page_probe.count) - 1);
        page_probe.seen = 0;
        eager_reads = pass;
        resolve_page_read = resolve_page;
        if (projections == 1) hvx_mm_id_tiled(&th, WORKERS, 0, &mm);
        else hvx_mm_id_nx_tiled(&th, WORKERS, 0, &mm);
        resolve_page_read = NULL;
        if (head != tail || page_probe.seen != page_probe.allowed) return 1;
        if (!pass) {
            for (unsigned r = 0; r < E * NT; ++r) {
                if (!(ids[r] & 1)) continue;
                for (unsigned p = 0; p < projections; ++p)
                    for (unsigned j = 0; j < ROW; ++j) if (result[p][r][j] != 0x5a) return 1;
            }
        }
    }
    return memcmp(result, reference, sizeof result) != 0;
}

static int verify_paged_workers(void) {
    const uint32_t before = state;
    for (unsigned p = 1; p <= 2; ++p) {
        if (verify_paged_worker(p)) {
            printf("paged worker mismatch projections=%u\n", p);
            return 1;
        }
    }
    state = before;
    printf("paged workers=2\n");
    return 0;
}
