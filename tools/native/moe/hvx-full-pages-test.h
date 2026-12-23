// Use the actual MMID mapper, HMX launch descriptors and HVX workers.
// Standalone hexagon-sim does not run the QuRT matrix work queue. Intercept
// the final HMX launches to check the DMA and scatter arguments separately.
#include "matmul-ops.c"

size_t htp_tensor_read(const htp_thread_t * th, void * dst, size_t bytes, const struct htp_tensor * src) {
    if (src->type != HTP_TYPE_I32 || src->size > bytes) abort();
    memcpy(dst, (const void *) (uintptr_t) src->data, src->size);
    (void) th;
    return src->size;
}

enum { PAGE_RANKS = 8, PAGE_WORKERS = 8, PAGE_ROW_BYTES = 256 };
static unsigned hmx_seen[2][8 * HTP_MM_PAGE_TOKENS];
static unsigned page_reads[16], page_tile_bytes;

static unsigned page_expert(unsigned i) {
    return (i + 3 * (i / 8)) % 8;
}

static int check_hmx_launch(struct htp_ops_context * op, const struct htp_mm_kernel_params * kp,
                            const hmx_mm_id_2d_params_t * launch, bool integer) {
    const unsigned cols = kp->n_weights;
    const unsigned tokens = op->src[cols + 1]->ne[1];
    if (integer != (kp->kernel_type == HTP_MM_KERNEL_HMX_W8A8_2D) ||
        launch->n_weights != (integer ? cols : 1) || launch->m != tokens ||
        launch->cur_a < 0 || launch->cur_a >= PAGE_RANKS ||
        launch->mapping_stride != tokens || launch->m_start || launch->m_end != 32) abort();
    for (unsigned i = 0; i < launch->n_weights; ++i) {
        const unsigned p = launch->dsts[i] == op->dsts[0]->data ? 0 : 1;
        if (p >= cols || launch->dsts[i] != op->dsts[p]->data) abort();
        for (unsigned r = 0; r < tokens; ++r) {
            const struct mmid_row_mapping row = launch->matrix_rows[launch->cur_a * tokens + r];
            const unsigned pos = row.i2 * 8 + row.i1;
            if (row.i2 >= tokens || row.i1 >= 8 || hmx_seen[p][pos]++ ||
                launch->weights[i] != page_probe.address[8 * p + page_expert(pos)]) abort();
        }
    }
    return 0;
}

int hmx_f16_mm_id_2d(struct htp_ops_context * op, const struct htp_mm_kernel_params * kp,
                      const hmx_mm_id_2d_params_t * p) {
    return check_hmx_launch(op, kp, p, false);
}

int hmx_w8a8_mm_id_2d(struct htp_ops_context * op, const struct htp_mm_kernel_params * kp,
                       const hmx_mm_id_2d_params_t * p) {
    return check_hmx_launch(op, kp, p, true);
}

// MV, normal MM and the 1-token down stream use different transfer sizes.
// Each owned output tile must be fetched exactly once from the right plane.
static dma_addr_t full_page_read(dma_addr_t address, size_t ds, size_t ss, size_t bytes, size_t rows) {
    if ((ds != 384 && ds != 336) || ss != 336 || bytes != 336 || !rows) abort();
    for (unsigned i = 0; i < page_probe.count; ++i) {
        const dma_addr_t offset = address - page_probe.address[i];
        if (offset >= page_probe.span) continue;
        if (offset != page_reads[i] || bytes * rows > page_probe.span - offset ||
            offset % page_tile_bytes || bytes * rows % page_tile_bytes) abort();
        page_reads[i] += bytes * rows;
        return (uintptr_t) ((uint8_t *) packed + i * page_probe.span + offset);
    }
    abort();
}

static int check_full_page(unsigned nt, unsigned k, unsigned cols, unsigned hmx) {
    static const int32_t slots[] = { 0, 1, 2, 45, 46, 89, 90, 133 };
    const unsigned n = k == 512 ? 2048 : 512;
    const unsigned nx = k == 512 ? 8 : 1;
    const unsigned groups = cols == 2 ? 2 : 1;
    const unsigned step = k / 32 * 336;
    const unsigned span = groups * step;
    const dma_addr_t base = sizeof(dma_addr_t) == 8 ? (dma_addr_t) UINT64_C(0x360000000) : 0x60000000;
    static ALIGN uint8_t result[2][256][PAGE_ROW_BYTES], reference[2][256][PAGE_ROW_BYTES];
    static ALIGN uint8_t scratch[HTP_DDR_SPAD_SIZE];
    static ALIGN uint8_t quantized[256 * 16 * HTP_MM_ACT_TILE_SIZE_Q8_1];
    static struct htp_context hctx;
    struct htp_ops_context * op = &hctx.octx;
    memset(op, 0, sizeof *op);
    op->ctx = &hctx;
    hctx.ddr_spad_base = scratch;
    hctx.ddr_spad_size = sizeof scratch;
    op->n_hvx = PAGE_WORKERS;
    op->n_hvx_div = init_fastdiv_values(PAGE_WORKERS);
    struct htp_mm_kernel_params * kp = (struct htp_mm_kernel_params *) op->kernel_params;
    *kp = (struct htp_mm_kernel_params) {
        .kernel_type = hmx == 2 ? HTP_MM_KERNEL_HMX_W8A8_2D : hmx ? HTP_MM_KERNEL_HMX_F16_2D :
                       nx * nt == 1 ? HTP_MM_KERNEL_HVX_QUANT_BLOCK : HTP_MM_KERNEL_HVX_QUANT_ROW,
        .n_hmx = !!hmx, .n_prefetch = 2, .tile_size = 336, .aligned_tile_size = 384, .n_weights = cols,
        .flags = HTP_MM_FLAG_Q2K_PAGES,
    };
    if (nt == 1 && k == 512) kp->flags |= HTP_MM_FLAG_Q2K_STREAM | HTP_MM_FLAG_Q2K_COMPACT | HTP_MM_FLAG_Q2K_SPARSE;
    int32_t ids[256];
    for (unsigned i = 0; i < 8 * nt; ++i) ids[i] = slots[page_expert(i)];
    struct htp_tensor act = { .type = HTP_TYPE_F32, .ne = { k, nx, nt, 1 }, .nb = {4, 4*k, 4*k*nx, 4*k*nx*nt} };
    struct htp_tensor routes = { .type = HTP_TYPE_I32, .size = nt * 32, .ne = { 8, nt, 1, 1 },
        .data = (uintptr_t) ids, .nb = {4, 32, nt * 32, nt * 32} };
    op->src[cols] = &act;
    op->src[cols + 1] = &routes;
    struct htp_tensor w[2][4], dst[2];
    page_probe.count = 8 * cols;
    page_probe.span = span;
    page_tile_bytes = step;
    if (page_probe.count * span > sizeof packed || groups * 128 > PAGE_ROW_BYTES) abort();
    for (unsigned p = 0; p < cols; ++p) {
        // Execute worker 0 only. Its real 32/64 output columns are retained.
        dst[p] = (struct htp_tensor) { .type = HTP_TYPE_F32, .data = (uintptr_t) result[p],
            .ne = {n, 8, nt, 1}, .nb = {4, PAGE_ROW_BYTES, 8 * PAGE_ROW_BYTES, 8 * nt * PAGE_ROW_BYTES} };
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
            page_probe.address[p * 8 + j * 2] = addr;
            page_probe.address[p * 8 + j * 2 + 1] = addr + (count - 1) * 344064;
        }
    }
    const uint32_t total = htp_mmid_slot_count(op->src, cols, kp);
    if (total != 134) return 1;
    ALIGN uint8_t id_stack[256];
    void * a = NULL;
    void * b = NULL;
    struct htp_mmid_mapping map = {0};
    if (htp_mmid_prepare_mapping(op, &routes, id_stack, sizeof id_stack, 8, total, nx * nt, &map, &a, &b)
            != HTP_STATUS_OK || a || b || map.n_active != 8) return 1;
    if (hmx) {
        memset(hmx_seen, 0, sizeof hmx_seen);
        const int rc = cols == 1 ? hmx_mm_op_matmul_id(op, &map) : hmx_mm_op_matmul_id_nx(op, &map);
        if (rc != HTP_STATUS_OK) return 1;
        for (unsigned p = 0; p < cols; ++p)
            for (unsigned i = 0; i < nt * 8; ++i) if (hmx_seen[p][i] != 1) return 1;
        return 0;
    }
    prepare(k);
    for (unsigned i = 0; i < page_probe.count; ++i) {
        for (unsigned j = 0; j < groups * k / 32; ++j) {
            uint8_t * tile = (uint8_t *) packed + i * span + j * 336;
            memcpy(tile, weights + (j % (k / 32)) * 384, 336);
            tile[13] ^= 17 * i + j;
        }
    }
    const unsigned stride = htp_mm_tiled_act_row_size(HTP_TYPE_Q2_K, k);
    if (stride * nx * nt > sizeof quantized) abort();
    for (unsigned i = 0; i < nx * nt; ++i) {
        for (unsigned j = 0; j < k; ++j) input[j] = (int32_t) random_bits() / 1073741824.f;
        quantize_row_f32_q8_1_s16_tiled(input, quantized + i * stride, k);
    }
    memset(result, 0x5a, sizeof result);
    memset(reference, 0x5a, sizeof reference);
    hvx_tiled_store_row_fn_t store = resolve_hvx_tiled_store_row_fn(4, false, 4);
    for (unsigned p = 0; p < cols; ++p) for (unsigned g = 0; g < groups; ++g) {
        for (unsigned i = 0; i < 8 * nt; ++i) {
            const uint8_t * source = (uint8_t *) packed + (p * 8 + page_expert(i)) * span + g * step;
            for (unsigned j = 0; j < k / 32; ++j) memcpy(weights + j * 384, source + j * 336, 336);
            tiled_vec_dot_q2_k_32x1(k, reference[p][i] + g * 128, weights,
                    quantized + (i % nx + (i / 8) * nx) * stride, 32, NULL, store);
        }
    }
    struct htp_mm_context mm = {
        .octx = op, .act = &act, .act_nrows = nx * nt, .vtcm_src0 = (uint8_t *) banks,
        .vtcm_src0_size_per_hvx = sizeof banks, .vtcm_dst = stage, .vtcm_dst_size_per_hvx = sizeof stage,
        .vtcm_act = quantized, .vtcm_act_stride = stride, .mm_div_ne11 = init_fastdiv_values(nx),
        .ids_data = map.ids_data, .matrix_row_counts = map.matrix_row_counts, .matrix_rows = map.matrix_rows,
        .mapping_stride = map.mapping_stride, .active_slots = map.active, .n_active = map.n_active,
        .src0_nrows_per_hvx = 32, .src0_row_end = n, .store_row = store, .vec_dot_32x1 = tiled_vec_dot_q2_k_32x1,
    };
    dma_ring ring = { .capacity = 32 };
    dma_queue q = { .ring0 = &ring };
    struct htp_thread_trace trace = {0};
    htp_thread_t th = { .trace = &trace, .dma_q = &q };
    memset(page_reads, 0, sizeof page_reads);
    eager_reads = nt & 1;
    resolve_page_read = full_page_read;
    const bool mv = nt * nx == 1;
    const work_queue_func_t worker = cols == 1 ? (mv ? hvx_mv_id_tiled : hvx_mm_id_tiled)
                                              : (mv ? hvx_mv_id_nx_tiled : hvx_mm_id_nx_tiled);
    worker(&th, PAGE_WORKERS, 0, &mm);
    resolve_page_read = NULL;
    if (head != tail || memcmp(result, reference, sizeof result)) return 1;
    for (unsigned i = 0; i < page_probe.count; ++i) if (page_reads[i] != span) return 1;
    return 0;
}

static int verify_full_pages(void) {
    const uint32_t before = state;
    const unsigned lengths[] = {1, 9, 16, 31, 32};
    unsigned hvx = 0, hmx = 0;
    for (unsigned i = 0; i < sizeof lengths / sizeof *lengths; ++i) {
        for (unsigned shape = 0; shape < 3; ++shape) {
            for (unsigned mode = 0; mode < (lengths[i] == 1 ? 1 : 3); ++mode) {
                if (check_full_page(lengths[i], shape ? 2048 : 512, shape == 2 ? 2 : 1, mode)) {
                    printf("page error tokens=%u shape=%u hmx=%u\n", lengths[i], shape, mode);
                    return 1;
                }
                if (mode) ++hmx;
                else ++hvx;
            }
        }
    }
    state = before;
    printf("full pages HVX workers=%u HMX dispatches=%u\n", hvx, hmx);
    return 0;
}
