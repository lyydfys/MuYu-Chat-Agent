// Standalone simulator regression. Compile with the same include path as the HTP skeleton.
#include "matmul-hvx.h"
#include <hexagon_sim_timer.h>
#include <stdio.h>
#include <stdlib.h>

// Model the FIFO and perform each transfer only on pop. This catches reads
// from the wrong ring slot, misplaced flushes and premature output reuse.
struct transfer {
    dma_data data;
    size_t dst_stride, src_stride, bytes, rows;
};
static struct transfer transfers[32];
static unsigned head, tail;
static bool fake_dma_push(dma_queue * q, dma_data data, size_t ds, size_t ss, size_t size, size_t rows) {
    (void) q;
    if (tail - head >= 32) abort();
    transfers[tail++ % 32] = (struct transfer){data, ds, ss, size, rows};
    return true;
}
static dma_data fake_dma_pop(dma_queue * q) {
    (void) q;
    if (head >= tail) abort();
    struct transfer t = transfers[head++ % 32];
    for (size_t i = 0; i < t.rows; ++i) {
        memcpy((uint8_t *) t.data.dst + i * t.dst_stride,
               (const uint8_t *) t.data.src + i * t.src_stride, t.bytes);
    }
    return t.data;
}
static void fake_dma_flush(dma_queue * q) {
    while (head != tail) fake_dma_pop(q);
}
#define dma_queue_push fake_dma_push
#define dma_queue_pop fake_dma_pop
#define dma_queue_flush fake_dma_flush
#include "matmul-hvx.c"

#define K_MAX 2048
#define ALIGN __attribute__((aligned(128)))
static ALIGN uint8_t weights[K_MAX / 32 * 384];
static ALIGN uint8_t activations[4][K_MAX / 32 * 1280];
static ALIGN float input[K_MAX], scale[32];
static ALIGN uint8_t ref[4][256], paired[4][256], full[4][256];
static uint32_t state = 1000003;
static uint32_t random_bits(void) {
    state = state * 1664525u + 1013904223u;
    return state;
}

static inline uint64_t cycles(void) {
    return hexagon_sim_read_pcycles();
}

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
    const uint8_t * x[] = { activations[2], activations[0], activations[3], activations[1] };
    uint8_t * dst[] = { full[0]+offset, full[1]+offset, full[2]+offset, full[3]+offset };
    uint64_t c1 = cycles();
    for (int i = 0; i < 4; ++i)
        tiled_vec_dot_q2_k_32x1(n, ref[i]+offset, weights, x[i], valid, s, store);
    uint64_t c2 = cycles();
    for (int i = 0; i < 4; i += 2)
        tiled_vec_dot_q2_k_32x2(n, paired[i]+offset, paired[i+1]+offset, weights,
                                x[i], x[i+1], valid, s, s, store);
    uint64_t c4 = cycles();
    tiled_vec_dot_q2_k_32x4(n, dst, weights, x, valid, s, store);
    uint64_t end = cycles();
    if (c2 <= c1 || c4 <= c2 || end <= c4) {
        puts("cycle counter unavailable");
        return 1;
    }
    if (memcmp(ref, paired, sizeof ref) || memcmp(ref, full, sizeof ref)) {
        printf("mismatch k=%u valid=%u size=%u scale=%d offset=%u\n", n, valid, size, scaled, offset);
        return 1;
    }
    if (valid == 32 && scaled == 0) {
        printf("k=%u size=%u cycles singles=%llu pairs=%llu four=%llu\n", n, size,
               (unsigned long long)(c2-c1), (unsigned long long)(c4-c2), (unsigned long long)(end-c4));
    }
    return 0;
}

enum { TILES = 37, DIM = 32 * TILES - 7, PREFETCH = 4 };
static ALIGN uint8_t packed[TILES][K_MAX / 32 * 336];
static ALIGN uint8_t banks[PREFETCH][sizeof weights], stage[4096];
static ALIGN float scales[TILES * 32];

static int routing(unsigned count, unsigned size, unsigned n, unsigned ne1) {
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
    htp_thread_t th = { .trace = &trace };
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
    bool ok = hvx_mmid_q2_k_strip(&ctx, &th, &kp, &dst, rows, count, (dma_addr_t) raw, first,
            TILES, scales, 32, store, (uint8_t *) banks, stage);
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
    if (hvx_mmid_q2_k_strip(&ctx, &th, &kp, &dst, rows, 9, (dma_addr_t) raw, first,
            TILES, scales, 32, store, (uint8_t *) banks, stage)) return 1;
    ctx.vtcm_dst_size_per_hvx = 511;
    if (hvx_mmid_q2_k_strip(&ctx, &th, &kp, &dst, rows, count, (dma_addr_t) raw, first,
            TILES, scales, 32, store, (uint8_t *) banks, stage)) return 1;
    return 0;
}

int main(void) {
    int cases = 0;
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
    for (unsigned count = 1; count <= 8; ++count) {
        for (unsigned size = 2; size <= 4; size += 2) {
            if (routing(count, size, 512, 2) || routing(count, size, 2048, 1)) return 1;
            cases += 2;
        }
    }
    printf("exact cases=%d\n", cases);
    return 0;
}
