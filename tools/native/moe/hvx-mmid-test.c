// Standalone simulator regression. Compile with the same include path as the HTP skeleton.
#include "matmul-hvx.h"
#include <hexagon_sim_timer.h>
#include <stdio.h>
#include <stdlib.h>

// Run with deferred transfers to catch premature output reuse. Also complete
// reads on enqueue to catch a DMA overwriting the weights still in use.
struct transfer {
    dma_data data;
    size_t dst_stride, src_stride, bytes, rows;
};
static struct transfer transfers[32];
static unsigned head, tail;
static bool eager_reads;
static unsigned reads, read_bytes, writes, flushes;
// While a group is running, a read of an unready activation is a failure
// even if a later scatter would happen to hide it in the final tensor.
static uintptr_t group_sources[2];
static unsigned group_stride, group_count;
static uint64_t group_allowed, group_seen[2];
static uintptr_t group_weights;
static unsigned group_step, weight_allowed, weight_seen;
// The paged tests model large, disjoint DDR planes. Translate only the
// expected tile reads into simulator memory, after validating the address.
static dma_addr_t (*resolve_page_read)(dma_addr_t, size_t, size_t, size_t, size_t);
static void fake_transfer(struct transfer t) {
    for (size_t i = 0; i < t.rows; ++i) {
        memcpy((uint8_t *) (uintptr_t) t.data.dst + i * t.dst_stride,
               (const uint8_t *) (uintptr_t) t.data.src + i * t.src_stride, t.bytes);
    }
}
static bool fake_dma_push(dma_queue * q, dma_data data, size_t ds, size_t ss, size_t size, size_t rows) {
    (void) q;
    if (tail - head >= 32) abort();
    if (resolve_page_read && rows > 1) data.src = resolve_page_read(data.src, ds, ss, size, rows);
    if (group_step) {
        const uintptr_t offset = (uintptr_t) data.src - group_weights;
        if (offset < 8 * group_step) {
            const unsigned bit = 1u << (offset / group_step);
            if (offset % group_step || !(weight_allowed & bit) || (weight_seen & bit) ||
                    !rows || size + (rows - 1) * ss != group_step) abort();
            weight_seen |= bit;
        }
    }
    if (group_stride) {
        for (unsigned s = 0; s < 2; ++s) {
            const uintptr_t offset = (uintptr_t) data.src - group_sources[s];
            if (offset >= group_stride * group_count) continue;
            if (offset % group_stride || size != group_stride || ss != group_stride) abort();
            for (unsigned i = 0; i < rows; ++i) {
                const unsigned r = offset / group_stride + i;
                if (r >= group_count || !(group_allowed & (1ull << r)) || (group_seen[s] & (1ull << r))) abort();
                group_seen[s] |= 1ull << r;
            }
        }
    }
    struct transfer t = {data, ds, ss, size, rows};
    if (rows > 1) {
        ++reads;
        read_bytes += size * rows;
        if (eager_reads) {
            fake_transfer(t);
            t.rows = 0;
        }
    } else {
        ++writes;
    }
    transfers[tail++ % 32] = t;
    return true;
}
static dma_data fake_dma_pop(dma_queue * q) {
    (void) q;
    if (head >= tail) abort();
    struct transfer t = transfers[head++ % 32];
    fake_transfer(t);
    return t.data;
}
static void fake_dma_flush(dma_queue * q) {
    ++flushes;
    while (head != tail) fake_dma_pop(q);
}
static void fake_dma_sync_write(dma_queue * q, dma_addr_t dst, const void * src, size_t bytes) {
    if (head != tail) abort();
    memcpy((void *) (uintptr_t) dst, src, bytes);
    ++writes;
    (void) q;
}
#define dma_queue_push fake_dma_push
#define dma_queue_pop fake_dma_pop
#define dma_queue_flush fake_dma_flush
#define dma_sync_write fake_dma_sync_write
#include "matmul-hvx.c"

#define K_MAX 2048
#define ALIGN __attribute__((aligned(128)))
static ALIGN uint8_t weights[K_MAX / 32 * 384];
static ALIGN uint8_t activations[4][K_MAX / 32 * 1280];
static ALIGN float input[K_MAX], scale[32];
static ALIGN uint8_t ref[4][256], paired[4][256], full[4][256], triple[3][256];
static uint32_t state = 1000003;
static uint32_t random_bits(void) {
    state = state * 1664525u + 1013904223u;
    return state;
}

#if !defined(HVX_CORRECTNESS_ONLY)
static inline uint64_t cycles(void) {
    return hexagon_sim_read_pcycles();
}
#define HVX_SAMPLE(name) uint64_t name = cycles()
#else
#define HVX_SAMPLE(name) ((void) 0)
#endif

static void prepare(unsigned n) {
    for (unsigned k = 0; k < n / 32; ++k) {
        uint8_t * tile = weights + 384 * k;
        for (int i = 0; i < 320; ++i) tile[i] = random_bits() >> 24;
        for (int i = 0; i < 8; ++i) {
            __fp16 v = (1 + (random_bits() >> 24)) * ((k & 4) ? -0.0005f : 0.0002f);
            memcpy(tile + 320 + i * sizeof(v), &v, sizeof(v));
        }
    }
    for (int i = 0; i < 32; ++i) scale[i] = (random_bits() >> 24) / 80.0f;
    for (int r = 0; r < 4; ++r) {
        for (unsigned i = 0; i < n; ++i) input[i] = (int32_t) random_bits() / 1073741824.f;
        quantize_row_f32_q8_1_s16_tiled(input, activations[r], n);
    }
}

static int run(unsigned n, unsigned valid, unsigned size, int scaled, unsigned offset) {
    const float * s = scaled ? scale : NULL;
    hvx_tiled_store_row_fn_t store = scaled ? resolve_hvx_tiled_store_row_scaled_fn(size, scaled == 2) :
        resolve_hvx_tiled_store_row_fn(size, false, sizeof(float));
    memset(ref, 0xcc, sizeof ref);
    memset(paired, 0xcc, sizeof paired);
    memset(full, 0xcc, sizeof full);
    memset(triple, 0xcc, sizeof triple);
    const uint8_t * x[] = { activations[2], activations[0], activations[3], activations[1] };
    uint8_t * dst[] = { full[0]+offset, full[1]+offset, full[2]+offset, full[3]+offset };
    HVX_SAMPLE(c1);
    for (int i = 0; i < 4; ++i)
        tiled_vec_dot_q2_k_32x1(n, ref[i]+offset, weights, x[i], valid, s, store);
    HVX_SAMPLE(c2);
    for (int i = 0; i < 4; i += 2)
        tiled_vec_dot_q2_k_32x2(n, paired[i]+offset, paired[i+1]+offset, weights,
                                x[i], x[i+1], valid, s, s, store);
    HVX_SAMPLE(c4);
    tiled_vec_dot_q2_k_32x4(n, dst, weights, x, valid, s, store);
    HVX_SAMPLE(end);
    HVX_SAMPLE(base3_start);
    tiled_vec_dot_q2_k_32x2(n, paired[0]+offset, paired[1]+offset, weights,
                            x[0], x[1], valid, s, s, store);
    tiled_vec_dot_q2_k_32x1(n, paired[2]+offset, weights, x[2], valid, s, store);
    HVX_SAMPLE(base3_end);
    uint8_t * tri_dst[] = { triple[0]+offset, triple[1]+offset, triple[2]+offset };
    HVX_SAMPLE(tri_start);
    hvx_mmid_q2_k_dot3(n, tri_dst, weights, x, valid, s, store);
    HVX_SAMPLE(tri_end);
#if !defined(HVX_CORRECTNESS_ONLY)
    if (c2 <= c1 || c4 <= c2 || end <= c4 || base3_end <= base3_start || tri_end <= tri_start) {
        puts("cycle counter unavailable");
        return 1;
    }
#endif
    if (memcmp(ref, paired, sizeof ref) || memcmp(ref, full, sizeof ref) ||
            memcmp(ref, triple, sizeof triple)) {
        printf("mismatch k=%u valid=%u size=%u scale=%d offset=%u\n", n, valid, size, scaled, offset);
        return 1;
    }
#if !defined(HVX_CORRECTNESS_ONLY)
    if (valid == 32 && scaled == 0) {
        printf("k=%u size=%u cycles singles=%llu pairs=%llu four=%llu three_baseline=%llu three_shared=%llu\n", n, size,
               (unsigned long long)(c2-c1), (unsigned long long)(c4-c2), (unsigned long long)(end-c4),
               (unsigned long long)(base3_end-base3_start), (unsigned long long)(tri_end-tri_start));
    }
#endif
    return 0;
}

enum { TILES = 37, DIM = 32 * TILES - 7, PREFETCH = 4 };
static ALIGN uint8_t packed[TILES][K_MAX / 32 * 336];
static ALIGN uint8_t banks[HTP_MM_MAX_PREFETCH][sizeof weights], stage[4096];
static ALIGN float scales[TILES * 32];

static int routing(unsigned count, unsigned size, unsigned n, unsigned ne1, bool compact) {
    const struct mmid_row_mapping rows[] = {
        {6,1}, {2,0}, {1,1}, {7,0}, {0,1}, {1,0}, {3,1}, {0,0}
    };
    struct htp_tensor act = { .ne = {n, ne1, 2, 1} };
    struct htp_mm_context ctx = {
        .act = &act, .vtcm_act = activations[0], .vtcm_act_stride = sizeof(activations[0]),
        .mm_div_ne11 = init_fastdiv_values(ne1), .vtcm_src0_size_per_hvx = sizeof(banks),
        .vtcm_dst_size_per_hvx = sizeof(stage)
    };
    struct htp_tensor dst = { .type = size == 2 ? HTP_TYPE_F16 : HTP_TYPE_F32,
        .ne = {DIM, 8, 2, 1}, .nb = {size, 32 * TILES * 4, 8 * 32 * TILES * 4, 0} };
    struct htp_mm_kernel_params kp = {
        .n_prefetch = PREFETCH, .tile_size = 336, .aligned_tile_size = 384
    };
    struct htp_thread_trace trace = {0};
    dma_ring ring = { .capacity = 32 };
    dma_queue q = { .ring0 = &ring };
    htp_thread_t th = { .trace = &trace, .dma_q = &q };
    const unsigned first = 2;
    prepare(n);
    const unsigned step = n / 32 * 336;
    uint8_t * raw = (uint8_t *) packed;
    for (unsigned i = 0; i < TILES; ++i) {
        for (unsigned t = 0; t < n / 32; ++t) {
            memcpy(raw + i * step + t * 336, weights + t * 384, 336);
        }
        for (unsigned j = 0; j < 32; ++j) scales[i * 32 + j] = scale[j] + i * 0.03f;
        raw[i * step + 13] ^= i;
    }
    static ALIGN uint8_t target[16][TILES * 128], baseline[16][TILES * 128];
    dst.data = (uintptr_t) target;
    memset(target, 0x5e, sizeof target);
    memset(baseline, 0x5e, sizeof baseline);
    hvx_tiled_store_row_fn_t store = resolve_hvx_tiled_store_row_scaled_fn(size, false);
    for (unsigned i = first; i < TILES; ++i) {
        for (unsigned t = 0; t < n / 32; ++t) memcpy(weights + t * 384, raw + i * step + t * 336, 336);
        for (unsigned r = 0; r < count; ++r) {
            unsigned a = rows[r].i1 % ne1 + rows[r].i2 * ne1;
            unsigned d = rows[r].i1 + rows[r].i2 * 8;
            tiled_vec_dot_q2_k_32x1(n, baseline[d] + i * 32 * size, weights, activations[a],
                    MIN(32u, DIM - i * 32), scales + i * 32, store);
        }
    }
    struct hvx_mmid_q2_k_stream stream = {0};
    bool ok = hvx_mmid_q2_k_strip(&ctx, &th, &kp, &dst, rows, count, (dma_addr_t) raw, first,
            TILES, scales, 32, store, (uint8_t *) banks, stage, &stream);
    if (!ok || head != tail || memcmp(target, baseline, sizeof target)) {
        printf("scatter mismatch rows=%u size=%u n=%u ne1=%u\n", count, size, n, ne1);
        printf("accepted=%d fifo=%u/%u\n", ok, head, tail);
        int mismatches = 0;
        for (unsigned r = 0; r < 16; ++r) {
            for (unsigned j = 0; j < sizeof(target[r]); ++j) {
                if (target[r][j] != baseline[r][j] && ++mismatches <= 5)
                    printf("row %u byte %u result %u expected %u\n", r, j, target[r][j], baseline[r][j]);
            }
        }
        printf("total mismatches %d\n", mismatches);
        return 1;
    }
    kp.flags = HTP_MM_FLAG_Q2K_STREAM | (compact ? HTP_MM_FLAG_Q2K_COMPACT : 0);
    kp.n_prefetch = 2u << ((count - 1) % 4);
    ctx.vtcm_src0_size_per_hvx = n / 32 * 384 * kp.n_prefetch;
    eager_reads = size == 2;
    memset(target, 0x5e, sizeof target);
    reads = read_bytes = writes = flushes = 0;
    if (!hvx_mmid_q2_k_strip(&ctx, &th, &kp, &dst, rows, count, (dma_addr_t) raw, first,
            TILES, scales, 32, store, (uint8_t *) banks, stage, &stream)) return 1;
    if (!stream.pending.count || head == tail) return 1;
    hvx_mmid_q2_k_finish(&stream, &ctx, &th, stage);
    if (head != tail || flushes != 1 || read_bytes != step * (TILES - first) ||
            memcmp(target, baseline, sizeof target)) {
        printf("stream mismatch rows=%u size=%u n=%u depth=%u\n", count, size, n, kp.n_prefetch);
        return 1;
    }
    if (hvx_mmid_q2_k_strip(&ctx, &th, &kp, &dst, rows, 9, (dma_addr_t) raw, first,
            TILES, scales, 32, store, (uint8_t *) banks, stage, &stream)) return 1;
    ctx.vtcm_dst_size_per_hvx = 511;
    if (hvx_mmid_q2_k_strip(&ctx, &th, &kp, &dst, rows, count, (dma_addr_t) raw, first,
            TILES, scales, 32, store, (uint8_t *) banks, stage, &stream)) return 1;
    return 0;
}

// Drive the actual MMID workers over sparse experts and two projections.
// A nine-row group in the middle must drain the pipeline before fallback.
static int worker(unsigned n, unsigned depth, unsigned projections, unsigned fallback, bool eager, bool compact) {
    enum { E = 5, N = 128, S = 9 };
    const unsigned step = n / 32 * 336;
    uint8_t * raw = (uint8_t *) packed;
    prepare(n);
    for (unsigned i = 0; i < (E + 1) * (N / 32); ++i) {
        for (unsigned t = 0; t < n / 32; ++t) memcpy(raw + i * step + t * 336, weights + t * 384, 336);
        for (unsigned j = 0; j < 32; ++j) scales[i * 32 + j] = scale[j] + i * 0.03f;
        raw[i * step + 13] ^= i;
    }
    static struct htp_context hctx;
    struct htp_ops_context * op = &hctx.octx;
    op->ctx = &hctx;
    op->n_hvx_div = init_fastdiv_values(1);
    struct htp_mm_kernel_params * kp = (struct htp_mm_kernel_params *) op->kernel_params;
    *kp = (struct htp_mm_kernel_params) {
        .n_prefetch = depth, .tile_size = 336, .aligned_tile_size = 384, .n_weights = projections,
    };
    static ALIGN uint8_t target[2][16][N * 4], baseline[2][16][N * 4];
    struct htp_tensor act = { .ne = {n, 2, 2, 1} };
    struct htp_tensor src[2], dst[2];
    for (unsigned p = 0; p < projections; ++p) {
        src[p] = (struct htp_tensor) {
            .type = HTP_TYPE_Q2_K, .data = (uintptr_t) (raw + p * (N / 32) * step),
            .ne = {n, N, E, 1}, .nb = {84, n / 256 * 84, N / 32 * step, 0},
        };
        dst[p] = (struct htp_tensor) {
            .type = p ? HTP_TYPE_F32 : HTP_TYPE_F16, .data = (uintptr_t) target[p],
            .ne = {N, 8, 2, 1}, .nb = {p ? 4u : 2u, N * 4, 8 * N * 4, 0},
        };
        op->src[p] = &src[p];
        op->dsts[p] = &dst[p];
    }
    op->src[projections] = &act;
    uint32_t counts[E] = {1, 0, fallback == 1 ? 9u : 3u, fallback == 1 ? 2u : 8u, 4};
    struct mmid_row_mapping rows[E * S];
    unsigned id = 0;
    for (unsigned e = 0; e < E; ++e) {
        for (unsigned i = 0; i < counts[e]; ++i, ++id) {
            unsigned pos = (id * 7) % 16;
            rows[e * S + i] = (struct mmid_row_mapping) { pos % 8, pos / 8 };
        }
    }
    dma_ring ring = { .capacity = fallback == 2 ? 10u : 32u };
    dma_queue q = { .ring0 = &ring };
    struct htp_thread_trace trace = {0};
    htp_thread_t th = { .trace = &trace, .dma_q = &q };
    struct htp_mm_context ctx = {
        .octx = op, .act = &act, .vtcm_act = activations[0], .vtcm_act_stride = sizeof activations[0],
        .mm_div_ne11 = init_fastdiv_values(2), .matrix_row_counts = counts, .matrix_rows = rows,
        .mapping_stride = S, .src0_nrows_per_hvx = N, .src0_row_end = N,
        .vtcm_src0 = (uint8_t *) banks, .vtcm_src0_size_per_hvx = depth * (n / 32) * 384,
        .vtcm_dst = stage, .vtcm_dst_size_per_hvx = sizeof stage, .vec_dot_32x1 = tiled_vec_dot_q2_k_32x1,
        .store_row = resolve_hvx_tiled_store_row_fn(2, false, 4),
        .vtcm_scales = { scales, scales }, .scales_exp_stride = { N, 1 },
        .scales_ct_stride = { 32, 0 }, .scales_scalar_exp = { 0, 1 },
    };
    work_queue_func_t task = projections == 2 ? hvx_mm_id_nx_tiled : hvx_mm_id_tiled;
    eager_reads = eager;
    memset(target, 0x5a, sizeof target);
    task(&th, 1, 0, &ctx);
    if (head != tail) return 1;
    memcpy(baseline, target, sizeof target);
    memset(target, 0x5a, sizeof target);
    reads = read_bytes = writes = flushes = 0;
    kp->flags = HTP_MM_FLAG_Q2K_STREAM | (compact ? HTP_MM_FLAG_Q2K_COMPACT : 0);
    task(&th, 1, 0, &ctx);
    const unsigned expected_reads = 4 * projections * ((N / 32 + depth / 2 - 1) / (depth / 2));
    if (head != tail || memcmp(target, baseline, sizeof target) ||
            read_bytes != 4 * projections * N / 32 * step ||
            (!fallback && (reads != expected_reads || flushes != 1 || writes != 16 * projections)) ||
            (fallback == 2 && flushes != 4 * projections)) {
        printf("worker mismatch n=%u depth=%u projections=%u fallback=%u eager=%d reads=%u bytes=%u writes=%u flushes=%u\n",
                n, depth, projections, fallback, eager, reads, read_bytes, writes, flushes);
        return 1;
    }
    if (fallback != 1) {
        int32_t ids[16];
        for (unsigned e = 0; e < E; ++e) {
            for (unsigned i = 0; i < counts[e]; ++i) {
                struct mmid_row_mapping row = rows[e * S + i];
                ids[row.i2 * 8 + row.i1] = e;
            }
        }
        struct htp_mmid_mapping map = {0};
        static struct htp_mmid_sparse sparse;
        int32_t part[16] = {0};
        part[2] = 2 | (4 << 16);
        part[14] = HTP_MM_PARTITION_TAG;
        for (int pass = 0; pass < 3; ++pass) {
            part[15] = pass == 1 ? 2 : -2;
            if (!htp_mmid_sparse_map(&map, &sparse, ids, 2, E, pass ? part : NULL)) return 1;
            ctx.active_slots = map.active;
            ctx.n_active = map.n_active;
            ctx.matrix_rows = map.matrix_rows;
            ctx.mapping_stride = map.mapping_stride;
            ctx.matrix_row_counts = map.matrix_row_counts;
            if (pass != 2) memset(target, 0x5a, sizeof target);
            reads = read_bytes = writes = flushes = 0;
            task(&th, 1, 0, &ctx);
            if (head != tail || read_bytes != (pass ? 2u : 4u) * projections * N / 32 * step) return 1;
            if (pass != 1 && memcmp(target, baseline, sizeof target)) return 1;
            if (pass == 1) {
                for (unsigned j = 0; j < 16; ++j) {
                    if (ids[j] != 2 && ids[j] != 4) continue;
                    for (unsigned k = 0; k < N * 4; ++k) if (target[0][j][k] != 0x5a) return 1;
                }
            }
        }
        part[15] = -25;
        if (htp_mmid_sparse_map(&map, &sparse, ids, 2, E, part)) return 1;
        ids[0] = E;
        if (htp_mmid_sparse_map(&map, &sparse, ids, 2, E, NULL)) return 1;
    }
    return 0;
}

#include "hvx-paged-test.h"
#include "hvx-full-pages-test.h"
#include "hvx-packet-test.h"
#include "hvx-verify-test.h"
#include "hvx-partition-test.h"

int main(void) {
    setbuf(stdout, NULL);
    printf("starting HVX numerical tests\n");
#if !defined(HVX_VERIFY_ONLY)
    if (verify_full_pages()) return 1;
#endif
#if defined(HVX_FULL_PAGES_ONLY)
    return 0;
#endif
#if defined(HVX_PACKET_ONLY)
    return packet_suite();
#endif
#if !defined(HVX_VERIFY_ONLY)
    if (packet_suite()) return 1;
    if (verify_partitions()) return 1;
#endif
#if !defined(HVX_PARTITION_ONLY)
    int cases = 0;
#if !defined(HVX_VERIFY_ONLY)
    for (unsigned n = 256; n <= K_MAX; n *= 2) {
        prepare(n);
        for (unsigned size = 2; size <= 4; size += 2) {
            for (unsigned v = 0; v < 4; ++v) {
                const unsigned count[] = { 1, 17, 31, 32 };
                for (int scaled = 0; scaled <= 2; ++scaled) {
                    if (run(n, count[v], size, scaled, v % 2 && size == 2 ? 64 : 0)) return 1;
                    ++cases;
                }
            }
        }
    }
    printf("dot cases=%d\n", cases);
    for (unsigned count = 1; count <= 8; ++count) {
        for (unsigned size = 2; size <= 4; size += 2) {
            for (int compact = 0; compact <= 1; ++compact) {
                if (routing(count, size, 512, 2, compact) || routing(count, size, 2048, 1, compact)) return 1;
            }
            cases += 6;
        }
    }
    printf("routes complete\n");
    for (unsigned projections = 1; projections <= 2; ++projections) {
        for (unsigned depth = 2; depth <= 16; depth *= 2) {
            for (unsigned fallback = 0; fallback < 3; ++fallback) {
                for (int compact = 0; compact <= 1; ++compact) {
                    if (worker(projections == 1 ? 512 : 2048, depth, projections, fallback, depth >= 8, compact)) return 1;
                    ++cases;
                }
            }
        }
    }
    printf("legacy cases=%d\n", cases);
#endif
    unsigned replay_cases = 0;
    for (unsigned f16 = 0; f16 <= 1; ++f16) {
        for (unsigned n = 2; n <= 8; ++n) {
            if (verify_down(n, f16)) return 1;
            for (unsigned eager = 0; eager <= 1; ++eager) {
                if (verify_gdn(n, f16, false, eager) || verify_gdn(n, f16, true, eager)) return 1;
                ++replay_cases;
            }
            cases += 2;
            printf("verify tokens=%u f16=%u\n", n, f16);
        }
    }
    printf("replay cases=%u\n", replay_cases);
    printf("exact cases=%d\n", cases);
#endif
    return 0;
}
