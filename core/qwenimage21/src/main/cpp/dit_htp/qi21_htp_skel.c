#pragma clang diagnostic ignored "-Wgnu-zero-variadic-macro-arguments"
#pragma clang diagnostic ignored "-Wunused-function"
#pragma clang diagnostic ignored "-Wunused-variable"
#pragma clang diagnostic ignored "-Wunused-but-set-variable"

#include <AEEStdErr.h>
#include <HAP_compute_res.h>
#include <HAP_dcvs.h>
#include <HAP_farf.h>
#include <HAP_mem.h>
#include <HAP_perf.h>
#include <HAP_power.h>
#include <hexagon_protos.h>
#include <hexagon_types.h>
#include <hmx_hexagon_protos.h>
#include <hvx_hexagon_protos.h>
#include <math.h>
#include <qurt.h>
#include <qurt_hvx.h>
#include <qurt_memory.h>
#include <qurt_thread.h>
#include <remote.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "qi21_htp.h"

#define HMX_TILE_ELMS  1024
#define HMX_TILE_BYTES 2048
#define MAX_WORKERS    8
#define WORKER_STACK   32768

// Layer offsets indices (matching qi21_format.h)
enum {
    L_NORM_Q = 0, L_NORM_K = 1,
    L_TO_Q_Q = 2, L_TO_Q_SM = 3,
    L_TO_K_Q = 4, L_TO_K_SM = 5,
    L_TO_V_Q = 6, L_TO_V_SM = 7,
    L_TO_OUT_Q = 8, L_TO_OUT_SM = 9,
    L_GATE_UP_Q = 10, L_GATE_UP_SM = 11,
    L_MLP_OUT_Q = 12, L_MLP_OUT_SM = 13,
    L_TO_Q_LA = 14, L_TO_Q_LB = 15,
    L_TO_K_LA = 16, L_TO_K_LB = 17,
    L_TO_V_LA = 18, L_TO_V_LB = 19,
    L_TO_OUT_LA = 20, L_TO_OUT_LB = 21,
    L_COUNT = 22
};

// Flags for qi21_htp_run_layer
enum {
    QI21_FLAG_SKIP_POST_QKV = 1u,
    QI21_FLAG_FIRST_LAYER   = 2u,
    QI21_FLAG_NEED_KV_OUT   = 4u,
};

// Profiling slots
enum {
    P_LN1 = 0, P_QKV = 1, P_LORA = 2, P_QK_NORM_ROPE = 3,
    P_FLASH_ATTN = 4, P_TO_OUT = 5, P_RES1 = 6,
    P_LN2 = 7, P_GATE_UP_SWIGLU = 8, P_MLP_OUT = 9, P_RES2 = 10,
    P_TOTAL = 11, P_COUNT = 12
};

// -----------------------------------------------------------------------------
// Low-level utils, cache, DMA 1D/2D ring, HMX macros
// -----------------------------------------------------------------------------
static inline void hex_pause(void) { asm volatile(" pause(#255)\n"); }
static inline uint64_t now_ticks(void) { return HAP_perf_get_qtimer_count(); }
static inline uint64_t ticks_to_us(uint64_t dt) { return HAP_perf_qtimer_count_to_us(dt); }

static inline void hex_l2flush(void * addr, size_t size) {
    uintptr_t s = ((uintptr_t) addr) & ~(uintptr_t) 127;
    uintptr_t e = (((uintptr_t) addr) + size + 127) & ~(uintptr_t) 127;
    for (uintptr_t i = s; i < e; i += 128) Q6_dccleaninva_A((void *) i);
}

static inline void hex_l2inv(void * addr, size_t size) {
    uintptr_t s = ((uintptr_t) addr) & ~(uintptr_t) 127;
    uintptr_t e = (((uintptr_t) addr) + size + 127) & ~(uintptr_t) 127;
    for (uintptr_t i = s; i < e; i += 128) Q6_dcinva_A((void *) i);
}

static inline void * qi21_hap_mmap(void * addr, size_t len, int prot, int flags, int fd, uint64_t off) {
#if __HEXAGON_ARCH__ < 79
    // Pre-v79 fastrpc_shell_unsigned_3 (verified missing on SM8550 v73) may omit HAP_mmap2; buffers are < 2 GB.
    return HAP_mmap(addr, (int) len, prot, flags, fd, (long) off);
#else
    return HAP_mmap2(addr, len, prot, flags, fd, off);
#endif
}

static inline int qi21_hap_munmap(void * addr, size_t len) {
#if __HEXAGON_ARCH__ < 79
    return HAP_munmap(addr, (int) len);
#else
    return HAP_munmap2(addr, len);
#endif
}

// 32-byte aligned descriptor slot covering both 1D and v75+ 2D modes
typedef struct __attribute__((aligned(32))) {
    void *   next;
    uint32_t f0:24;
    uint32_t desc_size:2;
    uint32_t dst_comp:1;
    uint32_t src_comp:1;
    uint32_t dst_bypass:1;
    uint32_t src_bypass:1;
    uint32_t order:1;
    uint32_t done:1;
    uint32_t src;
    uint32_t dst;
    // 2D fields (v75+ / v79 / v81)
    uint32_t desc_type:8;
    uint32_t reserved0:24;
    uint32_t row_size:24;
    uint32_t nrows_lo:8;
    uint32_t nrows_hi:8;
    uint32_t src_stride:24;
    uint32_t offset:24;
    uint32_t reserved1:8;
} dma_desc_t;

static inline void dmstart(void * next) {
    asm volatile(" release(%0):at" : : "r"(next));
    asm volatile(" dmstart(%0)" : : "r"(next));
}
static inline void dmlink(void * cur, void * next) {
    asm volatile(" release(%0):at" : : "r"(next));
    asm volatile(" dmlink(%0, %1)" : : "r"(cur), "r"(next));
}
static inline unsigned int dmpoll(void) {
    unsigned int r = 0;
    asm volatile(" %0 = dmpoll" : "=r"(r) : : "memory");
    return r;
}
static inline unsigned int dmwait(void) {
    unsigned int r = 0;
    asm volatile(" %0 = dmwait" : "=r"(r) : : "memory");
    return r;
}

#if __HEXAGON_ARCH__ < 75
#define DMA_RING_SZ 2048
#else
#define DMA_RING_SZ 128
#endif
typedef struct {
    dma_desc_t desc[DMA_RING_SZ] __attribute__((aligned(32)));
    dma_desc_t * tail;
    uint32_t idx;
#if __HEXAGON_ARCH__ < 75
    uint32_t pending;
#endif
} dma_q_t;

static void dma_q_reset(dma_q_t * q) {
    q->tail = NULL;
    q->idx = 0;
#if __HEXAGON_ARCH__ < 75
    q->pending = 0;
#endif
}

static volatile dma_desc_t * dma_push_1d(dma_q_t * q, void * dst, const void * src, uint32_t bytes) {
#if __HEXAGON_ARCH__ < 75
    if (q->pending >= DMA_RING_SZ - 16u) {
        dmwait();
        q->tail = NULL;
        q->pending = 0;
    }
    q->pending++;
#endif
    dma_desc_t * d = &q->desc[(q->idx++) & (DMA_RING_SZ - 1)];
    d->next = NULL;
    d->f0 = bytes;
    d->desc_size = 0;
    d->dst_comp = 0; d->src_comp = 0;
    d->dst_bypass = 1; d->src_bypass = 1;
    d->order = 1; d->done = 0;
    d->src = (uint32_t) (uintptr_t) src;
    d->dst = (uint32_t) (uintptr_t) dst;
    if (!q->tail) dmstart(d); else dmlink(q->tail, d);
    q->tail = d;
    return d;
}

static volatile dma_desc_t * dma_push_2d(
    dma_q_t * q, void * dst, const void * src,
    uint32_t dst_stride, uint32_t src_stride,
    uint32_t row_bytes, uint32_t nrows)
{
#if __HEXAGON_ARCH__ < 75
    if (nrows == 0u || row_bytes == 0u) return NULL;
    if (dst_stride == row_bytes && src_stride == row_bytes &&
        (uint64_t) row_bytes * nrows <= 0xFFFFFFull) {
        return dma_push_1d(q, dst, src, row_bytes * nrows);
    }
    // v73 only supports 16-bit 2D descriptor fields (<= 65535), while qkv/mo/gu strides are 65536..393216 B.
    // Chain ordered 1D row descriptors; dma_push_1d drains safely before ring wrap.
    const uint8_t * s_ptr = (const uint8_t *) src;
    uint8_t * d_ptr = (uint8_t *) dst;
    volatile dma_desc_t * last = NULL;
    for (uint32_t r = 0; r < nrows; r++) {
        last = dma_push_1d(q, d_ptr + (size_t) r * dst_stride, s_ptr + (size_t) r * src_stride, row_bytes);
    }
    return last;
#else
    dma_desc_t * d = &q->desc[(q->idx++) & (DMA_RING_SZ - 1)];
    d->next = NULL;
    d->f0 = dst_stride;
    d->desc_size = 1;
    d->dst_comp = 0; d->src_comp = 0;
    d->dst_bypass = 1; d->src_bypass = 1;
    d->order = 1; d->done = 0;
    d->src = (uint32_t) (uintptr_t) src;
    d->dst = (uint32_t) (uintptr_t) dst;
    d->desc_type = 9; // v75+ 24-bit 2D
    d->reserved0 = 0;
    d->row_size = row_bytes;
    d->nrows_lo = nrows & 0xFF;
    d->nrows_hi = (nrows >> 8) & 0xFF;
    d->src_stride = src_stride;
    d->offset = 0;
    d->reserved1 = 0;
    if (!q->tail) dmstart(d); else dmlink(q->tail, d);
    q->tail = d;
    return d;
#endif
}

static inline void dma_wait(volatile dma_desc_t * d) {
    if (!d) return;
    while (!d->done) dmpoll();
}

static void dma_drain(dma_q_t * q) {
    dmwait();
    q->tail = NULL;
#if __HEXAGON_ARCH__ < 75
    q->pending = 0;
#endif
}

// HMX inline asm macros
#define HMX_SET_BIAS(s)          "bias = mxmem2(" s ")\n"
#define HMX_CLRACC_F16()         "mxclracc.hf\n"
#define HMX_MPY_F16_DEEP(a,w,r)  "{\n activation.hf = mxmem(" a ", " r "):deep\n weight.hf = mxmem(" w ", " r ")\n}\n"
#define HMX_MPY_F16_BLK(a,w,r)   "{\n activation.hf = mxmem(" a ", " r ")\n weight.hf = mxmem(" w ", " r ")\n}\n"
#define HMX_STORE_F16(out, sr)   "mxmem(" out ", " sr "):after.hf = acc\n"

static inline void hmx_init_scales_f16(void * out_scales, uint16_t bits) {
    HVX_Vector * pv = (HVX_Vector *) out_scales;
    pv[0] = Q6_V_vsplat_R((uint32_t) bits); // scale in low 16b, bias=0 in high 16b!
    pv[1] = Q6_V_vzero();
}

static inline void hmx_init_eye_f16(__fp16 * eye) {
    memset(eye, 0, HMX_TILE_BYTES);
    for (int r = 0; r < 32; r++) {
        eye[(r / 2) * 64 + r * 2 + (r & 1)] = (__fp16) 1.0f;
    }
}

static inline void hmx_gemm_chunk(
    __fp16 * C_vtcm,
    const __fp16 * A_vtcm,
    const __fp16 * B_vtcm,
    const uint8_t * scales,
    const __fp16 * eye,
    uint32_t m_tiles,
    uint32_t n_tiles,
    uint32_t k_tiles,
    int accum)
{
    asm volatile(HMX_SET_BIAS("%0") :: "r"((unsigned int) scales));
    const size_t dot_stride = (size_t) k_tiles * HMX_TILE_ELMS;
    const uint32_t n_loops = k_tiles / 32;
    const uint32_t rem = k_tiles % 32;
    for (uint32_t r = 0; r < m_tiles; r++) {
        const __fp16 * rb = A_vtcm + r * dot_stride;
        const __fp16 * cb = B_vtcm;
        __fp16 * ob = C_vtcm + r * n_tiles * HMX_TILE_ELMS;
        for (uint32_t c = 0; c < n_tiles; c++) {
            asm volatile(HMX_CLRACC_F16());
            if (accum == 1) {
                asm volatile(HMX_MPY_F16_BLK("%1", "%2", "%0") :: "r"(2047u), "r"(ob), "r"(eye));
            }
            const __fp16 * ra = rb;
            const __fp16 * ca = cb;
            for (uint32_t l = 0; l < n_loops; l++) {
                asm volatile(HMX_MPY_F16_DEEP("%1", "%2", "%0") :: "r"(65535u), "r"(ra), "r"(ca));
                ra += 32 * HMX_TILE_ELMS;
                ca += 32 * HMX_TILE_ELMS;
            }
            if (rem > 0) {
                if (accum == 2 && rem == 1) {
                    asm volatile(HMX_MPY_F16_BLK("%1", "%2", "%0") :: "r"(2047u), "r"(ra), "r"(ca));
                } else {
                    asm volatile(HMX_MPY_F16_DEEP("%1", "%2", "%0") :: "r"(2048u * rem - 1), "r"(ra), "r"(ca));
                }
            }
            asm volatile(HMX_STORE_F16("%0", "%1") :: "r"(ob), "r"(0) : "memory");
            cb += dot_stride;
            ob += HMX_TILE_ELMS;
        }
    }
}

// -----------------------------------------------------------------------------
// HVX helpers (self-contained, MIT-aligned formulas)
// -----------------------------------------------------------------------------
#define hvx_vmem(A)  (*((HVX_Vector *)(A)))
#define hvx_vmemu(A) (*((HVX_UVector *)(A)))

static inline HVX_Vector hvx_splat_f32(float x) {
    uint32_t u; memcpy(&u, &x, 4); return Q6_V_vsplat_R(u);
}
static inline HVX_Vector hvx_splat_f16_bits(uint16_t u) {
    return Q6_Vh_vsplat_R(u);
}

static inline float hvx_sum_f32_vec(HVX_Vector v) {
    HVX_Vector s = v;
    s = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(s, Q6_V_vror_VR(s, 64)));
    s = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(s, Q6_V_vror_VR(s, 32)));
    s = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(s, Q6_V_vror_VR(s, 16)));
    s = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(s, Q6_V_vror_VR(s, 8)));
    s = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(s, Q6_V_vror_VR(s, 4)));
    float __attribute__((aligned(128))) tmp[32];
    hvx_vmem(tmp) = s;
    return tmp[0];
}

static inline float hvx_max_f32_vec(HVX_Vector v) {
    HVX_Vector m = v;
    m = Q6_Vsf_vmax_VsfVsf(m, Q6_V_vror_VR(m, 64));
    m = Q6_Vsf_vmax_VsfVsf(m, Q6_V_vror_VR(m, 32));
    m = Q6_Vsf_vmax_VsfVsf(m, Q6_V_vror_VR(m, 16));
    m = Q6_Vsf_vmax_VsfVsf(m, Q6_V_vror_VR(m, 8));
    m = Q6_Vsf_vmax_VsfVsf(m, Q6_V_vror_VR(m, 4));
    float __attribute__((aligned(128))) tmp[32];
    hvx_vmem(tmp) = m;
    return tmp[0];
}

static inline HVX_Vector hvx_f32_to_f16(HVX_Vector v0, HVX_Vector v1) {
    const HVX_Vector z = Q6_V_vzero();
    HVX_Vector q0 = Q6_Vqf32_vadd_VsfVsf(v0, z);
    HVX_Vector q1 = Q6_Vqf32_vadd_VsfVsf(v1, z);
    return Q6_Vh_vdeal_Vh(Q6_Vhf_equals_Wqf32(Q6_W_vcombine_VV(q1, q0)));
}

static inline HVX_Vector hvx_f32_to_f16_shuff(HVX_Vector v0, HVX_Vector v1) {
    const HVX_Vector z = Q6_V_vzero();
    HVX_Vector q0 = Q6_Vqf32_vadd_VsfVsf(v0, z);
    HVX_Vector q1 = Q6_Vqf32_vadd_VsfVsf(v1, z);
    return Q6_Vhf_equals_Wqf32(Q6_W_vcombine_VV(q1, q0));
}

// Convert 64 FP16s -> (lo: first 32 FP32, hi: next 32 FP32)
static inline HVX_VectorPair hvx_f16_to_f32(HVX_Vector v) {
    const HVX_Vector one = hvx_splat_f16_bits(0x3C00u);
    HVX_VectorPair qp = Q6_Wqf32_vmpy_VhfVhf(Q6_Vh_vshuff_Vh(v), one);
    return Q6_W_vcombine_VV(Q6_Vsf_equals_Vqf32(Q6_V_hi_W(qp)), Q6_Vsf_equals_Vqf32(Q6_V_lo_W(qp)));
}

static inline HVX_Vector hvx_exp_f32(HVX_Vector in_vec) {
    const HVX_Vector zero = Q6_V_vzero();
    const HVX_Vector log2e = Q6_V_vsplat_R(0x3FB8AA3Bu);
    const HVX_Vector logn2 = Q6_V_vsplat_R(0x3F317218u);
    const HVX_Vector hi_cap = Q6_V_vsplat_R(0x42B17218u);
    const HVX_Vector lo_cap = Q6_V_vsplat_R(0xC2B00000u);

    in_vec = Q6_V_vmux_QVV(Q6_Q_vcmp_gt_VsfVsf(in_vec, hi_cap), hi_cap, in_vec);
    in_vec = Q6_V_vmux_QVV(Q6_Q_vcmp_gt_VsfVsf(lo_cap, in_vec), lo_cap, in_vec);

    // f = floor(x * log2e) using scalar-free float->int32 floor
    HVX_Vector t = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(log2e, in_vec));
    HVX_Vector mask_m = Q6_V_vsplat_R(0x007FFFFFu);
    HVX_Vector mask_i = Q6_V_vsplat_R(0x00800000u);
    HVX_VectorPred qneg = Q6_Q_vcmp_gt_VwVw(zero, t);
    HVX_Vector expv = Q6_Vw_vsub_VwVw(Q6_V_vand_VV(Q6_Vw_vasr_VwR(t, 23), Q6_V_vsplat_R(0xFF)), Q6_V_vsplat_R(127));
    HVX_VectorPred qfrac_only = Q6_Q_vcmp_gt_VwVw(zero, expv);
    HVX_Vector mant = Q6_Vw_vadd_VwVw(Q6_V_vand_VV(t, mask_m), mask_i);
    HVX_Vector k_v = Q6_Vw_vasr_VwVw(mant, Q6_Vw_vsub_VwVw(Q6_V_vsplat_R(23), expv));
    k_v = Q6_V_vmux_QVV(qfrac_only, zero, k_v);
    k_v = Q6_V_vmux_QVV(qneg, Q6_Vw_vsub_VwVw(zero, k_v), k_v);
    // For negative non-integers, floor = trunc - 1
    HVX_Vector f_v = Q6_Vsf_equals_Vw(k_v);
    HVX_VectorPred qneed_m1 = Q6_Q_vcmp_gt_VsfVsf(f_v, t);
    k_v = Q6_V_vmux_QVV(qneed_m1, Q6_Vw_vsub_VwVw(k_v, Q6_V_vsplat_R(1)), k_v);
    f_v = Q6_Vsf_equals_Vw(k_v);

    HVX_Vector xq = Q6_Vqf32_vsub_Vqf32Vqf32(Q6_Vqf32_vadd_VsfVsf(in_vec, zero), Q6_Vqf32_vmpy_VsfVsf(f_v, logn2));
    xq = Q6_Vqf32_vadd_Vqf32Vsf(xq, zero);
    HVX_Vector xv = Q6_Vsf_equals_Vqf32(xq);
    HVX_Vector zq = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_Vqf32Vqf32(xq, xq), zero);

    HVX_Vector y = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(Q6_V_vsplat_R(0x39506967u), xv), Q6_V_vsplat_R(0x3AB743CEu));
    y = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(y, zero), xq), Q6_V_vsplat_R(0x3C088908u)), zero);
    y = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_Vqf32Vqf32(y, xq), Q6_V_vsplat_R(0x3D2AA9C1u)), zero);
    y = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_Vqf32Vqf32(y, xq), Q6_V_vsplat_R(0x3E2AAAAAu)), zero);
    y = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_Vqf32Vqf32(y, xq), Q6_V_vsplat_R(0x3F000000u)), zero);
    y = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(y, zq), xq), zero);
    HVX_Vector ysf = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(y, Q6_V_vsplat_R(0x3F800000u)));

    HVX_Vector yexp = Q6_Vw_vadd_VwVw(k_v, Q6_Vuw_vlsr_VuwR(Q6_Vw_vasl_VwR(ysf, 1), 24));
    HVX_VectorPred qunder = Q6_Q_vcmp_gt_VwVw(zero, yexp);
    ysf = Q6_Vw_vaslacc_VwVwR(ysf, k_v, 23);
    return Q6_V_vmux_QVV(qunder, zero, ysf);
}

// Fast 2-iter Newton-Raphson HVX recip (1/x for x >= 1.0, < 1e-6 error)
static inline HVX_Vector hvx_recip_pos_f32(HVX_Vector x) {
    // IEEE 754 initial guess: 0x7EF127EA - as_int(x)
    HVX_Vector y = Q6_Vw_vsub_VwVw(Q6_V_vsplat_R(0x7EF127EAu), x);
    HVX_Vector two = hvx_splat_f32(2.0f);
    // Iter 1: y = y * (2 - x*y)
    HVX_Vector xy = Q6_Vqf32_vmpy_VsfVsf(x, y);
    HVX_Vector t = Q6_Vqf32_vsub_VsfVsf(two, Q6_Vsf_equals_Vqf32(xy));
    y = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vadd_VsfVsf(y, Q6_V_vzero()), Q6_Vqf32_vadd_Vqf32Vsf(t, Q6_V_vzero())));
    // Iter 2
    xy = Q6_Vqf32_vmpy_VsfVsf(x, y);
    t = Q6_Vqf32_vsub_VsfVsf(two, Q6_Vsf_equals_Vqf32(xy));
    y = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vadd_VsfVsf(y, Q6_V_vzero()), Q6_Vqf32_vadd_Vqf32Vsf(t, Q6_V_vzero())));
    return y;
}

static inline void hex_l2fetch(const void * p, uint32_t width, uint32_t stride, uint32_t height) {
    uint64_t ctrl = ((uint64_t) stride << 32) | ((uint64_t) width << 16) | (uint64_t) height;
    Q6_l2fetch_AP((void *) p, ctrl);
}

// Track sub-stage breakdown of w4_linear_htp + flash_attn_htp in global ticks
static uint64_t g_lin_dma_t, g_lin_pack_t, g_lin_deq_t, g_lin_hmx_t, g_lin_unp_t;
static uint64_t g_fa_kv_t, g_fa_qk_t, g_fa_sm_t, g_fa_pv_t, g_fa_acc_t;

// Fast exact-enough scatter offsets for 32x32 row-major -> HMX weight tile transpose
static const int32_t g_scat_off[32] __attribute__((aligned(128))) = {
     0*128,  1*128,  2*128,  3*128,  4*128,  5*128,  6*128,  7*128,
     8*128,  9*128, 10*128, 11*128, 12*128, 13*128, 14*128, 15*128,
    16*128, 17*128, 18*128, 19*128, 20*128, 21*128, 22*128, 23*128,
    24*128, 25*128, 26*128, 27*128, 28*128, 29*128, 30*128, 31*128
};

// Fast branchless FP16 exp2(x) for 64 lanes simultaneously (valid for x <= 0)
// Error < 2e-4 relative (tighter than FP16 ULP). Returns 0 for x < -13.5.
static inline HVX_Vector hvx_exp2_f16(HVX_Vector x_hf) {
    const HVX_Vector lo_cap = hvx_splat_f16_bits(0xCAE0u); // -13.75 in FP16
    const HVX_Vector magic  = hvx_splat_f16_bits(0x6600u); // 1536.0 in FP16 (ULP=1.0 on BOTH sides!)
    const HVX_Vector c0     = hvx_splat_f16_bits(0x3C00u); // 1.0
    const HVX_Vector c1     = hvx_splat_f16_bits(0x398Bu); // 0.69287
    const HVX_Vector c2     = hvx_splat_f16_bits(0x33B0u); // 0.24023
    const HVX_Vector c3     = hvx_splat_f16_bits(0x2B1Bu); // 0.05551
    const HVX_Vector zero   = Q6_V_vzero();

    HVX_VectorPred q_ok = Q6_Q_vcmp_gt_VhfVhf(x_hf, lo_cap);
    HVX_Vector xc = Q6_V_vmux_QVV(q_ok, x_hf, lo_cap);

    // IEEE FP16 round-to-nearest integer via +1024.0h
    HVX_Vector xpm  = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_VhfVhf(xc, magic));
    HVX_Vector k_hf = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(xpm, magic));
    HVX_Vector k_i  = Q6_Vh_vsub_VhVh(xpm, magic);
    HVX_Vector f    = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(xc, k_hf));

    // Horner: 1 + f*(c1 + f*(c2 + f*c3))
    HVX_Vector p = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(f, c3), c2);
    p = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(f, Q6_Vhf_equals_Vqf16(p)), c1);
    p = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(f, Q6_Vhf_equals_Vqf16(p)), c0);
    HVX_Vector p_hf = Q6_Vhf_equals_Vqf16(p);

    // Scale by 2^k via adding k << 10 to FP16 exponent bits
    HVX_Vector res = Q6_Vh_vadd_VhVh(p_hf, Q6_Vh_vasl_VhR(k_i, 10));
    return Q6_V_vmux_QVV(q_ok, res, zero);
}

// Fast 5-stage pure-HVX vshuff transpose + dequantize one .qi21 tile (32 rows x 32 K):
//   ZERO vscatter instructions! ZERO VTCM bank conflicts!
//   wq  : 512 B (32 rows * 16 B sequential nibbles k=0..31)
//   wsm : 128 B (32 * half2(scale, min), w = q * scale - min)
//   dst : 2048 B HMX weight tile (vec[k/2] has 32 pairs (w[n, k], w[n, k+1]) for n=0..31)
static inline void dequant_qi21_tile(const uint8_t * wq, const uint16_t * wsm, __fp16 * dst) {
    const HVX_Vector mask_lo = Q6_Vb_vsplat_R(0x0F);
    const HVX_Vector zero = Q6_V_vzero();

    // 1. Unpack 32 rows x 32 nibbles -> R[0..15], where R[p] has (row 2p: k=0..15 pairs | row 2p+1: k=0..15 pairs)
    HVX_Vector R[16];
    for (int g = 0; g < 4; g++) {
        HVX_Vector vq = hvx_vmem(wq + g * 128);
        HVX_Vector vl = Q6_V_vand_VV(vq, mask_lo);
        HVX_Vector vh = Q6_Vub_vlsr_VubR(vq, 4);
        HVX_VectorPair ps = Q6_W_vshuff_VVR(vh, vl, -1);
        HVX_VectorPair u01 = Q6_W_vshuff_VVR(zero, Q6_V_lo_W(ps), -1);
        HVX_VectorPair u23 = Q6_W_vshuff_VVR(zero, Q6_V_hi_W(ps), -1);
        R[g * 4 + 0] = Q6_V_lo_W(u01);
        R[g * 4 + 1] = Q6_V_hi_W(u01);
        R[g * 4 + 2] = Q6_V_lo_W(u23);
        R[g * 4 + 3] = Q6_V_hi_W(u23);
    }

    // 2. Stage 1 (B=4): split into even rows E[0..7] and odd rows O[0..7]
    HVX_Vector E[8], O[8];
    for (int i = 0; i < 8; i++) {
        HVX_VectorPair s1 = Q6_W_vshuff_VVR(R[2 * i + 1], R[2 * i], -4);
        E[i] = Q6_V_lo_W(s1);
        O[i] = Q6_V_hi_W(s1);
    }

    // 3. Stages 2..4 (B=8, -16, -32) separately on E and O
    HVX_Vector E2[8], O2[8];
    for (int i = 0; i < 4; i++) {
        HVX_VectorPair se = Q6_W_vshuff_VVR(E[2 * i + 1], E[2 * i], -8);
        E2[2 * i] = Q6_V_lo_W(se); E2[2 * i + 1] = Q6_V_hi_W(se);
        HVX_VectorPair so = Q6_W_vshuff_VVR(O[2 * i + 1], O[2 * i], -8);
        O2[2 * i] = Q6_V_lo_W(so); O2[2 * i + 1] = Q6_V_hi_W(so);
    }

    HVX_VectorPair es3_0 = Q6_W_vshuff_VVR(E2[2], E2[0], -16);
    HVX_VectorPair es3_1 = Q6_W_vshuff_VVR(E2[3], E2[1], -16);
    HVX_VectorPair et3_0 = Q6_W_vshuff_VVR(E2[6], E2[4], -16);
    HVX_VectorPair et3_1 = Q6_W_vshuff_VVR(E2[7], E2[5], -16);

    HVX_VectorPair os3_0 = Q6_W_vshuff_VVR(O2[2], O2[0], -16);
    HVX_VectorPair os3_1 = Q6_W_vshuff_VVR(O2[3], O2[1], -16);
    HVX_VectorPair ot3_0 = Q6_W_vshuff_VVR(O2[6], O2[4], -16);
    HVX_VectorPair ot3_1 = Q6_W_vshuff_VVR(O2[7], O2[5], -16);

    HVX_Vector EF[8], OF[8];
    HVX_VectorPair s4;
    s4 = Q6_W_vshuff_VVR(Q6_V_lo_W(et3_0), Q6_V_lo_W(es3_0), -32); EF[0] = Q6_V_lo_W(s4); EF[1] = Q6_V_hi_W(s4);
    s4 = Q6_W_vshuff_VVR(Q6_V_hi_W(et3_0), Q6_V_hi_W(es3_0), -32); EF[2] = Q6_V_lo_W(s4); EF[3] = Q6_V_hi_W(s4);
    s4 = Q6_W_vshuff_VVR(Q6_V_lo_W(et3_1), Q6_V_lo_W(es3_1), -32); EF[4] = Q6_V_lo_W(s4); EF[5] = Q6_V_hi_W(s4);
    s4 = Q6_W_vshuff_VVR(Q6_V_hi_W(et3_1), Q6_V_hi_W(es3_1), -32); EF[6] = Q6_V_lo_W(s4); EF[7] = Q6_V_hi_W(s4);

    s4 = Q6_W_vshuff_VVR(Q6_V_lo_W(ot3_0), Q6_V_lo_W(os3_0), -32); OF[0] = Q6_V_lo_W(s4); OF[1] = Q6_V_hi_W(s4);
    s4 = Q6_W_vshuff_VVR(Q6_V_hi_W(ot3_0), Q6_V_hi_W(os3_0), -32); OF[2] = Q6_V_lo_W(s4); OF[3] = Q6_V_hi_W(s4);
    s4 = Q6_W_vshuff_VVR(Q6_V_lo_W(ot3_1), Q6_V_lo_W(os3_1), -32); OF[4] = Q6_V_lo_W(s4); OF[5] = Q6_V_hi_W(s4);
    s4 = Q6_W_vshuff_VVR(Q6_V_hi_W(ot3_1), Q6_V_hi_W(os3_1), -32); OF[6] = Q6_V_lo_W(s4); OF[7] = Q6_V_hi_W(s4);

    // 4. Broadcast (sc_n, -mn_n) ONCE per tile for ALL 16 k-pairs (1-instr Vhf FMA!)
    HVX_Vector vsm = hvx_vmem(wsm);
    HVX_VectorPair dm = Q6_W_vdeal_VVR(vsm, vsm, -2);
    HVX_Vector vsc = Q6_V_lo_W(Q6_W_vshuff_VVR(Q6_V_lo_W(dm), Q6_V_lo_W(dm), -2));
    HVX_Vector vmn_raw = Q6_V_lo_W(Q6_W_vshuff_VVR(Q6_V_hi_W(dm), Q6_V_hi_W(dm), -2));
#if __HVX_ARCH__ >= 79
    HVX_Vector vmn = Q6_Vhf_vfneg_Vhf(vmn_raw);
#else
    HVX_Vector vmn = Q6_V_vxor_VV(vmn_raw, hvx_splat_f16_bits(0x8000u));
#endif

    // 5. Stage 5 (B=4 combine even & odd rows) + fused q*sc - mn via native single-vector Vqf16!
    // (V6_vmpy_hf_hf_acc expands to qf32 on v79; pure Vqf16 stays single-vector & exact FP16.)
    HVX_Vector * outv = (HVX_Vector *) dst;
    for (int j = 0; j < 8; j++) {
        HVX_VectorPair s5 = Q6_W_vshuff_VVR(OF[j], EF[j], -4);
        HVX_Vector q0 = Q6_Vhf_equals_Vh(Q6_V_lo_W(s5));
        HVX_Vector q1 = Q6_Vhf_equals_Vh(Q6_V_hi_W(s5));
        outv[2 * j + 0] = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(q0, vsc), vmn));
        outv[2 * j + 1] = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(q1, vsc), vmn));
    }
}

// Pack row-major FP16 [rows, K] (rows <= tile_m*32, K multiple of 64) -> HMX act tiles [mt, kt, 1024]
static void pack_act_chunk_hvx(__fp16 * dst_tiles, const __fp16 * src, uint32_t rows, uint32_t K, uint32_t src_stride, uint32_t r0, uint32_t r1) {
    const uint32_t n_kt = K / 32;
    for (uint32_t r = r0; r < r1; r += 2) {
        const HVX_Vector * p0 = (const HVX_Vector *) (src + (size_t) r * src_stride);
        const HVX_Vector * p1 = (r + 1 < rows) ? (const HVX_Vector *) (src + (size_t) (r + 1) * src_stride) : NULL;
        uint32_t rt = r / 32;
        uint32_t rh = (r % 32) / 2;
        __fp16 * tb0 = dst_tiles + (size_t) rt * n_kt * HMX_TILE_ELMS;
        __fp16 * tb1 = tb0 + HMX_TILE_ELMS;
        if (p1) {
            for (uint32_t c = 0; c < K; c += 64) {
                HVX_VectorPair vp = Q6_W_vshuff_VVR(*p1++, *p0++, -2);
                ((HVX_Vector *) tb0)[rh] = Q6_V_lo_W(vp);
                ((HVX_Vector *) tb1)[rh] = Q6_V_hi_W(vp);
                tb0 += 2 * HMX_TILE_ELMS;
                tb1 += 2 * HMX_TILE_ELMS;
            }
        } else {
            const HVX_Vector vz = Q6_V_vzero();
            for (uint32_t c = 0; c < K; c += 64) {
                HVX_VectorPair vp = Q6_W_vshuff_VVR(vz, *p0++, -2);
                ((HVX_Vector *) tb0)[rh] = Q6_V_lo_W(vp);
                ((HVX_Vector *) tb1)[rh] = Q6_V_hi_W(vp);
                tb0 += 2 * HMX_TILE_ELMS;
                tb1 += 2 * HMX_TILE_ELMS;
            }
        }
    }
}

// Pack row-major FP16 [rows, K] (K multiple of 32) -> HMX weight tiles [row_tiles, k_tiles, 1024] (transposed!)
static void pack_wt_rows_to_tiles_hvx(__fp16 * dst_tiles, const __fp16 * src, uint32_t rows, uint32_t K, uint32_t src_stride, uint32_t r0, uint32_t r1) {
    const uint32_t n_kt = K / 32;
    const HVX_Vector v_scat_base = hvx_vmem(g_scat_off);
    const HVX_Vector v_scat_step = Q6_V_vsplat_R(4);
    const HVX_VectorPred q_m64 = Q6_Q_vsetq_R(64);
    for (uint32_t r = r0; r < r1; r += 2) {
        uint32_t ct = r / 32;
        uint32_t lr = r % 32;
        HVX_Vector v_off0 = Q6_Vw_vadd_VwVw(v_scat_base, Q6_V_vsplat_R(lr * 4));
        HVX_Vector v_off1 = Q6_Vw_vadd_VwVw(v_off0, v_scat_step);
        __fp16 * tb = dst_tiles + (size_t) ct * n_kt * HMX_TILE_ELMS;
        const uint8_t * p0 = (const uint8_t *) (src + (size_t) r * src_stride);
        const uint8_t * p1 = (r + 1 < rows) ? (const uint8_t *) (src + (size_t) (r + 1) * src_stride) : NULL;
        if ((n_kt & 1) == 0) {
            for (uint32_t c = 0; c < K; c += 64) {
                HVX_Vector v0 = hvx_vmemu(p0); p0 += 128;
                HVX_Vector v1 = p1 ? hvx_vmemu(p1) : Q6_V_vzero(); if (p1) p1 += 128;
                Q6_vscatter_RMVwV((size_t) tb, 4095u, v_off0, v0);
                Q6_vscatter_RMVwV((size_t) tb, 4095u, v_off1, v1);
                tb += 2 * HMX_TILE_ELMS;
            }
        } else {
            for (uint32_t c = 0; c < K; c += 32) {
                HVX_Vector v0 = hvx_vmemu(p0); p0 += 64;
                HVX_Vector v1 = p1 ? hvx_vmemu(p1) : Q6_V_vzero(); if (p1) p1 += 64;
                Q6_vscatter_QRMVwV(q_m64, (size_t) tb, 2047u, v_off0, v0);
                Q6_vscatter_QRMVwV(q_m64, (size_t) tb, 2047u, v_off1, v1);
                tb += HMX_TILE_ELMS;
            }
        }
    }
}

// Pack row-major FP16 V [rows, D=128] -> HMX weight tiles [dim_tile, row_tile, 1024] (col-major, zero scatter!)
static void pack_v_cols_to_tiles_hvx(__fp16 * dst_tiles, const __fp16 * src, uint32_t rows, uint32_t D, uint32_t src_stride, uint32_t n_rt, uint32_t r0, uint32_t r1) {
    const size_t ts = (size_t) n_rt * HMX_TILE_ELMS;
    for (uint32_t r = r0; r < r1; r += 2) {
        const HVX_Vector * p0 = (const HVX_Vector *) (src + (size_t) r * src_stride);
        const HVX_Vector * p1 = (r + 1 < rows) ? (const HVX_Vector *) (src + (size_t) (r + 1) * src_stride) : NULL;
        uint32_t rt = r / 32;
        uint32_t rh = (r % 32) / 2;
        __fp16 * tb0 = dst_tiles + (size_t) rt * HMX_TILE_ELMS;
        __fp16 * tb1 = tb0 + ts;
        if (p1) {
            for (uint32_t c = 0; c < D; c += 64) {
                HVX_VectorPair vp = Q6_W_vshuff_VVR(*p1++, *p0++, -2);
                ((HVX_Vector *) tb0)[rh] = Q6_V_lo_W(vp);
                ((HVX_Vector *) tb1)[rh] = Q6_V_hi_W(vp);
                tb0 += 2 * ts; tb1 += 2 * ts;
            }
        } else {
            const HVX_Vector vz = Q6_V_vzero();
            for (uint32_t c = 0; c < D; c += 64) {
                HVX_VectorPair vp = Q6_W_vshuff_VVR(vz, *p0++, -2);
                ((HVX_Vector *) tb0)[rh] = Q6_V_lo_W(vp);
                ((HVX_Vector *) tb1)[rh] = Q6_V_hi_W(vp);
                tb0 += 2 * ts; tb1 += 2 * ts;
            }
        }
    }
}

// Unpack HMX out tiles [mt, nt, 1024] -> row-major FP16 [rows, N] (N multiple of 64)
static void unpack_out_tiles_hvx(__fp16 * dst, const __fp16 * src_tiles, uint32_t rows, uint32_t N, uint32_t dst_stride, uint32_t r0, uint32_t r1, int add_to_dst) {
    const uint32_t n_nt = N / 32;
    for (uint32_t r = r0; r < r1; r += 2) {
        uint32_t rt = r / 32;
        uint32_t rh = (r % 32) / 2;
        const __fp16 * tb0 = src_tiles + (size_t) rt * n_nt * HMX_TILE_ELMS;
        __fp16 * d0 = dst + (size_t) r * dst_stride;
        __fp16 * d1 = dst + (size_t) (r + 1) * dst_stride;
        for (uint32_t c = 0; c < N; c += 64) {
            HVX_Vector vlo = ((const HVX_Vector *) tb0)[rh];
            HVX_Vector vhi = ((const HVX_Vector *) (tb0 + HMX_TILE_ELMS))[rh];
            HVX_VectorPair vp = Q6_W_vdeal_VVR(vhi, vlo, -2);
            if (!add_to_dst) {
                hvx_vmemu(d0 + c) = Q6_V_lo_W(vp);
                if (r + 1 < rows) hvx_vmemu(d1 + c) = Q6_V_hi_W(vp);
            } else {
                HVX_Vector o0 = hvx_vmemu(d0 + c);
                hvx_vmemu(d0 + c) = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_VhfVhf(o0, Q6_V_lo_W(vp)));
                if (r + 1 < rows) {
                    HVX_Vector o1 = hvx_vmemu(d1 + c);
                    hvx_vmemu(d1 + c) = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_VhfVhf(o1, Q6_V_hi_W(vp)));
                }
            }
            tb0 += 2 * HMX_TILE_ELMS;
        }
    }
}

// -----------------------------------------------------------------------------
// Context & Parallel HVX Worker Pool
// -----------------------------------------------------------------------------
typedef enum {
    JOB_NONE = 0,
    JOB_DEQUANT_QI21,
    JOB_PACK_ACT,
    JOB_UNPACK_OUT,
    JOB_UNPACK_SWIGLU,
    JOB_LN_MOD,
    JOB_RMS_ROPE,
    JOB_RES_GATE,
    JOB_FA_SOFTMAX_AND_ACC,
    JOB_FA_ACC_O,
    JOB_FA_NORM_O,
    JOB_PACK_WT,
    JOB_PACK_VCOLS,
    JOB_PACK_ACT_TILED,
    JOB_SWIGLU_TILED,
    JOB_RES_LN_MOD
} job_kind_t;

typedef struct {
    job_kind_t kind;
    const void * a;
    const void * b;
    const void * c;
    const void * d;
    void * out;
    void * aux;
    uint32_t u0, u1, u2, u3, u4, u5;
    uint32_t m_causal, m_qoff, m_koff, m_b0s, m_b0e, m_b1s, m_b1e;
    float f0;
    atomic_uint epoch;
    atomic_uint done;
    atomic_int stop;
} pool_t;

static pool_t g_pool;
static qurt_thread_t g_wt[MAX_WORKERS];
static uint8_t g_wstk[MAX_WORKERS][WORKER_STACK] __attribute__((aligned(128)));

// Dedicated asynchronous HMX worker thread (true HMX || HVX || DMA overlap!)
typedef struct {
    __fp16 * C;
    const __fp16 * A;
    const __fp16 * B;
    const uint8_t * scales;
    const __fp16 * eye;
    uint32_t mt, nt, kt;
    int accum;
    uint32_t rctx;
    atomic_uint seq;
    atomic_uint done;
    atomic_int stop;
} hmx_q_t;

static hmx_q_t g_hmxq;
static qurt_thread_t g_hmx_thr;
static uint8_t g_hmx_stk[WORKER_STACK] __attribute__((aligned(128)));

static void hmx_worker_main(void * arg) {
    (void) arg;
    int locked = 0;
    uint32_t last = 0;
    while (!atomic_load(&g_hmxq.stop)) {
        uint32_t s = atomic_load(&g_hmxq.seq);
        if (s == last) { hex_pause(); continue; }
        last = s;
        if (atomic_load(&g_hmxq.stop)) break;
        if (!locked) {
            if (HAP_compute_res_hmx_lock(g_hmxq.rctx) == 0) locked = 1;
        }
        hmx_gemm_chunk(g_hmxq.C, g_hmxq.A, g_hmxq.B, g_hmxq.scales, g_hmxq.eye,
                       g_hmxq.mt, g_hmxq.nt, g_hmxq.kt, g_hmxq.accum);
        atomic_store(&g_hmxq.done, s);
    }
    if (locked) HAP_compute_res_hmx_unlock(g_hmxq.rctx);
}

static inline void hmx_wait(void) {
    uint32_t target = atomic_load(&g_hmxq.seq);
    while (atomic_load(&g_hmxq.done) != target) hex_pause();
}

static inline void hmx_submit(
    __fp16 * C, const __fp16 * A, const __fp16 * B,
    const uint8_t * scales, const __fp16 * eye,
    uint32_t mt, uint32_t nt, uint32_t kt, int accum)
{
    hmx_wait();
    g_hmxq.C = C; g_hmxq.A = A; g_hmxq.B = B;
    g_hmxq.scales = scales; g_hmxq.eye = eye;
    g_hmxq.mt = mt; g_hmxq.nt = nt; g_hmxq.kt = kt; g_hmxq.accum = accum;
    atomic_fetch_add(&g_hmxq.seq, 1);
}

static inline void hmx_sync_call(
    __fp16 * C, const __fp16 * A, const __fp16 * B,
    const uint8_t * scales, const __fp16 * eye,
    uint32_t mt, uint32_t nt, uint32_t kt, int accum)
{
    hmx_submit(C, A, B, scales, eye, mt, nt, kt, accum);
    hmx_wait();
}

// Fast approximate rsqrt(x) (IEEE bit hack + 2 NR iters, < 1e-6 error, zero libm call!)
static inline float fast_rsqrtf(float x) {
    uint32_t i; memcpy(&i, &x, 4);
    i = 0x5F3759DFu - (i >> 1);
    float y; memcpy(&y, &i, 4);
    float x2 = 0.5f * x;
    y = y * (1.5f - x2 * y * y);
    y = y * (1.5f - x2 * y * y);
    return y;
}

// Spill-free noinline 4-way QF16 minimax deg-3 exp2 inner loop (matches sm_probe 14.8ms/L0!).
// Returns the 4-lane-accumulated vsum_q (in Vqf16) for the caller to reduce.
// Isolated noinline reduction: takes normal IEEE FP16 Vhf (never Vqf16 across ABI!)
// and reduces even (row 0) / odd (row 1) lanes directly in Vqf32 (1 conversion at end).
static __attribute__((noinline)) HVX_VectorPair fa_sm_reduce_vsum_hf(HVX_Vector vsum_hf) {
    const HVX_Vector one_h = hvx_splat_f16_bits(0x3C00u);
    HVX_VectorPair e32 = Q6_Wqf32_vmpy_VhfVhf(vsum_hf, one_h);
    HVX_Vector q0 = Q6_V_lo_W(e32);
    HVX_Vector q1 = Q6_V_hi_W(e32);
    q0 = Q6_Vqf32_vadd_Vqf32Vqf32(q0, Q6_V_vror_VR(q0, 64));
    q1 = Q6_Vqf32_vadd_Vqf32Vqf32(q1, Q6_V_vror_VR(q1, 64));
    q0 = Q6_Vqf32_vadd_Vqf32Vqf32(q0, Q6_V_vror_VR(q0, 32));
    q1 = Q6_Vqf32_vadd_Vqf32Vqf32(q1, Q6_V_vror_VR(q1, 32));
    q0 = Q6_Vqf32_vadd_Vqf32Vqf32(q0, Q6_V_vror_VR(q0, 16));
    q1 = Q6_Vqf32_vadd_Vqf32Vqf32(q1, Q6_V_vror_VR(q1, 16));
    q0 = Q6_Vqf32_vadd_Vqf32Vqf32(q0, Q6_V_vror_VR(q0, 8));
    q1 = Q6_Vqf32_vadd_Vqf32Vqf32(q1, Q6_V_vror_VR(q1, 8));
    q0 = Q6_Vqf32_vadd_Vqf32Vqf32(q0, Q6_V_vror_VR(q0, 4));
    q1 = Q6_Vqf32_vadd_Vqf32Vqf32(q1, Q6_V_vror_VR(q1, 4));
    return Q6_W_vcombine_VV(Q6_Vsf_equals_Vqf32(q1), Q6_Vsf_equals_Vqf32(q0));
}

// Spill-free noinline rescale of O_f32 (with optional fused O_chk add).
static __attribute__((noinline)) void fa_sm_rescale_o(
    float * op0, float * op1, const __fp16 * Ochk,
    uint32_t rt, uint32_t rh, int has1, int has_prev, int prev_is_first,
    HVX_Vector va0, HVX_Vector va1)
{
    const HVX_Vector one_h = hvx_splat_f16_bits(0x3C00u);
    if (has_prev) {
        const __fp16 * src = Ochk + (size_t) rt * 4u * HMX_TILE_ELMS;
        for (uint32_t ct = 0; ct < 4u; ct++) {
            HVX_VectorPair o32 = Q6_Wqf32_vmpy_VhfVhf(((const HVX_Vector *)(src + ct * HMX_TILE_ELMS))[rh], one_h);
            HVX_Vector o0 = Q6_Vsf_equals_Vqf32(Q6_V_lo_W(o32));
            HVX_Vector o1 = Q6_Vsf_equals_Vqf32(Q6_V_hi_W(o32));
            HVX_Vector n0 = prev_is_first ? o0
                : Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(hvx_vmem(op0 + ct * 32), o0));
            hvx_vmem(op0 + ct * 32) = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(n0, va0));
            if (has1) {
                HVX_Vector n1 = prev_is_first ? o1
                    : Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(hvx_vmem(op1 + ct * 32), o1));
                hvx_vmem(op1 + ct * 32) = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(n1, va1));
            }
        }
    } else {
        for (uint32_t d = 0; d < 128; d += 32) {
            hvx_vmem(op0 + d) = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(hvx_vmem(op0 + d), va0));
            if (has1) hvx_vmem(op1 + d) = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(hvx_vmem(op1 + d), va1));
        }
    }
}

static __attribute__((noinline)) HVX_Vector fa_sm_pass2_4way(
    const __fp16 * st_base, __fp16 * pt_base, uint32_t rh,
    uint32_t kt_full, HVX_Vector vm_pair)
{
    const HVX_Vector zero = Q6_V_vzero();
    const HVX_Vector lo_cap = hvx_splat_f16_bits(0xCAE0u);
    const HVX_Vector c0 = hvx_splat_f16_bits(0x3C00u);
    const HVX_Vector c1 = hvx_splat_f16_bits(0x398Cu);
    const HVX_Vector c2 = hvx_splat_f16_bits(0x33C2u);
#if __HVX_ARCH__ >= 79
    const uint32_t c3_pair = 0x2B0E2B0Eu;
#else
    const HVX_Vector c3_v = hvx_splat_f16_bits(0x2B0Eu);
#endif
#if __HVX_ARCH__ < 81
    const HVX_Vector half_h = hvx_splat_f16_bits(0x3800u);
#endif
    HVX_Vector vsum0 = zero, vsum1 = zero, vsum2 = zero, vsum3 = zero;
    const uint8_t * sp = (const uint8_t *)(st_base) + rh * 128u;
    uint8_t * dp = (uint8_t *)(pt_base) + rh * 128u;
    uint32_t n4 = kt_full >> 2;
    for (uint32_t i = 0; i < n4; i++) {
        HVX_Vector x0 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(hvx_vmem(sp + 0u), vm_pair));
        HVX_Vector x1 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(hvx_vmem(sp + 2048u), vm_pair));
        HVX_Vector x2 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(hvx_vmem(sp + 4096u), vm_pair));
        HVX_Vector x3 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(hvx_vmem(sp + 6144u), vm_pair));

        HVX_VectorPred q0 = Q6_Q_vcmp_gt_VhfVhf(x0, lo_cap);
        HVX_VectorPred q1 = Q6_Q_vcmp_gt_VhfVhf(x1, lo_cap);
        HVX_VectorPred q2 = Q6_Q_vcmp_gt_VhfVhf(x2, lo_cap);
        HVX_VectorPred q3 = Q6_Q_vcmp_gt_VhfVhf(x3, lo_cap);

        x0 = Q6_V_vmux_QVV(q0, x0, lo_cap);
        x1 = Q6_V_vmux_QVV(q1, x1, lo_cap);
        x2 = Q6_V_vmux_QVV(q2, x2, lo_cap);
        x3 = Q6_V_vmux_QVV(q3, x3, lo_cap);

#if __HVX_ARCH__ >= 81
        HVX_Vector ki0 = Q6_Vh_equals_Vhf_rnd(x0);
        HVX_Vector ki1 = Q6_Vh_equals_Vhf_rnd(x1);
        HVX_Vector ki2 = Q6_Vh_equals_Vhf_rnd(x2);
        HVX_Vector ki3 = Q6_Vh_equals_Vhf_rnd(x3);
#else
        HVX_Vector ki0 = Q6_Vh_equals_Vhf(Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x0, half_h)));
        HVX_Vector ki1 = Q6_Vh_equals_Vhf(Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x1, half_h)));
        HVX_Vector ki2 = Q6_Vh_equals_Vhf(Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x2, half_h)));
        HVX_Vector ki3 = Q6_Vh_equals_Vhf(Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x3, half_h)));
#endif

        x0 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x0, Q6_Vhf_equals_Vh(ki0)));
        x1 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x1, Q6_Vhf_equals_Vh(ki1)));
        x2 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x2, Q6_Vhf_equals_Vh(ki2)));
        x3 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x3, Q6_Vhf_equals_Vh(ki3)));

#if __HVX_ARCH__ >= 79
        HVX_Vector p0 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfRhf(x0, c3_pair), c2);
        HVX_Vector p1 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfRhf(x1, c3_pair), c2);
        HVX_Vector p2 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfRhf(x2, c3_pair), c2);
        HVX_Vector p3 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfRhf(x3, c3_pair), c2);
#else
        HVX_Vector p0 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(x0, c3_v), c2);
        HVX_Vector p1 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(x1, c3_v), c2);
        HVX_Vector p2 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(x2, c3_v), c2);
        HVX_Vector p3 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(x3, c3_v), c2);
#endif

        p0 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p0, x0), c1);
        p1 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p1, x1), c1);
        p2 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p2, x2), c1);
        p3 = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p3, x3), c1);

        p0 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p0, x0), c0));
        p1 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p1, x1), c0));
        p2 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p2, x2), c0));
        p3 = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p3, x3), c0));

        p0 = Q6_V_vmux_QVV(q0, Q6_Vh_vadd_VhVh(p0, Q6_Vh_vasl_VhR(ki0, 10)), zero);
        p1 = Q6_V_vmux_QVV(q1, Q6_Vh_vadd_VhVh(p1, Q6_Vh_vasl_VhR(ki1, 10)), zero);
        p2 = Q6_V_vmux_QVV(q2, Q6_Vh_vadd_VhVh(p2, Q6_Vh_vasl_VhR(ki2, 10)), zero);
        p3 = Q6_V_vmux_QVV(q3, Q6_Vh_vadd_VhVh(p3, Q6_Vh_vasl_VhR(ki3, 10)), zero);

        hvx_vmem(dp + 0u) = p0;
        hvx_vmem(dp + 2048u) = p1;
        hvx_vmem(dp + 4096u) = p2;
        hvx_vmem(dp + 6144u) = p3;

        vsum0 = Q6_Vqf16_vadd_Vqf16Vhf(vsum0, p0);
        vsum1 = Q6_Vqf16_vadd_Vqf16Vhf(vsum1, p1);
        vsum2 = Q6_Vqf16_vadd_Vqf16Vhf(vsum2, p2);
        vsum3 = Q6_Vqf16_vadd_Vqf16Vhf(vsum3, p3);
        sp += 8192u;
        dp += 8192u;
    }
    return Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vqf16(
        Q6_Vqf16_vadd_Vqf16Vqf16(vsum0, vsum1),
        Q6_Vqf16_vadd_Vqf16Vqf16(vsum2, vsum3)));
}

// Pure-HVX scalar-free online softmax + fused O_f32 accumulation:
//   ZERO mp_buf / tlo / thi HVX->scalar stalls, ZERO exp2f@plt libm calls!
static inline HVX_Vector hvx_exp2_qf16_vec(HVX_Vector x) {
    const HVX_Vector zero = Q6_V_vzero();
    const HVX_Vector lo_cap = hvx_splat_f16_bits(0xCAE0u);
    const HVX_Vector c0 = hvx_splat_f16_bits(0x3C00u);
    const HVX_Vector c1 = hvx_splat_f16_bits(0x398Cu);
    const HVX_Vector c2 = hvx_splat_f16_bits(0x33C2u);
#if __HVX_ARCH__ >= 79
    const uint32_t c3_pair = 0x2B0E2B0Eu;
#else
    const HVX_Vector c3_v = hvx_splat_f16_bits(0x2B0Eu);
#endif
#if __HVX_ARCH__ < 81
    const HVX_Vector half_h = hvx_splat_f16_bits(0x3800u);
#endif
    HVX_VectorPred q = Q6_Q_vcmp_gt_VhfVhf(x, lo_cap);
    x = Q6_V_vmux_QVV(q, x, lo_cap);
#if __HVX_ARCH__ >= 81
    HVX_Vector ki = Q6_Vh_equals_Vhf_rnd(x);
#else
    HVX_Vector ki = Q6_Vh_equals_Vhf(Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x, half_h)));
#endif
    x = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x, Q6_Vhf_equals_Vh(ki)));
#if __HVX_ARCH__ >= 79
    HVX_Vector p = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfRhf(x, c3_pair), c2);
#else
    HVX_Vector p = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(x, c3_v), c2);
#endif
    p = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p, x), c1);
    p = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(p, x), c0));
    return Q6_V_vmux_QVV(q, Q6_Vh_vadd_VhVh(p, Q6_Vh_vasl_VhR(ki, 10)), zero);
}

static __attribute__((noinline)) void fa_softmax_and_acc_slice(const pool_t * p, uint32_t wid, uint32_t nw) {
    uint32_t Qb = p->u0, kb_valid = p->u1, Kb = p->u2, n_kt = Kb / 32;
    uint32_t pairs = (Qb + 1) / 2;
    uint32_t r0 = ((pairs * wid) / nw) * 2;
    uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
    const __fp16 * St = (const __fp16 *) p->a;
    __fp16 * Pt = (__fp16 *) p->out;
    const __fp16 * Ochk = (const __fp16 *) p->d;
    float * Of32 = (float *) p->aux;
    HVX_Vector * mvec_v = (HVX_Vector *) p->b;
    HVX_Vector * lvec_v = (HVX_Vector *) p->c;
    int first = (int) p->u3;
    int has_prev = (int) p->u4;
    uint32_t causal = p->m_causal;
    uint32_t q_off = p->m_qoff, k_off = p->m_koff;
    uint32_t b0s = p->m_b0s, b0e = p->m_b0e, b1s = p->m_b1s, b1e = p->m_b1e;
    const HVX_Vector neg_inf_h = hvx_splat_f16_bits(0xFBFFu); // -65504.0 FP16
    const HVX_Vector zero = Q6_V_vzero();
    const HVX_Vector one_h = hvx_splat_f16_bits(0x3C00u);

    #define BUILD_CAUSAL_MASK(KT_IDX, Q0_IDX, Q1_IDX, HAS1, DST_ALLOW_BUF) do { \
        uint32_t _kbase = k_off + (KT_IDX) * 32u; \
        int _in0_b0 = (b0e > b0s && (Q0_IDX) >= b0s && (Q0_IDX) < b0e); \
        int _in0_b1 = (b1e > b1s && (Q0_IDX) >= b1s && (Q0_IDX) < b1e); \
        int _in1_b0 = ((HAS1) && b0e > b0s && (Q1_IDX) >= b0s && (Q1_IDX) < b0e); \
        int _in1_b1 = ((HAS1) && b1e > b1s && (Q1_IDX) >= b1s && (Q1_IDX) < b1e); \
        for (uint32_t _j = 0; _j < 32u; _j++) { \
            uint32_t _kpos = _kbase + _j; \
            int _v = ((KT_IDX) * 32u + _j < kb_valid); \
            int _ok0 = _v && (_kpos <= (Q0_IDX) || (_in0_b0 && _kpos >= b0s && _kpos < b0e) || (_in0_b1 && _kpos >= b1s && _kpos < b1e)); \
            int _ok1 = (HAS1) && _v && (_kpos <= (Q1_IDX) || (_in1_b0 && _kpos >= b0s && _kpos < b0e) || (_in1_b1 && _kpos >= b1s && _kpos < b1e)); \
            (DST_ALLOW_BUF)[_j * 2 + 0] = _ok0 ? 0xFFFFu : 0x0000u; \
            (DST_ALLOW_BUF)[_j * 2 + 1] = _ok1 ? 0xFFFFu : 0x0000u; \
        } \
    } while (0)

    uint32_t kt_full = kb_valid / 32;
    const int prev_is_first = (has_prev && !first && p->f0 > 0.5f);
    for (uint32_t r = r0; r < r1; r += 2) {
        if (r >= Qb) break;
        uint32_t rt = r / 32, rh = (r % 32) / 2;
        const __fp16 * st_base = St + (size_t) rt * n_kt * HMX_TILE_ELMS;
        __fp16 * pt_base = Pt + (size_t) rt * n_kt * HMX_TILE_ELMS;
        int has1 = (r + 1 < Qb);
        uint32_t gq0 = q_off + r;
        uint32_t gq1 = q_off + r + 1;

        HVX_Vector vmax_p = neg_inf_h;
        if (!causal) {
            HVX_Vector vm0 = neg_inf_h, vm1 = neg_inf_h, vm2 = neg_inf_h, vm3 = neg_inf_h;
            HVX_Vector vm4 = neg_inf_h, vm5 = neg_inf_h, vm6 = neg_inf_h, vm7 = neg_inf_h;
            uint32_t k1 = 0;
            for (; k1 + 7 < kt_full; k1 += 8) {
                vm0 = Q6_Vhf_vmax_VhfVhf(vm0, ((const HVX_Vector *)(st_base + (k1 + 0) * HMX_TILE_ELMS))[rh]);
                vm1 = Q6_Vhf_vmax_VhfVhf(vm1, ((const HVX_Vector *)(st_base + (k1 + 1) * HMX_TILE_ELMS))[rh]);
                vm2 = Q6_Vhf_vmax_VhfVhf(vm2, ((const HVX_Vector *)(st_base + (k1 + 2) * HMX_TILE_ELMS))[rh]);
                vm3 = Q6_Vhf_vmax_VhfVhf(vm3, ((const HVX_Vector *)(st_base + (k1 + 3) * HMX_TILE_ELMS))[rh]);
                vm4 = Q6_Vhf_vmax_VhfVhf(vm4, ((const HVX_Vector *)(st_base + (k1 + 4) * HMX_TILE_ELMS))[rh]);
                vm5 = Q6_Vhf_vmax_VhfVhf(vm5, ((const HVX_Vector *)(st_base + (k1 + 5) * HMX_TILE_ELMS))[rh]);
                vm6 = Q6_Vhf_vmax_VhfVhf(vm6, ((const HVX_Vector *)(st_base + (k1 + 6) * HMX_TILE_ELMS))[rh]);
                vm7 = Q6_Vhf_vmax_VhfVhf(vm7, ((const HVX_Vector *)(st_base + (k1 + 7) * HMX_TILE_ELMS))[rh]);
            }
            vm0 = Q6_Vhf_vmax_VhfVhf(Q6_Vhf_vmax_VhfVhf(vm0, vm1), Q6_Vhf_vmax_VhfVhf(vm2, vm3));
            vm4 = Q6_Vhf_vmax_VhfVhf(Q6_Vhf_vmax_VhfVhf(vm4, vm5), Q6_Vhf_vmax_VhfVhf(vm6, vm7));
            vmax_p = Q6_Vhf_vmax_VhfVhf(vm0, vm4);
            for (; k1 < n_kt; k1++) {
                HVX_Vector v = ((const HVX_Vector *)(st_base + k1 * HMX_TILE_ELMS))[rh];
                if ((k1 + 1) * 32 > kb_valid) {
                    uint32_t ve = (kb_valid > k1 * 32) ? (kb_valid - k1 * 32) : 0;
                    HVX_VectorPred qv = Q6_Q_vsetq_R(ve * 4);
                    v = Q6_V_vmux_QVV(qv, v, neg_inf_h);
                }
                vmax_p = Q6_Vhf_vmax_VhfVhf(vmax_p, v);
            }
        } else {
            uint16_t __attribute__((aligned(128))) mbuf[64];
            for (uint32_t k1 = 0; k1 < n_kt; k1++) {
                HVX_Vector v = ((const HVX_Vector *)(st_base + k1 * HMX_TILE_ELMS))[rh];
                BUILD_CAUSAL_MASK(k1, gq0, gq1, has1, mbuf);
                HVX_VectorPred qallow = Q6_Q_vcmp_eq_VhVh(hvx_vmem(mbuf), Q6_Vh_vsplat_R(-1));
                v = Q6_V_vmux_QVV(qallow, v, neg_inf_h);
                vmax_p = Q6_Vhf_vmax_VhfVhf(vmax_p, v);
            }
        }
        // Every uint32 lane holds (rmax_even_f16, rmax_odd_f16) — ZERO scalar stack readback!
        vmax_p = Q6_Vhf_vmax_VhfVhf(vmax_p, Q6_V_vror_VR(vmax_p, 64));
        vmax_p = Q6_Vhf_vmax_VhfVhf(vmax_p, Q6_V_vror_VR(vmax_p, 32));
        vmax_p = Q6_Vhf_vmax_VhfVhf(vmax_p, Q6_V_vror_VR(vmax_p, 16));
        vmax_p = Q6_Vhf_vmax_VhfVhf(vmax_p, Q6_V_vror_VR(vmax_p, 8));
        vmax_p = Q6_Vhf_vmax_VhfVhf(vmax_p, Q6_V_vror_VR(vmax_p, 4));

        HVX_Vector vm_pair = vmax_p;
        HVX_Vector va0 = zero, va1 = zero;
        if (!first) {
            HVX_Vector m_old_v = mvec_v[r >> 1];
            vm_pair = Q6_Vhf_vmax_VhfVhf(m_old_v, vmax_p);
            HVX_Vector diff_v = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(m_old_v, vm_pair));
            HVX_Vector alpha_h = hvx_exp2_qf16_vec(diff_v);
            // Native Wqf32 split (no vshuff!) puts all even lanes (row0) in lo, odd (row1) in hi!
            HVX_VectorPair ap = Q6_Wqf32_vmpy_VhfVhf(alpha_h, one_h);
            va0 = Q6_Vsf_equals_Vqf32(Q6_V_lo_W(ap));
            va1 = Q6_Vsf_equals_Vqf32(Q6_V_hi_W(ap));

            float * op0 = Of32 + (size_t) r * 128;
            float * op1 = Of32 + (size_t) (r + 1) * 128;
            fa_sm_rescale_o(op0, op1, Ochk, rt, rh, has1, has_prev, prev_is_first, va0, va1);
        }
        HVX_Vector vsum_hf = zero;
        uint32_t kt_i = 0;
        if (!causal && kt_full >= 4u) {
            vsum_hf = fa_sm_pass2_4way(st_base, pt_base, rh, kt_full, vm_pair);
            kt_i = kt_full & ~3u;
        }
        HVX_Vector tail0 = zero, tail1 = zero;
        for (; kt_i < n_kt; kt_i++) {
            HVX_Vector s = ((const HVX_Vector *)(st_base + kt_i * HMX_TILE_ELMS))[rh];
            HVX_Vector e = hvx_exp2_qf16_vec(Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(s, vm_pair)));
            if (causal) {
                uint16_t __attribute__((aligned(128))) mbuf[64];
                BUILD_CAUSAL_MASK(kt_i, gq0, gq1, has1, mbuf);
                HVX_VectorPred qallow = Q6_Q_vcmp_eq_VhVh(hvx_vmem(mbuf), Q6_Vh_vsplat_R(-1));
                e = Q6_V_vmux_QVV(qallow, e, zero);
            } else if ((kt_i + 1) * 32 > kb_valid) {
                uint32_t ve = (kb_valid > kt_i * 32) ? (kb_valid - kt_i * 32) : 0;
                HVX_VectorPred qv = Q6_Q_vsetq_R(ve * 4);
                e = Q6_V_vmux_QVV(qv, e, zero);
            }
            ((HVX_Vector *)(pt_base + kt_i * HMX_TILE_ELMS))[rh] = e;
            // Exact FP32 tail sum (immune to hexagon-clang Vqf16 accumulator bug!)
            HVX_VectorPair te = Q6_Wqf32_vmpy_VhfVhf(e, one_h);
            tail0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(tail0, Q6_Vsf_equals_Vqf32(Q6_V_lo_W(te))));
            tail1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(tail1, Q6_Vsf_equals_Vqf32(Q6_V_hi_W(te))));
        }
        #undef BUILD_CAUSAL_MASK

        // Combine 4-way FP16 sum + exact FP32 tail sum in QF32 (ZERO Vqf16 across loops!).
        HVX_VectorPair sp = fa_sm_reduce_vsum_hf(vsum_hf);
        HVX_Vector s0 = Q6_V_lo_W(sp);
        HVX_Vector s1 = Q6_V_hi_W(sp);
        if ((causal || (kt_full & 3u) != 0u || (kb_valid & 31u) != 0u)) {
            HVX_Vector tq0 = Q6_Vqf32_vadd_VsfVsf(tail0, zero);
            HVX_Vector tq1 = Q6_Vqf32_vadd_VsfVsf(tail1, zero);
            tq0 = Q6_Vqf32_vadd_Vqf32Vqf32(tq0, Q6_V_vror_VR(tq0, 64));
            tq1 = Q6_Vqf32_vadd_Vqf32Vqf32(tq1, Q6_V_vror_VR(tq1, 64));
            tq0 = Q6_Vqf32_vadd_Vqf32Vqf32(tq0, Q6_V_vror_VR(tq0, 32));
            tq1 = Q6_Vqf32_vadd_Vqf32Vqf32(tq1, Q6_V_vror_VR(tq1, 32));
            tq0 = Q6_Vqf32_vadd_Vqf32Vqf32(tq0, Q6_V_vror_VR(tq0, 16));
            tq1 = Q6_Vqf32_vadd_Vqf32Vqf32(tq1, Q6_V_vror_VR(tq1, 16));
            tq0 = Q6_Vqf32_vadd_Vqf32Vqf32(tq0, Q6_V_vror_VR(tq0, 8));
            tq1 = Q6_Vqf32_vadd_Vqf32Vqf32(tq1, Q6_V_vror_VR(tq1, 8));
            tq0 = Q6_Vqf32_vadd_Vqf32Vqf32(tq0, Q6_V_vror_VR(tq0, 4));
            tq1 = Q6_Vqf32_vadd_Vqf32Vqf32(tq1, Q6_V_vror_VR(tq1, 4));
            s0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(tq0, s0));
            s1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(tq1, s1));
        }
        mvec_v[r >> 1] = vm_pair;
        if (first) {
            lvec_v[r] = s0;
            if (has1) lvec_v[r + 1] = s1;
        } else {
            lvec_v[r] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(lvec_v[r], va0), s0));
            if (has1) lvec_v[r + 1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(lvec_v[r + 1], va1), s1));
        }
    }
}

static void run_job_slice(uint32_t wid, uint32_t nw) {
    const pool_t * p = &g_pool;
    switch (p->kind) {
        case JOB_DEQUANT_QI21: {
            // u1 = nb_t, u2 = kc_t; optional slice via u3 = t_base, u4 = t_count (0 => full range).
            uint32_t nb_t = p->u1, kc_t = p->u2, total = nb_t * kc_t;
            uint32_t base = (p->u4 > 0u) ? p->u3 : 0u;
            uint32_t cnt = (p->u4 > 0u) ? p->u4 : total;
            if (base + cnt > total) cnt = (base < total) ? (total - base) : 0u;
            uint32_t t0 = base + (cnt * wid) / nw, t1 = base + (cnt * (wid + 1)) / nw;
            const uint8_t * wq = (const uint8_t *) p->a;
            const uint16_t * wsm = (const uint16_t *) p->b;
            __fp16 * wf = (__fp16 *) p->out;
            for (uint32_t t = t0; t < t1; t++) {
                uint32_t ni = t / kc_t;
                uint32_t ki = t % kc_t;
                size_t src_idx = (size_t) ki * nb_t + ni;
                dequant_qi21_tile(wq + src_idx * 512, wsm + src_idx * 64, wf + (size_t) t * HMX_TILE_ELMS);
            }
            break;
        }
        case JOB_PACK_ACT: {
            // rows = u0, K = u1, src_stride = u2 (even row boundaries!)
            uint32_t pairs = p->u0 / 2;
            uint32_t r0 = ((pairs * wid) / nw) * 2;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
            if (r1 > r0) pack_act_chunk_hvx((__fp16 *) p->out, (const __fp16 *) p->a, p->u0, p->u1, p->u2, r0, r1);
            break;
        }
        case JOB_UNPACK_OUT: {
            // rows = u0, N = u1, dst_stride = u2, add = u3 (handles odd u0 cleanly!)
            uint32_t pairs = (p->u0 + 1) / 2;
            uint32_t r0 = ((pairs * wid) / nw) * 2;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
            if (r1 > r0) unpack_out_tiles_hvx((__fp16 *) p->out, (const __fp16 *) p->a, p->u0, p->u1, p->u2, r0, r1, (int) p->u3);
            break;
        }
        case JOB_UNPACK_SWIGLU: {
            // a = C_gate_tiles [mt, nt, 1024], b = C_up_tiles [mt, nt, 1024]
            // out = act [rows, N_full] row-major (stride = u2)
            // u0 = rows, u1 = nb, u2 = dst_stride (handles odd u0 cleanly!)
            uint32_t nb = p->u1, n_nt = nb / 32;
            uint32_t pairs = (p->u0 + 1) / 2;
            uint32_t r0 = ((pairs * wid) / nw) * 2;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
            const __fp16 * gt = (const __fp16 *) p->a;
            const __fp16 * ut = (const __fp16 *) p->b;
            __fp16 * dst = (__fp16 *) p->out;
            const HVX_Vector one = hvx_splat_f32(1.0f);
            for (uint32_t r = r0; r < r1; r += 2) {
                uint32_t rt = r / 32, rh = (r % 32) / 2;
                const __fp16 * g0 = gt + (size_t) rt * n_nt * HMX_TILE_ELMS;
                const __fp16 * u0p = ut + (size_t) rt * n_nt * HMX_TILE_ELMS;
                __fp16 * d0 = dst + (size_t) r * p->u2;
                __fp16 * d1 = dst + (size_t) (r + 1) * p->u2;
                for (uint32_t c = 0; c < nb; c += 64) {
                    HVX_VectorPair gp = Q6_W_vdeal_VVR(((const HVX_Vector *)(g0 + HMX_TILE_ELMS))[rh], ((const HVX_Vector *)g0)[rh], -2);
                    HVX_VectorPair up = Q6_W_vdeal_VVR(((const HVX_Vector *)(u0p + HMX_TILE_ELMS))[rh], ((const HVX_Vector *)u0p)[rh], -2);
                    for (int rr = 0; rr < 2; rr++) {
                        if (r + rr >= p->u0) break;
                        HVX_Vector gv = (rr == 0) ? Q6_V_lo_W(gp) : Q6_V_hi_W(gp);
                        HVX_Vector uv = (rr == 0) ? Q6_V_lo_W(up) : Q6_V_hi_W(up);
                        HVX_VectorPair g32 = hvx_f16_to_f32(gv);
                        HVX_VectorPair u32 = hvx_f16_to_f32(uv);
                        HVX_Vector g_lo = Q6_V_lo_W(g32), g_hi = Q6_V_hi_W(g32);
                        HVX_Vector u_lo = Q6_V_lo_W(u32), u_hi = Q6_V_hi_W(u32);
#if __HVX_ARCH__ >= 79
                        HVX_Vector d_lo = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one, hvx_exp_f32(Q6_Vsf_vfneg_Vsf(g_lo))));
                        HVX_Vector d_hi = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one, hvx_exp_f32(Q6_Vsf_vfneg_Vsf(g_hi))));
#else
                        const HVX_Vector f32_sign = Q6_V_vsplat_R(0x80000000u);
                        HVX_Vector d_lo = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one, hvx_exp_f32(Q6_V_vxor_VV(g_lo, f32_sign))));
                        HVX_Vector d_hi = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one, hvx_exp_f32(Q6_V_vxor_VV(g_hi, f32_sign))));
#endif
                        // Pure HVX Newton-Raphson reciprocal (no scalar loop, no stack bounce!)
                        HVX_Vector s_lo = Q6_Vqf32_vmpy_VsfVsf(g_lo, hvx_recip_pos_f32(d_lo));
                        HVX_Vector s_hi = Q6_Vqf32_vmpy_VsfVsf(g_hi, hvx_recip_pos_f32(d_hi));
                        HVX_Vector o_lo = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(s_lo, Q6_V_vzero()), Q6_Vqf32_vadd_VsfVsf(u_lo, Q6_V_vzero())));
                        HVX_Vector o_hi = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(s_hi, Q6_V_vzero()), Q6_Vqf32_vadd_VsfVsf(u_hi, Q6_V_vzero())));
                        hvx_vmemu((rr == 0 ? d0 : d1) + c) = hvx_f32_to_f16(o_lo, o_hi);
                    }
                    g0 += 2 * HMX_TILE_ELMS; u0p += 2 * HMX_TILE_ELMS;
                }
            }
            break;
        }
        case JOB_LN_MOD: {
            // a = H [M, D] fp16, b = scale [D] fp32, out = Xnorm [M, D] fp16
            uint32_t M = p->u0, D = p->u1;
            uint32_t r0 = (M * wid) / nw, r1 = (M * (wid + 1)) / nw;
            const __fp16 * H = (const __fp16 *) p->a;
            const float * sc = (const float *) p->b;
            __fp16 * O = (__fp16 *) p->out;
            const float invD = 1.0f / (float) D;
            const HVX_Vector one = hvx_splat_f32(1.0f);
            for (uint32_t m = r0; m < r1; m++) {
                if (m + 1 < r1) hex_l2fetch(H + (size_t) (m + 1) * D, D * 2u, D * 2u, 1u);
                const __fp16 * hp = H + (size_t) m * D;
                __fp16 * op = O + (size_t) m * D;
                HVX_Vector vs = Q6_V_vzero(), vsq = Q6_V_vzero();
                for (uint32_t d = 0; d < D; d += 64) {
                    HVX_VectorPair p32 = hvx_f16_to_f32(hvx_vmemu(hp + d));
                    HVX_Vector l = Q6_V_lo_W(p32), h = Q6_V_hi_W(p32);
                    vs = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vs, Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(l, h))));
                    HVX_Vector sq = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(l, l), Q6_Vqf32_vmpy_VsfVsf(h, h)));
                    vsq = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vsq, sq));
                }
                float mean = hvx_sum_f32_vec(vs) * invD;
                float var = hvx_sum_f32_vec(vsq) * invD - mean * mean;
                if (var < 0.0f) var = 0.0f;
                float inv_std = 1.0f / sqrtf(var + 1e-6f);
                HVX_Vector vmean = hvx_splat_f32(mean);
                HVX_Vector vis = hvx_splat_f32(inv_std);
                for (uint32_t d = 0; d < D; d += 64) {
                    HVX_VectorPair p32 = hvx_f16_to_f32(hvx_vmemu(hp + d));
                    HVX_Vector s0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one, hvx_vmemu(sc + d)));
                    HVX_Vector s1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one, hvx_vmemu(sc + d + 32)));
                    HVX_Vector o0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vsub_VsfVsf(Q6_V_lo_W(p32), vmean), Q6_Vqf32_vadd_VsfVsf(vis, Q6_V_vzero())), Q6_Vqf32_vadd_VsfVsf(s0, Q6_V_vzero())));
                    HVX_Vector o1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vsub_VsfVsf(Q6_V_hi_W(p32), vmean), Q6_Vqf32_vadd_VsfVsf(vis, Q6_V_vzero())), Q6_Vqf32_vadd_VsfVsf(s1, Q6_V_vzero())));
                    hvx_vmemu(op + d) = hvx_f32_to_f16(o0, o1);
                }
            }
            break;
        }
        case JOB_RMS_ROPE: {
            // Vectorized HVX RMSNorm + interleaved RoPE with fast_rsqrtf (zero libm sqrtf!)
            uint32_t M = p->u0, H = p->u1;
            uint32_t r0 = (M * wid) / nw, r1 = (M * (wid + 1)) / nw;
            __fp16 * X = (__fp16 *) p->out;
            const float * W = (const float *) p->a;
            const float * Ctab = (const float *) p->b;
            const float * Stab = (const float *) p->c;
            const HVX_Vector w0 = hvx_vmemu(W + 0);
            const HVX_Vector w1 = hvx_vmemu(W + 32);
            const HVX_Vector w2 = hvx_vmemu(W + 64);
            const HVX_Vector w3 = hvx_vmemu(W + 96);
            HVX_VectorPair wp01 = Q6_W_vdeal_VVR(w1, w0, -4);
            HVX_VectorPair wp23 = Q6_W_vdeal_VVR(w3, w2, -4);
            const HVX_Vector we0 = Q6_V_lo_W(wp01), wo0 = Q6_V_hi_W(wp01);
            const HVX_Vector we1 = Q6_V_lo_W(wp23), wo1 = Q6_V_hi_W(wp23);
            const HVX_Vector zero = Q6_V_vzero();
            for (uint32_t m = r0; m < r1; m++) {
                if (m + 1 < r1) hex_l2fetch(X + (size_t) (m + 1) * H * 128, H * 256, H * 256, 1);
                const HVX_Vector c0 = hvx_vmemu(Ctab + (size_t) m * 64 + 0);
                const HVX_Vector c1 = hvx_vmemu(Ctab + (size_t) m * 64 + 32);
                const HVX_Vector s0 = hvx_vmemu(Stab + (size_t) m * 64 + 0);
                const HVX_Vector s1 = hvx_vmemu(Stab + (size_t) m * 64 + 32);
                for (uint32_t h = 0; h < H; h++) {
                    __fp16 * xp = X + ((size_t) m * H + h) * 128;
                    HVX_VectorPair p01 = hvx_f16_to_f32(hvx_vmemu(xp + 0));
                    HVX_VectorPair p23 = hvx_f16_to_f32(hvx_vmemu(xp + 64));
                    HVX_Vector x0 = Q6_V_lo_W(p01), x1 = Q6_V_hi_W(p01);
                    HVX_Vector x2 = Q6_V_lo_W(p23), x3 = Q6_V_hi_W(p23);
                    HVX_Vector sq = Q6_Vqf32_vadd_Vqf32Vqf32(
                        Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, x0), Q6_Vqf32_vmpy_VsfVsf(x1, x1)),
                        Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x2, x2), Q6_Vqf32_vmpy_VsfVsf(x3, x3)));
                    float mean_sq = hvx_sum_f32_vec(Q6_Vsf_equals_Vqf32(sq)) * (1.0f / 128.0f);
                    HVX_Vector vir = Q6_Vqf32_vadd_VsfVsf(hvx_splat_f32(fast_rsqrtf(mean_sq + 1e-6f)), zero);
                    HVX_VectorPair d01 = Q6_W_vdeal_VVR(x1, x0, -4);
                    HVX_VectorPair d23 = Q6_W_vdeal_VVR(x3, x2, -4);
                    HVX_Vector r0e = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_V_lo_W(d01), we0), vir));
                    HVX_Vector r0o = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_V_hi_W(d01), wo0), vir));
                    HVX_Vector r1e = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_V_lo_W(d23), we1), vir));
                    HVX_Vector r1o = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_V_hi_W(d23), wo1), vir));
                    HVX_Vector o0e = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(r0e, c0), Q6_Vqf32_vmpy_VsfVsf(r0o, s0)));
                    HVX_Vector o0o = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(r0e, s0), Q6_Vqf32_vmpy_VsfVsf(r0o, c0)));
                    HVX_Vector o1e = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(r1e, c1), Q6_Vqf32_vmpy_VsfVsf(r1o, s1)));
                    HVX_Vector o1o = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(r1e, s1), Q6_Vqf32_vmpy_VsfVsf(r1o, c1)));
                    HVX_VectorPair sh0 = Q6_W_vshuff_VVR(o0o, o0e, -4);
                    HVX_VectorPair sh1 = Q6_W_vshuff_VVR(o1o, o1e, -4);
                    hvx_vmemu(xp + 0)  = hvx_f32_to_f16(Q6_V_lo_W(sh0), Q6_V_hi_W(sh0));
                    hvx_vmemu(xp + 64) = hvx_f32_to_f16(Q6_V_lo_W(sh1), Q6_V_hi_W(sh1));
                }
            }
            break;
        }
        case JOB_RES_GATE: {
            // out = H [M, D] fp16, a = X [M, D] fp16, b = tanh_gate [D] fp32 (pre-tanh'd!)
            uint32_t M = p->u0, D = p->u1;
            uint32_t r0 = (M * wid) / nw, r1 = (M * (wid + 1)) / nw;
            __fp16 * H = (__fp16 *) p->out;
            const __fp16 * X = (const __fp16 *) p->a;
            const float * G = (const float *) p->b;
            const HVX_Vector z = Q6_V_vzero();
            for (uint32_t m = r0; m < r1; m++) {
                if (m + 1 < r1) {
                    hex_l2fetch(H + (size_t) (m + 1) * D, D * 2u, D * 2u, 1u);
                    hex_l2fetch(X + (size_t) (m + 1) * D, D * 2u, D * 2u, 1u);
                }
                __fp16 * hp = H + (size_t) m * D;
                const __fp16 * xp = X + (size_t) m * D;
                for (uint32_t d = 0; d < D; d += 64) {
                    HVX_VectorPair h32 = hvx_f16_to_f32(hvx_vmemu(hp + d));
                    HVX_VectorPair x32 = hvx_f16_to_f32(hvx_vmemu(xp + d));
                    HVX_Vector g0 = hvx_vmemu(G + d), g1 = hvx_vmemu(G + d + 32);
                    HVX_Vector o0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(Q6_V_lo_W(x32), g0), Q6_V_lo_W(h32)));
                    HVX_Vector o1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(Q6_V_hi_W(x32), g1), Q6_V_hi_W(h32)));
                    hvx_vmemu(hp + d) = hvx_f32_to_f16(o0, o1);
                }
            }
            break;
        }
        case JOB_FA_SOFTMAX_AND_ACC: {
            fa_softmax_and_acc_slice(p, wid, nw);
            break;
        }
        case JOB_PACK_WT: {
            // Parallel pack_wt_rows_to_tiles_hvx: a = src, out = dst_tiles, u0 = rows, u1 = K, u2 = src_stride
            uint32_t pairs = p->u0 / 2;
            uint32_t r0 = ((pairs * wid) / nw) * 2;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
            if (r1 > r0) pack_wt_rows_to_tiles_hvx((__fp16 *) p->out, (const __fp16 *) p->a, p->u0, p->u1, p->u2, r0, r1);
            break;
        }
        case JOB_PACK_VCOLS: {
            // Parallel pack_v_cols_to_tiles_hvx: a = src, out = dst_tiles, u0 = rows, u1 = D, u2 = src_stride, u3 = n_rt
            uint32_t pairs = p->u0 / 2;
            uint32_t r0 = ((pairs * wid) / nw) * 2;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
            if (r1 > r0) pack_v_cols_to_tiles_hvx((__fp16 *) p->out, (const __fp16 *) p->a, p->u0, p->u1, p->u2, p->u3, r0, r1);
            break;
        }
        case JOB_FA_ACC_O: {
            // Parallel HVX O_f32 += O_chk: a = O_chk, aux = O_f32, u0 = q_rows, u1 = hd_t (4)
            uint32_t Qb = p->u0, hd_t = p->u1, HD = hd_t * 32;
            uint32_t pairs = (Qb + 1) / 2;
            uint32_t r0 = ((pairs * wid) / nw) * 2;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
            const __fp16 * Ochk = (const __fp16 *) p->a;
            float * Of32 = (float *) p->aux;
            for (uint32_t r = r0; r < r1; r += 2) {
                if (r >= Qb) break;
                uint32_t rt = r / 32, rh = (r % 32) / 2;
                const __fp16 * src = Ochk + (size_t) rt * hd_t * HMX_TILE_ELMS;
                float * op0 = Of32 + (size_t) r * HD;
                float * op1 = Of32 + (size_t) (r + 1) * HD;
                int has1 = (r + 1 < Qb);
                for (uint32_t ct = 0; ct < hd_t; ct++) {
                    HVX_VectorPair o32 = hvx_f16_to_f32(((const HVX_Vector *)(src + ct * HMX_TILE_ELMS))[rh]);
                    HVX_VectorPair orow = Q6_W_vdeal_VVR(Q6_V_hi_W(o32), Q6_V_lo_W(o32), -4);
                    hvx_vmem(op0 + ct * 32) = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(hvx_vmem(op0 + ct * 32), Q6_V_lo_W(orow)));
                    if (has1) hvx_vmem(op1 + ct * 32) = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(hvx_vmem(op1 + ct * 32), Q6_V_hi_W(orow)));
                }
            }
            break;
        }
        case JOB_FA_NORM_O: {
            // Fused final O_chk add + vector-recip normalize (ZERO scalar div!) + write Q_ddr.
            uint32_t Qb = p->u0, D = p->u1;
            int only_chk = (p->u3 == 1u);
            uint32_t pairs = (Qb + 1) / 2;
            uint32_t r0 = ((pairs * wid) / nw) * 2;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2;
            const float * Of32 = (const float *) p->a;
            const HVX_Vector * lvec_v = (const HVX_Vector *) p->b;
            const __fp16 * Ochk = (const __fp16 *) p->d;
            __fp16 * Qdst = (__fp16 *) p->out;
            const HVX_Vector zero = Q6_V_vzero();
            const HVX_Vector one_f = hvx_splat_f32(1.0f);
            const HVX_Vector one_h = hvx_splat_f16_bits(0x3C00u);
            for (uint32_t r = r0; r < r1; r += 2) {
                if (r >= Qb) break;
                int has1 = (r + 1 < Qb);
                uint32_t rt = r / 32, rh = (r % 32) / 2;
                const __fp16 * src = Ochk + (size_t) rt * 4u * HMX_TILE_ELMS;
                HVX_Vector l0 = lvec_v[r];
                HVX_VectorPred qp0 = Q6_Q_vcmp_gt_VsfVsf(l0, zero);
                HVX_Vector vil0 = Q6_V_vmux_QVV(qp0, hvx_recip_pos_f32(Q6_V_vmux_QVV(qp0, l0, one_f)), zero);
                HVX_Vector vil1 = zero;
                if (has1) {
                    HVX_Vector l1 = lvec_v[r + 1];
                    HVX_VectorPred qp1 = Q6_Q_vcmp_gt_VsfVsf(l1, zero);
                    vil1 = Q6_V_vmux_QVV(qp1, hvx_recip_pos_f32(Q6_V_vmux_QVV(qp1, l1, one_f)), zero);
                }
                const float * op0 = Of32 + (size_t) r * 128;
                const float * op1 = Of32 + (size_t) (r + 1) * 128;
                HVX_Vector a0[4], a1[4];
                for (uint32_t ct = 0; ct < 4u; ct++) {
                    HVX_VectorPair o32 = Q6_Wqf32_vmpy_VhfVhf(((const HVX_Vector *)(src + ct * HMX_TILE_ELMS))[rh], one_h);
                    HVX_Vector o0 = Q6_Vsf_equals_Vqf32(Q6_V_lo_W(o32));
                    HVX_Vector o1 = Q6_Vsf_equals_Vqf32(Q6_V_hi_W(o32));
                    HVX_Vector s0 = only_chk ? o0
                        : Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(hvx_vmem(op0 + ct * 32), o0));
                    a0[ct] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(s0, vil0));
                    if (has1) {
                        HVX_Vector s1 = only_chk ? o1
                            : Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(hvx_vmem(op1 + ct * 32), o1));
                        a1[ct] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(s1, vil1));
                    }
                }
                __fp16 * d0 = Qdst + (size_t) r * D;
                hvx_vmemu(d0 + 0)  = hvx_f32_to_f16(a0[0], a0[1]);
                hvx_vmemu(d0 + 64) = hvx_f32_to_f16(a0[2], a0[3]);
                if (has1) {
                    __fp16 * d1 = Qdst + (size_t) (r + 1) * D;
                    hvx_vmemu(d1 + 0)  = hvx_f32_to_f16(a1[0], a1[1]);
                    hvx_vmemu(d1 + 64) = hvx_f32_to_f16(a1[2], a1[3]);
                }
            }
            break;
        }
        case JOB_PACK_ACT_TILED: {
            // One-shot pack X[M, K] -> X_tiled[K/512, M_pad/32, 16, 1024] (KC=512).
            // u0 = M, u1 = K, u2 = M_pad.
            uint32_t M = p->u0, K = p->u1, M_pad = p->u2;
            uint32_t n_k = K / 512u, mt_all = M_pad / 32u;
            uint32_t pairs = M_pad / 2u;
            uint32_t r0 = ((pairs * wid) / nw) * 2u;
            uint32_t r1 = ((pairs * (wid + 1)) / nw) * 2u;
            const __fp16 * src = (const __fp16 *) p->a;
            __fp16 * dst_base = (__fp16 *) p->out;
            const size_t k_slice_elms = (size_t) mt_all * 16u * HMX_TILE_ELMS;
            const HVX_Vector vz = Q6_V_vzero();
            for (uint32_t r = r0; r < r1; r += 2u) {
                uint32_t rt = r / 32u, rh = (r % 32u) / 2u;
                if (r >= M) {
                    for (uint32_t ki = 0; ki < n_k; ki++) {
                        __fp16 * tb = dst_base + (size_t) ki * k_slice_elms + (size_t) rt * 16u * HMX_TILE_ELMS;
                        for (uint32_t t = 0; t < 16u; t++) ((HVX_Vector *)(tb + t * HMX_TILE_ELMS))[rh] = vz;
                    }
                    continue;
                }
                if (r + 2u < M) hex_l2fetch(src + (size_t) (r + 2u) * K, K * 2u, K * 2u, 2u);
                const HVX_Vector * p0 = (const HVX_Vector *) (src + (size_t) r * K);
                const HVX_Vector * p1 = (r + 1u < M) ? (const HVX_Vector *) (src + (size_t) (r + 1u) * K) : NULL;
                for (uint32_t ki = 0; ki < n_k; ki++) {
                    __fp16 * tb0 = dst_base + (size_t) ki * k_slice_elms + (size_t) rt * 16u * HMX_TILE_ELMS;
                    __fp16 * tb1 = tb0 + HMX_TILE_ELMS;
                    for (uint32_t c = 0; c < 512u; c += 64u) {
                        HVX_Vector v1 = p1 ? *p1++ : vz;
                        HVX_VectorPair vp = Q6_W_vshuff_VVR(v1, *p0++, -2);
                        ((HVX_Vector *) tb0)[rh] = Q6_V_lo_W(vp);
                        ((HVX_Vector *) tb1)[rh] = Q6_V_hi_W(vp);
                        tb0 += 2u * HMX_TILE_ELMS;
                        tb1 += 2u * HMX_TILE_ELMS;
                    }
                }
            }
            break;
        }
        case JOB_SWIGLU_TILED: {
            // Pure in-place tiled SwiGLU using overflow-free Vqf16 exp2(-|g|*log2e)
            // (max rel err 1.4e-4, ZERO vdeal, ZERO vshuff, ~4x faster than hvx_exp_f32!).
            uint32_t nvecs = p->u0;
            uint32_t v0 = (nvecs * wid) / nw, v1 = (nvecs * (wid + 1)) / nw;
            HVX_Vector * gt = (HVX_Vector *) p->out;
            const HVX_Vector * ut = (const HVX_Vector *) p->b;
            const HVX_Vector zero = Q6_V_vzero();
            const HVX_Vector one_f = hvx_splat_f32(1.0f);
            const HVX_Vector one_h = hvx_splat_f16_bits(0x3C00u);
            const HVX_Vector neg_log2e_h = hvx_splat_f16_bits(0xBDC5u); // -1.4423828125 in FP16
            const HVX_Vector lo_cap = hvx_splat_f16_bits(0xCAE0u);      // -13.75
            const HVX_Vector c0 = hvx_splat_f16_bits(0x3C00u);
            const HVX_Vector c1 = hvx_splat_f16_bits(0x398Cu);
            const HVX_Vector c2 = hvx_splat_f16_bits(0x33C2u);
#if __HVX_ARCH__ >= 79
            const uint32_t c3_pair = 0x2B0E2B0Eu;
#else
            const HVX_Vector c3_v = hvx_splat_f16_bits(0x2B0Eu);
#endif
#if __HVX_ARCH__ < 81
            const HVX_Vector half_h = hvx_splat_f16_bits(0x3800u);
#endif
            for (uint32_t i = v0; i < v1; i++) {
                HVX_Vector gv = gt[i];
                HVX_Vector uv = ut[i];
                // a = -|g| * log2e <= 0 (clear sign bit for abs, multiply by -log2e)
                HVX_Vector abs_g = Q6_V_vand_VV(gv, hvx_splat_f16_bits(0x7FFFu));
                HVX_Vector x = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vmpy_VhfVhf(abs_g, neg_log2e_h));
                HVX_VectorPred q_ok = Q6_Q_vcmp_gt_VhfVhf(x, lo_cap);
                x = Q6_V_vmux_QVV(q_ok, x, lo_cap);
#if __HVX_ARCH__ >= 81
                HVX_Vector ki = Q6_Vh_equals_Vhf_rnd(x);
#else
                HVX_Vector ki = Q6_Vh_equals_Vhf(Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x, half_h)));
#endif
                x = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vsub_VhfVhf(x, Q6_Vhf_equals_Vh(ki)));
#if __HVX_ARCH__ >= 79
                HVX_Vector ep = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfRhf(x, c3_pair), c2);
#else
                HVX_Vector ep = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_VhfVhf(x, c3_v), c2);
#endif
                ep = Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(ep, x), c1);
                ep = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vadd_Vqf16Vhf(Q6_Vqf16_vmpy_Vqf16Vhf(ep, x), c0));
                HVX_Vector e_h = Q6_V_vmux_QVV(q_ok, Q6_Vh_vadd_VhVh(ep, Q6_Vh_vasl_VhR(ki, 10)), zero);
                // g >= 0 => num = 1, g < 0 => num = e; sig = num / (1 + e)
                HVX_VectorPred q_pos = Q6_Q_vcmp_gt_VhfVhf(gv, zero);
                HVX_Vector num_h = Q6_V_vmux_QVV(q_pos, one_h, e_h);
                HVX_Vector gu_h = Q6_Vhf_equals_Vqf16(Q6_Vqf16_vmpy_VhfVhf(
                    Q6_Vhf_equals_Vqf16(Q6_Vqf16_vmpy_VhfVhf(gv, num_h)), uv));
                HVX_VectorPair e32 = hvx_f16_to_f32(e_h);
                HVX_VectorPair gu32 = hvx_f16_to_f32(gu_h);
                HVX_Vector inv0 = hvx_recip_pos_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one_f, Q6_V_lo_W(e32))));
                HVX_Vector inv1 = hvx_recip_pos_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(one_f, Q6_V_hi_W(e32))));
                HVX_Vector o0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_V_lo_W(gu32), inv0));
                HVX_Vector o1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_V_hi_W(gu32), inv1));
                gt[i] = hvx_f32_to_f16(o0, o1);
            }
            break;
        }
        case JOB_RES_LN_MOD: {
            // Fused H += Proj * tanh(gate1); Xnorm = LN(H) * (1 + scale2) - single DDR pass over H!
            // out = H [M, D], aux = Xnorm [M, D], a = Proj [M, D], b = tanh_gate1 [D], c = scale2 [D].
            uint32_t M = p->u0, D = p->u1;
            uint32_t r0 = (M * wid) / nw, r1 = (M * (wid + 1)) / nw;
            __fp16 * H = (__fp16 *) p->out;
            __fp16 * O = (__fp16 *) p->aux;
            const __fp16 * X = (const __fp16 *) p->a;
            const float * G = (const float *) p->b;
            const float * sc = (const float *) p->c;
            const float invD = 1.0f / (float) D;
            const HVX_Vector one = hvx_splat_f32(1.0f);
            const HVX_Vector z = Q6_V_vzero();
            for (uint32_t m = r0; m < r1; m++) {
                if (m + 1 < r1) {
                    hex_l2fetch(H + (size_t) (m + 1) * D, D * 2u, D * 2u, 1u);
                    hex_l2fetch(X + (size_t) (m + 1) * D, D * 2u, D * 2u, 1u);
                }
                __fp16 * hp = H + (size_t) m * D;
                const __fp16 * xp = X + (size_t) m * D;
                __fp16 * op = O + (size_t) m * D;
                HVX_Vector vs = z, vsq = z;
                for (uint32_t d = 0; d < D; d += 64) {
                    HVX_VectorPair h32 = hvx_f16_to_f32(hvx_vmemu(hp + d));
                    HVX_VectorPair x32 = hvx_f16_to_f32(hvx_vmemu(xp + d));
                    HVX_Vector g0 = hvx_vmemu(G + d), g1 = hvx_vmemu(G + d + 32);
                    HVX_Vector o0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(Q6_V_lo_W(x32), g0), Q6_V_lo_W(h32)));
                    HVX_Vector o1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(Q6_V_hi_W(x32), g1), Q6_V_hi_W(h32)));
                    HVX_Vector h_new = hvx_f32_to_f16(o0, o1);
                    hvx_vmemu(hp + d) = h_new;
                    HVX_VectorPair nh32 = hvx_f16_to_f32(h_new);
                    HVX_Vector l = Q6_V_lo_W(nh32), h = Q6_V_hi_W(nh32);
                    vs = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vs, Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(l, h))));
                    HVX_Vector sq = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(l, l), Q6_Vqf32_vmpy_VsfVsf(h, h)));
                    vsq = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vsq, sq));
                }
                float mean = hvx_sum_f32_vec(vs) * invD;
                float var = hvx_sum_f32_vec(vsq) * invD - mean * mean;
                if (var < 0.0f) var = 0.0f;
                float inv_std = 1.0f / sqrtf(var + 1e-6f);
                HVX_Vector vmean = hvx_splat_f32(mean);
                HVX_Vector vis = Q6_Vqf32_vadd_VsfVsf(hvx_splat_f32(inv_std), z);
                for (uint32_t d = 0; d < D; d += 64) {
                    HVX_VectorPair p32 = hvx_f16_to_f32(hvx_vmemu(hp + d));
                    HVX_Vector s0 = Q6_Vqf32_vadd_VsfVsf(one, hvx_vmemu(sc + d));
                    HVX_Vector s1 = Q6_Vqf32_vadd_VsfVsf(one, hvx_vmemu(sc + d + 32));
                    HVX_Vector o0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vsub_VsfVsf(Q6_V_lo_W(p32), vmean), vis), s0));
                    HVX_Vector o1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vmpy_Vqf32Vqf32(Q6_Vqf32_vsub_VsfVsf(Q6_V_hi_W(p32), vmean), vis), s1));
                    hvx_vmemu(op + d) = hvx_f32_to_f16(o0, o1);
                }
            }
            break;
        }
        default: break;
    }
}

static void worker_main(void * arg) {
    uint32_t wid = (uint32_t) (uintptr_t) arg;
    qurt_hvx_lock(QURT_HVX_MODE_128B);
    uint32_t last_ep = 0;
    while (!atomic_load(&g_pool.stop)) {
        uint32_t ep = atomic_load(&g_pool.epoch);
        if (ep == last_ep) { hex_pause(); continue; }
        last_ep = ep;
        if (atomic_load(&g_pool.stop)) break;
        run_job_slice(wid, g_pool.u5);
        atomic_fetch_add(&g_pool.done, 1);
    }
    qurt_hvx_unlock();
}

static void dispatch_pool(uint32_t nw) {
    if (nw <= 1) {
        run_job_slice(0, 1);
        return;
    }
    g_pool.u5 = nw;
    atomic_store(&g_pool.done, 0);
    atomic_fetch_add(&g_pool.epoch, 1);
    run_job_slice(0, nw);
    atomic_fetch_add(&g_pool.done, 1);
    while (atomic_load(&g_pool.done) < nw) hex_pause();
}

// -----------------------------------------------------------------------------
// HTP Engine Context
// -----------------------------------------------------------------------------
typedef struct {
    uint32_t vtcm_rctx;
    uint8_t * vtcm_base;
    uint32_t vtcm_acq;
    uint32_t n_threads;
    uint32_t n_hvx;
    int initialized;
    int vtcm_held;
    int hmx_locked;
    uint32_t workers_spawned;
    uint32_t eff_nw;
    int hmx_spawned;
    int threads_active;
} htp_ctx_t;

static void stop_workers(htp_ctx_t * ctx) {
    if (!ctx->threads_active) return;
    if (ctx->hmx_spawned) {
        hmx_wait();
        atomic_store(&g_hmxq.stop, 1);
        atomic_fetch_add(&g_hmxq.seq, 1);
        int hst = 0; qurt_thread_join(g_hmx_thr, &hst);
        ctx->hmx_spawned = 0;
    }
    atomic_store(&g_pool.stop, 1);
    atomic_fetch_add(&g_pool.epoch, 1);
    for (uint32_t i = 1; i <= ctx->workers_spawned; i++) {
        int st = 0; qurt_thread_join(g_wt[i], &st);
    }
    ctx->workers_spawned = 0;
    ctx->eff_nw = 1;
    ctx->threads_active = 0;
}

static void start_workers(htp_ctx_t * ctx) {
    if (ctx->threads_active) return;
    atomic_store(&g_pool.stop, 0);
    atomic_store(&g_pool.epoch, 0);
    uint32_t spawned = 0;
    int my_prio = qurt_thread_get_priority(qurt_thread_get_id());
    if (my_prio < 1) my_prio = 1;
    for (uint32_t i = 1; i < ctx->n_hvx; i++) {
        qurt_thread_attr_t attr;
        qurt_thread_attr_init(&attr);
        qurt_thread_attr_set_stack_addr(&attr, g_wstk[i]);
        qurt_thread_attr_set_stack_size(&attr, WORKER_STACK);
        qurt_thread_attr_set_priority(&attr, my_prio);
        qurt_thread_attr_set_name(&attr, "qi21-hvx");
        if (qurt_thread_create(&g_wt[i], &attr, worker_main, (void *) (uintptr_t) i) == 0) spawned++;
    }
    ctx->workers_spawned = spawned;
    ctx->eff_nw = spawned + 1;

    atomic_store(&g_hmxq.stop, 0);
    atomic_store(&g_hmxq.seq, 0);
    atomic_store(&g_hmxq.done, 0);
    g_hmxq.rctx = ctx->vtcm_rctx;
    ctx->hmx_spawned = 0;
    {
        qurt_thread_attr_t attr;
        qurt_thread_attr_init(&attr);
        qurt_thread_attr_set_stack_addr(&attr, g_hmx_stk);
        qurt_thread_attr_set_stack_size(&attr, WORKER_STACK);
        qurt_thread_attr_set_priority(&attr, my_prio);
        qurt_thread_attr_set_name(&attr, "qi21-hmx");
        if (qurt_thread_create(&g_hmx_thr, &attr, hmx_worker_main, NULL) == 0) ctx->hmx_spawned = 1;
    }
    ctx->threads_active = 1;
}

static int vtcm_release_cb(unsigned int rctx, void * state) { (void) rctx; (void) state; return 0; }

static int ensure_init(htp_ctx_t * ctx) {
    if (ctx->initialized) return AEE_SUCCESS;
    HAP_setFARFRuntimeLoggingParams(0xffff, NULL, 0);

    // Power turbo vote
    HAP_power_request_t req;
    memset(&req, 0, sizeof(req));
    req.type = HAP_power_set_apptype; req.apptype = HAP_POWER_COMPUTE_CLIENT_CLASS;
    HAP_power_set((void *) ctx, &req);

    memset(&req, 0, sizeof(req));
    req.type = HAP_power_set_DCVS_v3;
    req.dcvs_v3.set_dcvs_enable = TRUE; req.dcvs_v3.dcvs_enable = FALSE;
    req.dcvs_v3.dcvs_option = HAP_DCVS_V2_PERFORMANCE_MODE;
    req.dcvs_v3.set_latency = TRUE; req.dcvs_v3.latency = 100;
    req.dcvs_v3.set_bus_params = TRUE;
    req.dcvs_v3.bus_params.min_corner = req.dcvs_v3.bus_params.max_corner = req.dcvs_v3.bus_params.target_corner = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.set_core_params = TRUE;
    req.dcvs_v3.core_params.min_corner = req.dcvs_v3.core_params.max_corner = req.dcvs_v3.core_params.target_corner = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.set_sleep_disable = TRUE; req.dcvs_v3.sleep_disable = TRUE;
#if (__HEXAGON_ARCH__ >= 79)
    HAP_set_dcvs_v3_protected_bus_corners(&req, 1);
    HAP_set_ddr_perf_mode(&req, 1);
    HAP_set_dcvs_v3_core_perf_mode(&req, HAP_DCVS_CLK_PERF_HIGH);
    HAP_set_dcvs_v3_bus_perf_mode(&req, HAP_DCVS_CLK_PERF_HIGH);
#endif
    HAP_power_set((void *) ctx, &req);

    memset(&req, 0, sizeof(req));
    req.type = HAP_power_set_HVX; req.hvx.power_up = TRUE;
    HAP_power_set((void *) ctx, &req);

    memset(&req, 0, sizeof(req));
    req.type = HAP_power_set_HMX_v2;
    req.hmx_v2.set_power = TRUE; req.hmx_v2.power_up = TRUE;
    req.hmx_v2.set_clock = TRUE;
    req.hmx_v2.target_corner = req.hmx_v2.min_corner = req.hmx_v2.max_corner = HAP_DCVS_EXP_VCORNER_MAX;
    req.hmx_v2.perf_mode = HAP_CLK_PERF_HIGH;
    if (HAP_power_set((void *) ctx, &req) != 0) {
        memset(&req, 0, sizeof(req));
        req.type = HAP_power_set_HMX; req.hmx.power_up = TRUE;
        HAP_power_set((void *) ctx, &req);
    }

    unsigned int total_sz = 0, avail_sz = 0;
    HAP_compute_res_query_VTCM(0, &total_sz, NULL, &avail_sz, NULL);
    if (total_sz == 0) total_sz = 8 * 1024 * 1024;
    unsigned int try_sz = (avail_sz >= 6 * 1024 * 1024) ? avail_sz : total_sz;
    if (try_sz > total_sz) try_sz = total_sz;

    compute_res_attr_t attr;
    HAP_compute_res_attr_init(&attr);
    HAP_compute_res_attr_set_serialize(&attr, 0);
    HAP_compute_res_attr_set_cache_mode(&attr, 1);
    HAP_compute_res_attr_set_vtcm_param_v2(&attr, try_sz, try_sz, 1024 * 1024);
    HAP_compute_res_attr_set_release_callback(&attr, vtcm_release_cb, (void *) ctx);
    HAP_compute_res_attr_set_hmx_param(&attr, 1);

    uint32_t rctx = HAP_compute_res_acquire(&attr, 1000000);
    if (!rctx) return AEE_ENOMEMORY;
    void * vptr = NULL; unsigned int vsz = 0;
    if (HAP_compute_res_attr_get_vtcm_ptr_v2(&attr, &vptr, &vsz) != 0 || !vptr) {
        HAP_compute_res_release(rctx);
        return AEE_ENOMEMORY;
    }
    ctx->vtcm_rctx = rctx;
    ctx->vtcm_base = (uint8_t *) vptr;
    ctx->vtcm_acq = vsz;
    ctx->initialized = 1;
    return AEE_SUCCESS;
}

static void lock_res(htp_ctx_t * ctx) {
    if (!ctx->vtcm_held && HAP_compute_res_acquire_cached(ctx->vtcm_rctx, 5000000u) == 0) ctx->vtcm_held = 1;
    if (!ctx->hmx_locked && HAP_compute_res_hmx_lock(ctx->vtcm_rctx) == 0) ctx->hmx_locked = 1;
}
static void unlock_res(htp_ctx_t * ctx) {
    if (ctx->hmx_locked) { HAP_compute_res_hmx_unlock(ctx->vtcm_rctx); ctx->hmx_locked = 0; }
    if (ctx->vtcm_held) { HAP_compute_res_release_cached(ctx->vtcm_rctx); ctx->vtcm_held = 0; }
}

AEEResult qi21_htp_open(const char * uri, remote_handle64 * handle) {
    (void) uri;
    htp_ctx_t * ctx = (htp_ctx_t *) calloc(1, sizeof(*ctx));
    if (!ctx) return AEE_ENOMEMORY;
    qurt_sysenv_max_hthreads_t hwt;
    qurt_sysenv_get_max_hw_threads(&hwt);
    ctx->n_threads = hwt.max_hthreads;
    ctx->n_hvx = (qurt_hvx_get_units() >> 8) & 0xFF;
    if (ctx->n_hvx > MAX_WORKERS) ctx->n_hvx = MAX_WORKERS;
    *handle = (remote_handle64) ctx;
    return AEE_SUCCESS;
}

AEEResult qi21_htp_close(remote_handle64 handle) {
    htp_ctx_t * ctx = (htp_ctx_t *) handle;
    if (!ctx) return AEE_EBADPARM;
    stop_workers(ctx);
    unlock_res(ctx);
    if (ctx->vtcm_rctx) { HAP_compute_res_release(ctx->vtcm_rctx); }
    free(ctx);
    return AEE_SUCCESS;
}

AEEResult qi21_htp_init(remote_handle64 handle, uint32_t * arch_ver, uint32_t * n_threads, uint32_t * n_hvx, uint64_t * vtcm_bytes) {
    htp_ctx_t * ctx = (htp_ctx_t *) handle;
    if (!ctx) return AEE_EBADPARM;
    if (ctx->n_hvx == 0) return AEE_EUNSUPPORTED;
    int err = ensure_init(ctx);
    if (err != AEE_SUCCESS) return err;
    if (ctx->vtcm_acq < 4 * 1024 * 1024) return AEE_EUNSUPPORTED;
    start_workers(ctx);
    if (!ctx->hmx_spawned) {
        stop_workers(ctx);
        return AEE_EUNSUPPORTED;
    }
    *arch_ver = (uint32_t) __HEXAGON_ARCH__;
    *n_threads = ctx->n_threads;
    *n_hvx = ctx->n_hvx;
    *vtcm_bytes = ctx->vtcm_acq;
    return AEE_SUCCESS;
}

// -----------------------------------------------------------------------------
// Operator implementations using 8 MB VTCM
// VTCM layout for W4 Linear (Mb <= 512, Nb <= 1024, Kc = 512 -> 5.14 MB!):
//   C_vtcm [Mb, Nb]:           1.0 MB
//   A_row  [Mb, Kc]:           0.5 MB
//   A_tile [2][Mb, Kc]:        1.0 MB (double-buffered)
//   Wq_db  [2][Kc/32, Nb*16]:  0.512 MB (2 * 256KB)
//   Wsm_db [2][Kc/32, Nb*4]:   0.128 MB (2 * 64KB)
//   Wf_db  [2][Nb/32, Kc/32]:  2.0 MB (2 * 1.0MB)
//   scales/eye:                0.016 MB
//   TOTAL = 5.156 MB (leaves 2.84 MB spare inside 8.00 MB VTCM!)
// -----------------------------------------------------------------------------
static void w4_linear_htp(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_ddr, __fp16 * Y_ddr,
    const uint8_t * wq_ddr, const uint16_t * wsm_ddr,
    uint32_t M, uint32_t N, uint32_t K, uint32_t nw, int flush_out)
{
    const uint32_t MB = (ctx->vtcm_acq >= 7500000u && M >= 1024) ? 1024 : ((M >= 512) ? 512 : ((M + 31) & ~31u));
    const uint32_t NB = (N >= 1024) ? 1024 : N;
    const uint32_t KC = (K >= 512) ? 512 : K;
    const uint32_t kc_t = KC / 32;
    const uint32_t n_m = (M + MB - 1) / MB;
    const uint32_t n_n = N / NB;
    const uint32_t n_k = K / KC;
    const uint32_t a_row_mb = (MB > 512) ? 512 : MB;

    uint8_t * ptr = ctx->vtcm_base;
    size_t c_bytes = (size_t) MB * NB * 2;
    size_t a_row_bytes = (size_t) a_row_mb * KC * 2;
    size_t a_tile_bytes = (size_t) MB * KC * 2;
    size_t wq_bytes = (size_t) kc_t * NB * 16;
    size_t wsm_bytes = (size_t) kc_t * NB * 4;
    size_t wf_bytes = (size_t) (NB / 32) * kc_t * HMX_TILE_BYTES;

    __fp16 * C_vtcm = (__fp16 *) ptr; ptr += c_bytes;
    __fp16 * A_row  = (__fp16 *) ptr; ptr += a_row_bytes;
    __fp16 * A_tile[2];
    A_tile[0] = (__fp16 *) ptr; ptr += a_tile_bytes;
    A_tile[1] = (__fp16 *) ptr; ptr += a_tile_bytes;
    uint8_t * Wq[2];
    Wq[0] = ptr; ptr += wq_bytes;
    Wq[1] = ptr; ptr += wq_bytes;
    uint16_t * Wsm[2];
    Wsm[0] = (uint16_t *) ptr; ptr += wsm_bytes;
    Wsm[1] = (uint16_t *) ptr; ptr += wsm_bytes;
    __fp16 * Wf[2];
    Wf[0] = (__fp16 *) ptr; ptr += wf_bytes;
    Wf[1] = (__fp16 *) ptr; ptr += wf_bytes;
    uint8_t * scales = ptr; ptr += 2048; // 2KB-align eye!
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t nb_t = NB / 32;
    const uint32_t wq_row_bytes = NB * 16;
    const uint32_t wsm_row_bytes = NB * 4;
    const uint32_t wq_src_stride = N * 16;
    const uint32_t wsm_src_stride = N * 4;
    const uint32_t total_steps = n_m * n_n * n_k;

    dma_q_reset(dq);
    volatile dma_desc_t * dw = NULL;
    int hmx_pending = 0;
    uint32_t pm_off = 0, prows = 0, pn_idx = 0, pk_idx = 0;

    // Prefetch step 0 Wq/Wsm
    dw = dma_push_2d(dq, Wq[0], wq_ddr, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
    dw = dma_push_2d(dq, Wsm[0], wsm_ddr, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);

    for (uint32_t idx = 0; idx < total_steps; idx++) {
        uint32_t m_idx = idx / (n_n * n_k);
        uint32_t rem = idx % (n_n * n_k);
        uint32_t n_idx = rem / n_k;
        uint32_t k_idx = rem % n_k;
        uint32_t m_off = m_idx * MB;
        uint32_t rows = (m_off + MB <= M) ? MB : (M - m_off);
        uint32_t rows_pad = (rows + 31) & ~31u;
        uint32_t mt = rows_pad / 32;
        uint32_t cur = idx & 1;
        uint32_t nxt = cur ^ 1;

        uint64_t ts = now_ticks();
        // Pack A[rows, KC] -> A_tile[cur] (overlaps with HMX running on A_tile[prev] & Wf[prev]!)
        for (uint32_t sub = 0; sub < rows; sub += a_row_mb) {
            uint32_t sr = (sub + a_row_mb <= rows) ? a_row_mb : (rows - sub);
            uint32_t sr_pad = (sr + 31) & ~31u;
            volatile dma_desc_t * da = dma_push_2d(dq, A_row, X_ddr + (size_t) (m_off + sub) * K + k_idx * KC, KC * 2, K * 2, KC * 2, sr);
            dma_wait(da);
            uint64_t tp = now_ticks(); g_lin_dma_t += tp - ts;
            if (sr < sr_pad) memset(A_row + (size_t) sr * KC, 0, (size_t) (sr_pad - sr) * KC * 2);
            g_pool.kind = JOB_PACK_ACT;
            g_pool.a = A_row; g_pool.out = A_tile[cur] + (size_t) (sub / 32) * kc_t * HMX_TILE_ELMS;
            g_pool.u0 = sr_pad; g_pool.u1 = KC; g_pool.u2 = KC;
            dispatch_pool(nw);
            ts = now_ticks(); g_lin_pack_t += ts - tp;
        }

        dma_wait(dw); dw = NULL;
        uint64_t td0 = now_ticks(); g_lin_dma_t += td0 - ts;

        // Prefetch Wq/Wsm[nxt] BEFORE dequant+HMX
        if (idx + 1 < total_steps) {
            uint32_t nrem = (idx + 1) % (n_n * n_k);
            uint32_t nn = nrem / n_k;
            uint32_t nk = nrem % n_k;
            const uint8_t * wqn = wq_ddr + ((size_t) nk * kc_t * N + nn * NB) * 16;
            const uint16_t * wsmn = wsm_ddr + ((size_t) nk * kc_t * N + nn * NB) * 2;
            dw = dma_push_2d(dq, Wq[nxt], wqn, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
            dw = dma_push_2d(dq, Wsm[nxt], wsmn, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        }

        // Dequant Wq[cur] -> Wf[cur] IN PARALLEL with HMX computing prev step!
        g_pool.kind = JOB_DEQUANT_QI21;
        g_pool.a = Wq[cur]; g_pool.b = Wsm[cur]; g_pool.out = Wf[cur];
        g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
        dispatch_pool(nw);
        uint64_t th0 = now_ticks(); g_lin_deq_t += th0 - td0;

        // Now wait for HMX prev step before touching C_vtcm / launching cur step
        if (hmx_pending) {
            hmx_wait();
            hmx_pending = 0;
            uint64_t tu0 = now_ticks(); g_lin_hmx_t += tu0 - th0;
            if (pk_idx == n_k - 1) {
                g_pool.kind = JOB_UNPACK_OUT;
                g_pool.a = C_vtcm; g_pool.out = Y_ddr + (size_t) pm_off * N + pn_idx * NB;
                g_pool.u0 = prows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
                dispatch_pool(nw);
                g_lin_unp_t += now_ticks() - tu0;
            }
        }

        // Async launch HMX cur step!
        hmx_submit(C_vtcm, A_tile[cur], Wf[cur], scales, eye, mt, nb_t, kc_t, k_idx > 0);
        hmx_pending = 1; pm_off = m_off; prows = rows; pn_idx = n_idx; pk_idx = k_idx;
    }
    if (hmx_pending) {
        uint64_t th0 = now_ticks();
        hmx_wait();
        uint64_t tu0 = now_ticks(); g_lin_hmx_t += tu0 - th0;
        g_pool.kind = JOB_UNPACK_OUT;
        g_pool.a = C_vtcm; g_pool.out = Y_ddr + (size_t) pm_off * N + pn_idx * NB;
        g_pool.u0 = prows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
        dispatch_pool(nw);
        g_lin_unp_t += now_ticks() - tu0;
    }
    dma_drain(dq);
    if (flush_out) hex_l2flush(Y_ddr, (size_t) M * N * 2);
}

// Fused gate_up + SwiGLU with FULL double-buffered C_gate[2]/C_up[2] + A_tile[2] + W[2] (7.82 MB <= 8.00 MB!)
// SwiGLU unpack of tile (n_idx-1) runs 100% IN PARALLEL with HMX computing tile (n_idx)!
static void w4_gate_up_swiglu_htp(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_ddr, __fp16 * Act_ddr,
    const uint8_t * wq_ddr, const uint16_t * wsm_ddr,
    uint32_t M, uint32_t MLP, uint32_t K, uint32_t nw)
{
    const uint32_t MB = (ctx->vtcm_acq >= 7800000u && M >= 1024) ? 1024 : ((M >= 512) ? 512 : ((M + 31) & ~31u));
    const uint32_t NB = 512;
    const uint32_t KC = 512;
    const uint32_t kc_t = KC / 32;
    const uint32_t nb_t = NB / 32;
    const uint32_t n_m = (M + MB - 1) / MB;
    const uint32_t n_n = MLP / NB;
    const uint32_t n_k = K / KC;
    const uint32_t N_full = MLP * 2;
    const uint32_t a_row_mb = (MB > 512) ? 512 : MB;

    uint8_t * ptr = ctx->vtcm_base;
    size_t c_bytes = (size_t) MB * NB * 2;
    size_t a_row_bytes = (size_t) a_row_mb * KC * 2;
    size_t a_tile_bytes = (size_t) MB * KC * 2;
    size_t wq_bytes = (size_t) kc_t * NB * 16;
    size_t wsm_bytes = (size_t) kc_t * NB * 4;
    size_t wf_bytes = (size_t) nb_t * kc_t * HMX_TILE_BYTES;

    __fp16 * C_gate[2]; C_gate[0] = (__fp16 *) ptr; ptr += c_bytes; C_gate[1] = (__fp16 *) ptr; ptr += c_bytes;
    __fp16 * C_up[2];   C_up[0]   = (__fp16 *) ptr; ptr += c_bytes; C_up[1]   = (__fp16 *) ptr; ptr += c_bytes;
    __fp16 * A_row  = (__fp16 *) ptr; ptr += a_row_bytes;
    __fp16 * A_tile[2]; A_tile[0] = (__fp16 *) ptr; ptr += a_tile_bytes; A_tile[1] = (__fp16 *) ptr; ptr += a_tile_bytes;
    uint8_t * Wq[2];    Wq[0] = ptr; ptr += wq_bytes; Wq[1] = ptr; ptr += wq_bytes;
    uint16_t * Wsm[2];  Wsm[0] = (uint16_t *) ptr; ptr += wsm_bytes; Wsm[1] = (uint16_t *) ptr; ptr += wsm_bytes;
    __fp16 * Wf[2];     Wf[0] = (__fp16 *) ptr; ptr += wf_bytes; Wf[1] = (__fp16 *) ptr; ptr += wf_bytes;
    uint8_t * scales = ptr; ptr += 2048;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t wq_row_bytes = NB * 16;
    const uint32_t wsm_row_bytes = NB * 4;
    const uint32_t wq_src_stride = N_full * 16;
    const uint32_t wsm_src_stride = N_full * 4;
    const uint32_t total_steps = n_m * n_n * n_k * 2;

    #define GU_DECODE(IDX, MI, NI, KI, ISUP) \
        uint32_t _t0 = (IDX); \
        uint32_t (ISUP) = _t0 & 1u; _t0 >>= 1; \
        uint32_t (KI) = _t0 % n_k; _t0 /= n_k; \
        uint32_t (NI) = _t0 % n_n; \
        uint32_t (MI) = _t0 / n_n;

    dma_q_reset(dq);
    volatile dma_desc_t * dw = dma_push_2d(dq, Wq[0], wq_ddr, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
    dw = dma_push_2d(dq, Wsm[0], wsm_ddr, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);

    int hmx_pending = 0;
    int swiglu_pending = 0;
    uint32_t sw_slot = 0, sw_m_off = 0, sw_rows = 0, sw_n_idx = 0;
    uint32_t pm_off = 0, prows = 0, pn_idx = 0, pk_idx = 0, pis_up = 0, pc_slot = 0;
    uint32_t loaded_a_key = 0xFFFFFFFFu;
    uint32_t a_slot = 0;

    for (uint32_t idx = 0; idx < total_steps; idx++) {
        GU_DECODE(idx, m_idx, n_idx, k_idx, is_up);
        uint32_t m_off = m_idx * MB;
        uint32_t rows = (m_off + MB <= M) ? MB : (M - m_off);
        uint32_t rows_pad = (rows + 31) & ~31u;
        uint32_t mt = rows_pad / 32;
        uint32_t cur = idx & 1u;
        uint32_t nxt = cur ^ 1u;
        uint32_t c_slot = (m_idx * n_n + n_idx) & 1u;

        uint32_t a_key = (m_idx << 16) | k_idx;
        if (a_key != loaded_a_key) {
            a_slot ^= 1u;
            for (uint32_t sub = 0; sub < rows; sub += a_row_mb) {
                uint32_t sr = (sub + a_row_mb <= rows) ? a_row_mb : (rows - sub);
                uint32_t sr_pad = (sr + 31) & ~31u;
                volatile dma_desc_t * da = dma_push_2d(dq, A_row, X_ddr + (size_t) (m_off + sub) * K + k_idx * KC, KC * 2, K * 2, KC * 2, sr);
                dma_wait(da);
                if (sr < sr_pad) memset(A_row + (size_t) sr * KC, 0, (size_t) (sr_pad - sr) * KC * 2);
                g_pool.kind = JOB_PACK_ACT;
                g_pool.a = A_row; g_pool.out = A_tile[a_slot] + (size_t) (sub / 32) * kc_t * HMX_TILE_ELMS;
                g_pool.u0 = sr_pad; g_pool.u1 = KC; g_pool.u2 = KC;
                dispatch_pool(nw);
            }
            loaded_a_key = a_key;
        }

        dma_wait(dw); dw = NULL;

        if (idx + 1 < total_steps) {
            GU_DECODE(idx + 1, nm, nn, nk, nup);
            uint32_t ncol = nn * NB + (nup ? MLP : 0);
            dw = dma_push_2d(dq, Wq[nxt], wq_ddr + ((size_t) nk * kc_t * N_full + ncol) * 16, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
            dw = dma_push_2d(dq, Wsm[nxt], wsm_ddr + ((size_t) nk * kc_t * N_full + ncol) * 2, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        }

        g_pool.kind = JOB_DEQUANT_QI21;
        g_pool.a = Wq[cur]; g_pool.b = Wsm[cur]; g_pool.out = Wf[cur];
        g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
        dispatch_pool(nw);

        if (hmx_pending) {
            hmx_wait();
            hmx_pending = 0;
            if (pis_up && pk_idx == n_k - 1) {
                swiglu_pending = 1;
                sw_slot = pc_slot; sw_m_off = pm_off; sw_rows = prows; sw_n_idx = pn_idx;
            }
        }

        hmx_submit(is_up ? C_up[c_slot] : C_gate[c_slot], A_tile[a_slot], Wf[cur], scales, eye, mt, nb_t, kc_t, k_idx > 0);
        hmx_pending = 1; pm_off = m_off; prows = rows; pn_idx = n_idx; pk_idx = k_idx; pis_up = is_up; pc_slot = c_slot;

        if (swiglu_pending) {
            swiglu_pending = 0;
            g_pool.kind = JOB_UNPACK_SWIGLU;
            g_pool.a = C_gate[sw_slot]; g_pool.b = C_up[sw_slot];
            g_pool.out = Act_ddr + (size_t) sw_m_off * MLP + sw_n_idx * NB;
            g_pool.u0 = sw_rows; g_pool.u1 = NB; g_pool.u2 = MLP;
            dispatch_pool(nw);
        }
    }
    if (hmx_pending) {
        hmx_wait();
        g_pool.kind = JOB_UNPACK_SWIGLU;
        g_pool.a = C_gate[pc_slot]; g_pool.b = C_up[pc_slot];
        g_pool.out = Act_ddr + (size_t) pm_off * MLP + pn_idx * NB;
        g_pool.u0 = prows; g_pool.u1 = NB; g_pool.u2 = MLP;
        dispatch_pool(nw);
    }
    #undef GU_DECODE
    dma_drain(dq);
    hex_l2flush(Act_ddr, (size_t) M * MLP * 2);
}

// FP16 LoRA branch: Y += (X @ LA^T) @ LB^T   (LA: [R, K], LB: [N, R], R=32)
// Add optional fused LoRA branch directly into w4_linear_htp!
// First: compute tmp_tiles[M/32, R/32, 1024] = X[M, K] @ LA[R, K]^T (only 256 KB for M=4096, R=32!)
static void lora_stage1_htp(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_ddr, const __fp16 * LA_ddr, __fp16 * tmp_tiles_ddr,
    uint32_t M, uint32_t K, uint32_t R, uint32_t nw)
{
    if (R == 0 || (R % 32) != 0) return;
    const uint32_t MB = (M >= 1024) ? 1024 : ((M >= 512) ? 512 : ((M + 31) & ~31u));
    const uint32_t KC = 512;
    const uint32_t n_m = (M + MB - 1) / MB;
    const uint32_t n_k = K / KC;
    const uint32_t rt = R / 32;
    const uint32_t kt = KC / 32;
    const uint32_t a_row_mb = (MB > 512) ? 512 : MB;

    uint8_t * ptr = ctx->vtcm_base;
    __fp16 * A_row  = (__fp16 *) ptr; ptr += (size_t) a_row_mb * KC * 2;
    __fp16 * A_tile = (__fp16 *) ptr; ptr += (size_t) MB * KC * 2;
    __fp16 * W_row  = (__fp16 *) ptr; ptr += (size_t) R * KC * 2;
    __fp16 * W_tile = (__fp16 *) ptr; ptr += (size_t) R * KC * 2;
    __fp16 * C_vtcm = (__fp16 *) ptr; ptr += (size_t) MB * R * 2;
    uint8_t * scales = ptr; ptr += 2048; // 2KB-align eye!
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);
    dma_q_reset(dq);
    for (uint32_t m_idx = 0; m_idx < n_m; m_idx++) {
        uint32_t m_off = m_idx * MB;
        uint32_t rows = (m_off + MB <= M) ? MB : (M - m_off);
        uint32_t rows_pad = (rows + 31) & ~31u;
        uint32_t mt = rows_pad / 32;
        for (uint32_t k_idx = 0; k_idx < n_k; k_idx++) {
            volatile dma_desc_t * dw = dma_push_2d(dq, W_row, LA_ddr + k_idx * KC, KC * 2, K * 2, KC * 2, R);
            for (uint32_t sub = 0; sub < rows; sub += a_row_mb) {
                uint32_t sr = (sub + a_row_mb <= rows) ? a_row_mb : (rows - sub);
                uint32_t sr_pad = (sr + 31) & ~31u;
                volatile dma_desc_t * da = dma_push_2d(dq, A_row, X_ddr + (size_t) (m_off + sub) * K + k_idx * KC, KC * 2, K * 2, KC * 2, sr);
                dma_wait(da);
                if (sr < sr_pad) memset(A_row + (size_t) sr * KC, 0, (size_t) (sr_pad - sr) * KC * 2);
                g_pool.kind = JOB_PACK_ACT;
                g_pool.a = A_row; g_pool.out = A_tile + (size_t) (sub / 32) * kt * HMX_TILE_ELMS;
                g_pool.u0 = sr_pad; g_pool.u1 = KC; g_pool.u2 = KC;
                dispatch_pool(nw);
            }
            dma_wait(dw);
            g_pool.kind = JOB_PACK_WT;
            g_pool.a = W_row; g_pool.out = W_tile;
            g_pool.u0 = R; g_pool.u1 = KC; g_pool.u2 = KC;
            dispatch_pool(nw);
            hmx_sync_call(C_vtcm, A_tile, W_tile, scales, eye, mt, rt, kt, k_idx > 0);
        }
        // Keep tmp in HMX tile layout via hardware V2H DMA!
        volatile dma_desc_t * dt = dma_push_1d(dq, tmp_tiles_ddr + (size_t) (m_off / 32) * rt * HMX_TILE_ELMS, C_vtcm, mt * rt * HMX_TILE_BYTES);
        dma_wait(dt);
    }
    dma_drain(dq);
}

static void w4_linear_htp_lora(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_ddr, __fp16 * Y_ddr,
    const uint8_t * wq_ddr, const uint16_t * wsm_ddr,
    const __fp16 * tmp_tiles_ddr, const __fp16 * LB_ddr, uint32_t R,
    uint32_t M, uint32_t N, uint32_t K, uint32_t nw, int flush_out)
{
    const uint32_t MB = (ctx->vtcm_acq >= 7500000u && M >= 1024) ? 1024 : ((M >= 512) ? 512 : ((M + 31) & ~31u));
    const uint32_t NB = (N >= 1024) ? 1024 : N;
    const uint32_t KC = (K >= 512) ? 512 : K;
    const uint32_t kc_t = KC / 32;
    const uint32_t n_m = (M + MB - 1) / MB;
    const uint32_t n_n = N / NB;
    const uint32_t n_k = K / KC;
    const uint32_t a_row_mb = (MB > 512) ? 512 : MB;
    const uint32_t rt = R / 32;

    uint8_t * ptr = ctx->vtcm_base;
    size_t c_bytes = (size_t) MB * NB * 2;
    size_t a_row_bytes = (size_t) a_row_mb * KC * 2;
    size_t a_tile_bytes = (size_t) MB * KC * 2;
    size_t wq_bytes = (size_t) kc_t * NB * 16;
    size_t wsm_bytes = (size_t) kc_t * NB * 4;
    size_t wf_bytes = (size_t) (NB / 32) * kc_t * HMX_TILE_BYTES;

    __fp16 * C_vtcm = (__fp16 *) ptr; ptr += c_bytes;
    __fp16 * A_row  = (__fp16 *) ptr; ptr += a_row_bytes;
    __fp16 * A_tile[2]; A_tile[0] = (__fp16 *) ptr; ptr += a_tile_bytes; A_tile[1] = (__fp16 *) ptr; ptr += a_tile_bytes;
    uint8_t * Wq[2];    Wq[0] = ptr; ptr += wq_bytes; Wq[1] = ptr; ptr += wq_bytes;
    uint16_t * Wsm[2];  Wsm[0] = (uint16_t *) ptr; ptr += wsm_bytes; Wsm[1] = (uint16_t *) ptr; ptr += wsm_bytes;
    __fp16 * Wf[2];     Wf[0] = (__fp16 *) ptr; ptr += wf_bytes; Wf[1] = (__fp16 *) ptr; ptr += wf_bytes;
    uint8_t * scales = ptr; ptr += 2048; // keep HMX tiles 2KB-aligned!
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;
    // Extra tiny slots for fused LoRA B (64KB + 64KB + 64KB = 192 KB; total = 7.39 MB <= 8.00 MB!)
    __fp16 * L_t = (__fp16 *) ptr; ptr += (size_t) MB * R * 2;
    __fp16 * L_r = (__fp16 *) ptr; ptr += (size_t) NB * R * 2;
    __fp16 * L_w = (__fp16 *) ptr; ptr += (size_t) NB * R * 2;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t nb_t = NB / 32;
    const uint32_t wq_row_bytes = NB * 16;
    const uint32_t wsm_row_bytes = NB * 4;
    const uint32_t wq_src_stride = N * 16;
    const uint32_t wsm_src_stride = N * 4;
    const uint32_t total_steps = n_m * n_n * n_k;

    dma_q_reset(dq);
    volatile dma_desc_t * dw = dma_push_2d(dq, Wq[0], wq_ddr, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
    dw = dma_push_2d(dq, Wsm[0], wsm_ddr, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);

    int hmx_pending = 0;
    uint32_t pm_off = 0, prows = 0, pmt = 0, pn_idx = 0, pk_idx = 0;

    for (uint32_t idx = 0; idx < total_steps; idx++) {
        uint32_t m_idx = idx / (n_n * n_k);
        uint32_t rem = idx % (n_n * n_k);
        uint32_t n_idx = rem / n_k;
        uint32_t k_idx = rem % n_k;
        uint32_t m_off = m_idx * MB;
        uint32_t rows = (m_off + MB <= M) ? MB : (M - m_off);
        uint32_t rows_pad = (rows + 31) & ~31u;
        uint32_t mt = rows_pad / 32;
        uint32_t cur = idx & 1;
        uint32_t nxt = cur ^ 1;

        uint64_t ts = now_ticks();
        for (uint32_t sub = 0; sub < rows; sub += a_row_mb) {
            uint32_t sr = (sub + a_row_mb <= rows) ? a_row_mb : (rows - sub);
            uint32_t sr_pad = (sr + 31) & ~31u;
            volatile dma_desc_t * da = dma_push_2d(dq, A_row, X_ddr + (size_t) (m_off + sub) * K + k_idx * KC, KC * 2, K * 2, KC * 2, sr);
            dma_wait(da);
            uint64_t tp = now_ticks(); g_lin_dma_t += tp - ts;
            if (sr < sr_pad) memset(A_row + (size_t) sr * KC, 0, (size_t) (sr_pad - sr) * KC * 2);
            g_pool.kind = JOB_PACK_ACT;
            g_pool.a = A_row; g_pool.out = A_tile[cur] + (size_t) (sub / 32) * kc_t * HMX_TILE_ELMS;
            g_pool.u0 = sr_pad; g_pool.u1 = KC; g_pool.u2 = KC;
            dispatch_pool(nw);
            ts = now_ticks(); g_lin_pack_t += ts - tp;
        }
        dma_wait(dw); dw = NULL;
        uint64_t td0 = now_ticks(); g_lin_dma_t += td0 - ts;

        if (idx + 1 < total_steps) {
            uint32_t nrem = (idx + 1) % (n_n * n_k);
            uint32_t nn = nrem / n_k;
            uint32_t nk = nrem % n_k;
            dw = dma_push_2d(dq, Wq[nxt], wq_ddr + ((size_t) nk * kc_t * N + nn * NB) * 16, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
            dw = dma_push_2d(dq, Wsm[nxt], wsm_ddr + ((size_t) nk * kc_t * N + nn * NB) * 2, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        }

        // Prefetch LoRA T/LB if this is the final k_idx (runs during dequant + prev HMX!)
        volatile dma_desc_t * dlo = NULL;
        if (R > 0 && hmx_pending && pk_idx == n_k - 1) {
            dlo = dma_push_1d(dq, L_t, tmp_tiles_ddr + (size_t) (pm_off / 32) * rt * HMX_TILE_ELMS, pmt * rt * HMX_TILE_BYTES);
            dlo = dma_push_1d(dq, L_r, LB_ddr + (size_t) pn_idx * NB * R, NB * R * 2);
        }

        g_pool.kind = JOB_DEQUANT_QI21;
        g_pool.a = Wq[cur]; g_pool.b = Wsm[cur]; g_pool.out = Wf[cur];
        g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
        dispatch_pool(nw);
        uint64_t th0 = now_ticks(); g_lin_deq_t += th0 - td0;

        if (hmx_pending) {
            hmx_wait();
            hmx_pending = 0;
            uint64_t tu0 = now_ticks(); g_lin_hmx_t += tu0 - th0;
            if (pk_idx == n_k - 1) {
                if (R > 0) {
                    dma_wait(dlo);
                    g_pool.kind = JOB_PACK_WT;
                    g_pool.a = L_r; g_pool.out = L_w;
                    g_pool.u0 = NB; g_pool.u1 = R; g_pool.u2 = R;
                    dispatch_pool(nw);
                    hmx_sync_call(C_vtcm, L_t, L_w, scales, eye, pmt, nb_t, rt, 1); // fuse LoRA right into C_vtcm!
                }
                g_pool.kind = JOB_UNPACK_OUT;
                g_pool.a = C_vtcm; g_pool.out = Y_ddr + (size_t) pm_off * N + pn_idx * NB;
                g_pool.u0 = prows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
                dispatch_pool(nw);
                g_lin_unp_t += now_ticks() - tu0;
            }
        }
        hmx_submit(C_vtcm, A_tile[cur], Wf[cur], scales, eye, mt, nb_t, kc_t, k_idx > 0);
        hmx_pending = 1; pm_off = m_off; prows = rows; pmt = mt; pn_idx = n_idx; pk_idx = k_idx;
    }
    if (hmx_pending) {
        hmx_wait();
        if (R > 0) {
            volatile dma_desc_t * dlo = dma_push_1d(dq, L_t, tmp_tiles_ddr + (size_t) (pm_off / 32) * rt * HMX_TILE_ELMS, pmt * rt * HMX_TILE_BYTES);
            dlo = dma_push_1d(dq, L_r, LB_ddr + (size_t) pn_idx * NB * R, NB * R * 2);
            dma_wait(dlo);
            g_pool.kind = JOB_PACK_WT;
            g_pool.a = L_r; g_pool.out = L_w;
            g_pool.u0 = NB; g_pool.u1 = R; g_pool.u2 = R;
            dispatch_pool(nw);
            hmx_sync_call(C_vtcm, L_t, L_w, scales, eye, pmt, nb_t, rt, 1);
        }
        g_pool.kind = JOB_UNPACK_OUT;
        g_pool.a = C_vtcm; g_pool.out = Y_ddr + (size_t) pm_off * N + pn_idx * NB;
        g_pool.u0 = prows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
        dispatch_pool(nw);
    }
    dma_drain(dq);
    if (flush_out) hex_l2flush(Y_ddr, (size_t) M * N * 2);
}

// Weight-stationary W4 linear reading pre-packed X_tiled [K/512, M_pad/32, 16, 1024]
// with optional fused LoRA B. Every weight tile is DMA'd & dequantized EXACTLY (M_pad/MB_OUT)x
// (1x for M<=4096, NB=512; 2x for M=4096, NB=1024).
static void lora_stage1_htp_tiled(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_tiled, const __fp16 * LA_ddr, __fp16 * tmp_tiles_ddr,
    uint32_t M_pad, uint32_t K, uint32_t R, uint32_t nw)
{
    if (R == 0 || (R % 32) != 0) return;
    const uint32_t KC = 512u;
    const uint32_t MB = (M_pad >= 1024u) ? 1024u : 512u;
    const uint32_t n_m = (M_pad + MB - 1u) / MB;
    const uint32_t n_k = K / KC;
    const uint32_t rt = R / 32u, kt = KC / 32u;
    const size_t k_slice_elms = (size_t) M_pad * KC;

    uint8_t * ptr = ctx->vtcm_base;
    __fp16 * A_tile = (__fp16 *) ptr; ptr += (size_t) MB * KC * 2u;
    __fp16 * W_row  = (__fp16 *) ptr; ptr += (size_t) R * KC * 2u;
    __fp16 * W_tile = (__fp16 *) ptr; ptr += (size_t) R * KC * 2u;
    __fp16 * C_vtcm = (__fp16 *) ptr; ptr += (size_t) MB * R * 2u;
    uint8_t * scales = ptr; ptr += 2048u;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);
    dma_q_reset(dq);
    for (uint32_t m_idx = 0; m_idx < n_m; m_idx++) {
        uint32_t m_off = m_idx * MB;
        uint32_t rows = (m_off + MB <= M_pad) ? MB : (M_pad - m_off);
        uint32_t mt = rows / 32u;
        for (uint32_t k_idx = 0; k_idx < n_k; k_idx++) {
            volatile dma_desc_t * dw = dma_push_2d(dq, W_row, LA_ddr + k_idx * KC, KC * 2u, K * 2u, KC * 2u, R);
            volatile dma_desc_t * da = dma_push_1d(dq, A_tile, X_tiled + (size_t) k_idx * k_slice_elms + (size_t) m_off * KC, (uint32_t) ((size_t) rows * KC * 2u));
            dma_wait(dw);
            g_pool.kind = JOB_PACK_WT;
            g_pool.a = W_row; g_pool.out = W_tile;
            g_pool.u0 = R; g_pool.u1 = KC; g_pool.u2 = KC;
            dispatch_pool(nw);
            dma_wait(da);
            hmx_sync_call(C_vtcm, A_tile, W_tile, scales, eye, mt, rt, kt, k_idx > 0);
        }
        volatile dma_desc_t * dt = dma_push_1d(dq, tmp_tiles_ddr + (size_t) (m_off / 32u) * rt * HMX_TILE_ELMS, C_vtcm, mt * rt * HMX_TILE_BYTES);
        dma_wait(dt);
    }
    dma_drain(dq);
}

static void w4_linear_htp_ws(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_tiled, __fp16 * Y_ddr,
    const uint8_t * wq_ddr, const uint16_t * wsm_ddr,
    const __fp16 * tmp_tiles_ddr, const __fp16 * LB_ddr, uint32_t R,
    uint32_t M, uint32_t M_pad, uint32_t N, uint32_t K,
    uint32_t mb_out_max, uint32_t nb_sel, uint32_t nw, int flush_out)
{
    const uint32_t KC = 512u;
    const uint32_t NB = nb_sel;
    const uint32_t MB_OUT = (M_pad < mb_out_max) ? M_pad : mb_out_max;
    const uint32_t MB_A = 256u; // 2 * 256 * 512 * 2 = 512 KB double-buffered!
    const uint32_t kc_t = KC / 32u, nb_t = NB / 32u, rt = R / 32u;
    const uint32_t n_m_out = (M_pad + MB_OUT - 1u) / MB_OUT;
    const uint32_t n_n = N / NB;
    const uint32_t n_k = K / KC;
    const size_t k_slice_elms = (size_t) M_pad * KC;

    uint8_t * ptr = ctx->vtcm_base;
    size_t c_bytes = (size_t) MB_OUT * NB * 2u;
    size_t a_bytes = (size_t) MB_A * KC * 2u;
    size_t wq_bytes = (size_t) kc_t * NB * 16u;
    size_t wsm_bytes = (size_t) kc_t * NB * 4u;
    size_t wf_bytes = (size_t) nb_t * kc_t * HMX_TILE_BYTES;

    __fp16 * C_all  = (__fp16 *) ptr; ptr += c_bytes;
    __fp16 * A_tile[2]; A_tile[0] = (__fp16 *) ptr; ptr += a_bytes; A_tile[1] = (__fp16 *) ptr; ptr += a_bytes;
    uint8_t * Wq[2];    Wq[0] = ptr; ptr += wq_bytes; Wq[1] = ptr; ptr += wq_bytes;
    uint16_t * Wsm[2];  Wsm[0] = (uint16_t *) ptr; ptr += wsm_bytes; Wsm[1] = (uint16_t *) ptr; ptr += wsm_bytes;
    __fp16 * Wf[2];     Wf[0] = (__fp16 *) ptr; ptr += wf_bytes; Wf[1] = (__fp16 *) ptr; ptr += wf_bytes;
    ptr = (uint8_t *) (((uintptr_t) ptr + 2047u) & ~(uintptr_t) 2047u);
    uint8_t * scales = ptr; ptr += 2048u;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;
    __fp16 * L_t = (R > 0) ? (__fp16 *) ptr : NULL; if (R > 0) ptr += (size_t) MB_OUT * R * 2u;
    __fp16 * L_r = (R > 0) ? (__fp16 *) ptr : NULL; if (R > 0) ptr += (size_t) NB * R * 2u;
    __fp16 * L_w = (R > 0) ? (__fp16 *) ptr : NULL; if (R > 0) ptr += (size_t) NB * R * 2u;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t wq_row_bytes = NB * 16u, wsm_row_bytes = NB * 4u;
    const uint32_t wq_src_stride = N * 16u, wsm_src_stride = N * 4u;
    const uint32_t total_wk = n_m_out * n_n * n_k;

    dma_q_reset(dq);
    volatile dma_desc_t * dw = dma_push_2d(dq, Wq[0], wq_ddr, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
    dw = dma_push_2d(dq, Wsm[0], wsm_ddr, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);

    for (uint32_t wk = 0; wk < total_wk; wk++) {
        uint32_t m_big = wk / (n_n * n_k);
        uint32_t rem = wk % (n_n * n_k);
        uint32_t n_idx = rem / n_k;
        uint32_t k_idx = rem % n_k;
        uint32_t m_big_off = m_big * MB_OUT;
        uint32_t out_pad = (m_big_off + MB_OUT <= M_pad) ? MB_OUT : (M_pad - m_big_off);
        uint32_t out_rows = (m_big_off < M) ? ((m_big_off + out_pad <= M) ? out_pad : (M - m_big_off)) : 0u;
        uint32_t n_sub = (out_pad + MB_A - 1u) / MB_A;
        uint32_t cur = wk & 1u, nxt = cur ^ 1u;

        const __fp16 * xk_base = X_tiled + (size_t) k_idx * k_slice_elms + (size_t) m_big_off * KC;
        uint32_t sr0 = (out_pad < MB_A) ? out_pad : MB_A;
        volatile dma_desc_t * da = dma_push_1d(dq, A_tile[0], xk_base, (uint32_t) ((size_t) sr0 * KC * 2u));

        uint64_t t0 = now_ticks();
        dma_wait(dw); dw = NULL;
        uint64_t td0 = now_ticks(); g_lin_dma_t += td0 - t0;

        if (wk + 1u < total_wk) {
            uint32_t nrem = (wk + 1u) % (n_n * n_k);
            uint32_t nn = nrem / n_k, nk = nrem % n_k;
            dw = dma_push_2d(dq, Wq[nxt], wq_ddr + ((size_t) nk * kc_t * N + nn * NB) * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
            dw = dma_push_2d(dq, Wsm[nxt], wsm_ddr + ((size_t) nk * kc_t * N + nn * NB) * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        }

        g_pool.kind = JOB_DEQUANT_QI21;
        g_pool.a = Wq[cur]; g_pool.b = Wsm[cur]; g_pool.out = Wf[cur];
        g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
        dispatch_pool(nw);
        uint64_t th0 = now_ticks(); g_lin_deq_t += th0 - td0;

        volatile dma_desc_t * dlo = NULL;
        if (R > 0 && k_idx == n_k - 1u) {
            dlo = dma_push_1d(dq, L_t, tmp_tiles_ddr + (size_t) (m_big_off / 32u) * rt * HMX_TILE_ELMS, (uint32_t) ((size_t) (out_pad / 32u) * rt * HMX_TILE_BYTES));
            dlo = dma_push_1d(dq, L_r, LB_ddr + (size_t) n_idx * NB * R, NB * R * 2u);
        }

        for (uint32_t s = 0; s < n_sub; s++) {
            uint32_t s_off = s * MB_A;
            uint32_t sr = (s_off + MB_A <= out_pad) ? MB_A : (out_pad - s_off);
            uint32_t acur = s & 1u, anxt = acur ^ 1u;
            dma_wait(da);
            __fp16 * c_sub = C_all + (size_t) s_off * NB;
            // Submit cur FIRST (waits for s-1, guaranteeing A_tile[anxt] is idle before DMA writes it!)
            hmx_submit(c_sub, A_tile[acur], Wf[cur], scales, eye, sr / 32u, nb_t, kc_t, k_idx > 0u);
            da = NULL;
            if (s + 1u < n_sub) {
                uint32_t ns_off = (s + 1u) * MB_A;
                uint32_t nsr = (ns_off + MB_A <= out_pad) ? MB_A : (out_pad - ns_off);
                da = dma_push_1d(dq, A_tile[anxt], xk_base + (size_t) ns_off * KC, (uint32_t) ((size_t) nsr * KC * 2u));
            }
        }
        hmx_wait();

        if (k_idx == n_k - 1u) {
            uint64_t tw0 = now_ticks();
            hmx_wait();
            g_lin_hmx_t += now_ticks() - tw0;
            if (R > 0) {
                dma_wait(dlo);
                g_pool.kind = JOB_PACK_WT;
                g_pool.a = L_r; g_pool.out = L_w;
                g_pool.u0 = NB; g_pool.u1 = R; g_pool.u2 = R;
                dispatch_pool(nw);
                hmx_sync_call(C_all, L_t, L_w, scales, eye, out_pad / 32u, nb_t, rt, 1);
            }
            uint64_t tu0 = now_ticks();
            g_pool.kind = JOB_UNPACK_OUT;
            g_pool.a = C_all; g_pool.out = Y_ddr + (size_t) m_big_off * N + n_idx * NB;
            g_pool.u0 = out_rows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
            dispatch_pool(nw);
            g_lin_unp_t += now_ticks() - tu0;
        }
    }
    hmx_wait();
    dma_drain(dq);
    if (flush_out) hex_l2flush(Y_ddr, (size_t) M * N * 2u);
}

// Weight-stationary fused gate_up + in-place tiled SwiGLU!
// Reads pre-packed X_tiled [K/512, M_pad/32, 16, 1024], writes Act_tiled [MLP/512, M_pad/32, 16, 1024]
// via pure 1D DMA (ZERO vdeal, ZERO vshuff, ZERO pack_act in mlp_out!).
static void w4_gate_up_swiglu_htp_ws(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_tiled, __fp16 * Act_tiled,
    const uint8_t * wq_ddr, const uint16_t * wsm_ddr,
    uint32_t M_pad, uint32_t MLP, uint32_t K, uint32_t nw)
{
    const uint32_t KC = 512u, NB = 512u;
    const uint32_t MB_OUT = (M_pad >= 2048u) ? 2048u : M_pad;
    const uint32_t MB_A = 512u;
    const uint32_t kc_t = KC / 32u, nb_t = NB / 32u;
    const uint32_t n_m_out = (M_pad + MB_OUT - 1u) / MB_OUT;
    const uint32_t n_n = MLP / NB;
    const uint32_t n_k = K / KC;
    const uint32_t N_full = MLP * 2u;
    const size_t k_slice_elms = (size_t) M_pad * KC;
    const size_t n_slice_elms = (size_t) M_pad * NB;

    uint8_t * ptr = ctx->vtcm_base;
    size_t c_bytes = (size_t) MB_OUT * NB * 2u;
    size_t a_bytes = (size_t) MB_A * KC * 2u;
    size_t wq_bytes = (size_t) kc_t * NB * 16u;
    size_t wsm_bytes = (size_t) kc_t * NB * 4u;
    size_t wf_bytes = (size_t) nb_t * kc_t * HMX_TILE_BYTES;

    __fp16 * C_gate = (__fp16 *) ptr; ptr += c_bytes;
    __fp16 * C_up   = (__fp16 *) ptr; ptr += c_bytes;
    __fp16 * A_tile[2]; A_tile[0] = (__fp16 *) ptr; ptr += a_bytes; A_tile[1] = (__fp16 *) ptr; ptr += a_bytes;
    uint8_t * Wq[2];    Wq[0] = ptr; ptr += wq_bytes; Wq[1] = ptr; ptr += wq_bytes;
    uint16_t * Wsm[2];  Wsm[0] = (uint16_t *) ptr; ptr += wsm_bytes; Wsm[1] = (uint16_t *) ptr; ptr += wsm_bytes;
    __fp16 * Wf[2];     Wf[0] = (__fp16 *) ptr; ptr += wf_bytes; Wf[1] = (__fp16 *) ptr; ptr += wf_bytes;
    ptr = (uint8_t *) (((uintptr_t) ptr + 2047u) & ~(uintptr_t) 2047u);
    uint8_t * scales = ptr; ptr += 2048u;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t wq_row_bytes = NB * 16u, wsm_row_bytes = NB * 4u;
    const uint32_t wq_src_stride = N_full * 16u, wsm_src_stride = N_full * 4u;
    const uint32_t total_steps = n_m_out * n_n * n_k * 2u;

    #define GUW_DECODE(IDX, MI, NI, KI, ISUP) \
        uint32_t _t0 = (IDX); \
        uint32_t (ISUP) = _t0 & 1u; _t0 >>= 1; \
        uint32_t (KI) = _t0 % n_k; _t0 /= n_k; \
        uint32_t (NI) = _t0 % n_n; \
        uint32_t (MI) = _t0 / n_n;

    dma_q_reset(dq);
    volatile dma_desc_t * dw = dma_push_2d(dq, Wq[0], wq_ddr, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
    dw = dma_push_2d(dq, Wsm[0], wsm_ddr, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);

    for (uint32_t idx = 0; idx < total_steps; idx++) {
        GUW_DECODE(idx, m_big, n_idx, k_idx, is_up);
        uint32_t m_big_off = m_big * MB_OUT;
        uint32_t out_pad = (m_big_off + MB_OUT <= M_pad) ? MB_OUT : (M_pad - m_big_off);
        uint32_t n_sub = (out_pad + MB_A - 1u) / MB_A;
        uint32_t cur = idx & 1u, nxt = cur ^ 1u;

        const __fp16 * xk_base = X_tiled + (size_t) k_idx * k_slice_elms + (size_t) m_big_off * KC;
        uint32_t sr0 = (out_pad < MB_A) ? out_pad : MB_A;
        volatile dma_desc_t * da = dma_push_1d(dq, A_tile[0], xk_base, (uint32_t) ((size_t) sr0 * KC * 2u));

        dma_wait(dw); dw = NULL;
        if (idx + 1u < total_steps) {
            GUW_DECODE(idx + 1u, nm, nn, nk, nup);
            uint32_t ncol = nn * NB + (nup ? MLP : 0u);
            dw = dma_push_2d(dq, Wq[nxt], wq_ddr + ((size_t) nk * kc_t * N_full + ncol) * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
            dw = dma_push_2d(dq, Wsm[nxt], wsm_ddr + ((size_t) nk * kc_t * N_full + ncol) * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        }

        g_pool.kind = JOB_DEQUANT_QI21;
        g_pool.a = Wq[cur]; g_pool.b = Wsm[cur]; g_pool.out = Wf[cur];
        g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
        dispatch_pool(nw);

        __fp16 * C_dst = is_up ? C_up : C_gate;
        for (uint32_t s = 0; s < n_sub; s++) {
            uint32_t s_off = s * MB_A;
            uint32_t sr = (s_off + MB_A <= out_pad) ? MB_A : (out_pad - s_off);
            uint32_t acur = s & 1u, anxt = acur ^ 1u;
            dma_wait(da);
            hmx_submit(C_dst + (size_t) s_off * NB, A_tile[acur], Wf[cur], scales, eye, sr / 32u, nb_t, kc_t, k_idx > 0u);
            da = NULL;
            if (s + 1u < n_sub) {
                uint32_t ns_off = (s + 1u) * MB_A;
                uint32_t nsr = (ns_off + MB_A <= out_pad) ? MB_A : (out_pad - ns_off);
                da = dma_push_1d(dq, A_tile[anxt], xk_base + (size_t) ns_off * KC, (uint32_t) ((size_t) nsr * KC * 2u));
            }
        }
        hmx_wait();

        if (is_up && k_idx == n_k - 1u) {
            hmx_wait();
            g_pool.kind = JOB_SWIGLU_TILED;
            g_pool.out = C_gate; g_pool.b = C_up;
            g_pool.u0 = (out_pad / 32u) * nb_t * 16u;
            dispatch_pool(nw);
            volatile dma_desc_t * do_dma = dma_push_1d(
                dq, Act_tiled + (size_t) n_idx * n_slice_elms + (size_t) m_big_off * NB,
                C_gate, (uint32_t) ((size_t) out_pad * NB * 2u));
            dma_wait(do_dma);
        }
    }
    #undef GUW_DECODE
    hmx_wait();
    dma_drain(dq);
}

// -----------------------------------------------------------------------------
// Full-K (KC=4096, n_k=1) HMX FP16 kernels:
//   Eliminates 100% of ob*eye reloads, 100% of intermediate C stores, and 100%
//   of X_tiled DDR roundtrips! Runs at true HMX peak (~19.88 TFLOPS ceiling).
// -----------------------------------------------------------------------------
static void w4_multi_linear_htp_fullk(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_ddr, uint32_t M, uint32_t K, uint32_t N, uint32_t R,
    uint32_t n_mats,
    const uint8_t * const * wq_ptrs,
    const uint16_t * const * wsm_ptrs,
    const __fp16 * const * la_ptrs,
    const __fp16 * const * lb_ptrs,
    __fp16 * const * y_ptrs,
    uint32_t flush_mask, uint32_t nw)
{
    const uint32_t MB = (M >= 512u) ? 512u : ((M + 31u) & ~31u);
    const uint32_t NB = 128u;
    const uint32_t KC = K; // 4096
    const uint32_t kc_t = KC / 32u; // 128
    const uint32_t nb_t = NB / 32u; // 4
    const uint32_t rt = R / 32u;    // 1 or 0
    const uint32_t n_m = (M + MB - 1u) / MB;
    const uint32_t n_n = N / NB;

    // VTCM layout (MB=512, NB=128, KC=4096, R=32 -> 7.46 MB <= 8.00 MB):
    //   A_full  4.00 MB | Wf[2] 2.00 MB | Wq[2] 0.50 MB | Wsm[2] 0.125 MB
    //   C[2]    0.25 MB | L_t   0.031 MB| L_ra/wa 0.50 MB | L_rb/wb[2] 0.031 MB
    //   During initial A_full load, Wf[0]/Wf[1] double as ping-pong A_row[128, 4096].
    uint8_t * ptr = ctx->vtcm_base;
    __fp16 * A_full = (__fp16 *) ptr; ptr += (size_t) MB * KC * 2u;
    __fp16 * Wf[2];
    Wf[0] = (__fp16 *) ptr; ptr += (size_t) nb_t * kc_t * HMX_TILE_BYTES;
    Wf[1] = (__fp16 *) ptr; ptr += (size_t) nb_t * kc_t * HMX_TILE_BYTES;
    uint8_t * Wq[2];
    Wq[0] = ptr; ptr += (size_t) kc_t * NB * 16u;
    Wq[1] = ptr; ptr += (size_t) kc_t * NB * 16u;
    uint16_t * Wsm[2];
    Wsm[0] = (uint16_t *) ptr; ptr += (size_t) kc_t * NB * 4u;
    Wsm[1] = (uint16_t *) ptr; ptr += (size_t) kc_t * NB * 4u;
    __fp16 * C_buf[2];
    C_buf[0] = (__fp16 *) ptr; ptr += (size_t) MB * NB * 2u;
    C_buf[1] = (__fp16 *) ptr; ptr += (size_t) MB * NB * 2u;
    ptr = (uint8_t *) (((uintptr_t) ptr + 2047u) & ~(uintptr_t) 2047u);
    uint8_t * scales = ptr; ptr += 2048u;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;
    __fp16 * L_t  = (R > 0u) ? (__fp16 *) ptr : NULL; if (R > 0u) ptr += (size_t) MB * R * 2u;
    __fp16 * L_ra = (R > 0u) ? (__fp16 *) ptr : NULL; if (R > 0u) ptr += (size_t) R * KC * 2u;
    __fp16 * L_wa = (R > 0u) ? (__fp16 *) ptr : NULL; if (R > 0u) ptr += (size_t) R * KC * 2u;
    __fp16 * L_rb = (R > 0u) ? (__fp16 *) ptr : NULL; if (R > 0u) ptr += (size_t) NB * R * 2u;
    __fp16 * L_wb[2] = {NULL, NULL};
    if (R > 0u) {
        L_wb[0] = (__fp16 *) ptr; ptr += (size_t) NB * R * 2u;
        L_wb[1] = (__fp16 *) ptr; ptr += (size_t) NB * R * 2u;
    }

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t wq_row_bytes = NB * 16u, wsm_row_bytes = NB * 4u;
    const uint32_t wq_src_stride = N * 16u, wsm_src_stride = N * 4u;
    const uint32_t total_chunks = n_mats * n_n;
    const uint32_t sr_step = (MB < 128u) ? MB : 128u;

    dma_q_reset(dq);
    for (uint32_t m_idx = 0; m_idx < n_m; m_idx++) {
        uint32_t m_off = m_idx * MB;
        uint32_t rows = (m_off + MB <= M) ? MB : (M - m_off);
        uint32_t rows_pad = (rows + 31u) & ~31u;
        uint32_t mt = rows_pad / 32u;

        // 1. Ping-pong contiguous 1D DMA + HVX pack X[m_off:m_off+rows, 4096] -> A_full (reusing Wf[0]/Wf[1]).
        uint64_t tp0 = now_ticks();
        uint32_t n_ar = (rows + sr_step - 1u) / sr_step;
        uint32_t sr0 = (rows < sr_step) ? rows : sr_step;
        volatile dma_desc_t * da = dma_push_1d(dq, Wf[0], X_ddr + (size_t) m_off * K, sr0 * K * 2u);
        for (uint32_t a_i = 0; a_i < n_ar; a_i++) {
            uint32_t sub = a_i * sr_step;
            uint32_t sr = (sub + sr_step <= rows) ? sr_step : (rows - sub);
            uint32_t sr_pad = (sr + 31u) & ~31u;
            uint32_t ac = a_i & 1u, an = ac ^ 1u;
            dma_wait(da); da = NULL;
            if (a_i + 1u < n_ar) {
                uint32_t nsub = (a_i + 1u) * sr_step;
                uint32_t nsr = (nsub + sr_step <= rows) ? sr_step : (rows - nsub);
                da = dma_push_1d(dq, Wf[an], X_ddr + (size_t) (m_off + nsub) * K, nsr * K * 2u);
            }
            if (sr < sr_pad) memset(Wf[ac] + (size_t) sr * K, 0, (size_t) (sr_pad - sr) * K * 2u);
            g_pool.kind = JOB_PACK_ACT;
            g_pool.a = Wf[ac]; g_pool.out = A_full + (size_t) (sub / 32u) * kc_t * HMX_TILE_ELMS;
            g_pool.u0 = sr_pad; g_pool.u1 = K; g_pool.u2 = K;
            dispatch_pool(nw);
        }
        g_lin_pack_t += now_ticks() - tp0;

        // 2. Sweep all matrices (e.g. Q, K, V) sharing A_full inside VTCM (n_k = 1!).
        uint64_t t_d0 = now_ticks();
        volatile dma_desc_t * dw = dma_push_2d(dq, Wq[0], wq_ptrs[0], wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
        dw = dma_push_2d(dq, Wsm[0], wsm_ptrs[0], wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        volatile dma_desc_t * dla = (R > 0u) ? dma_push_1d(dq, L_ra, la_ptrs[0], (uint32_t) ((size_t) R * KC * 2u)) : NULL;
        dma_wait(dw); dw = NULL;
        g_lin_dma_t += now_ticks() - t_d0;

        if (total_chunks > 1u) {
            uint32_t nm1 = 1u / n_n, nn1 = 1u % n_n;
            dw = dma_push_2d(dq, Wq[1], wq_ptrs[nm1] + (size_t) nn1 * NB * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
            dw = dma_push_2d(dq, Wsm[1], wsm_ptrs[nm1] + (size_t) nn1 * NB * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        }
        uint64_t tdq0 = now_ticks();
        g_pool.kind = JOB_DEQUANT_QI21;
        g_pool.a = Wq[0]; g_pool.b = Wsm[0]; g_pool.out = Wf[0];
        g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
        dispatch_pool(nw);
        g_lin_deq_t += now_ticks() - tdq0;

        int have_prev = 0;
        uint32_t p_cur = 0, p_mat = 0, p_ni = 0;

        for (uint32_t idx = 0; idx < total_chunks; idx++) {
            uint32_t mat = idx / n_n;
            uint32_t ni = idx % n_n;
            uint32_t cur = idx & 1u, nxt = cur ^ 1u;

            // Compute L_t = A_full @ LA[mat]^T once per matrix directly from A_full in VTCM!
            if (R > 0u && ni == 0u) {
                dma_wait(dla); dla = NULL;
                g_pool.kind = JOB_PACK_WT;
                g_pool.a = L_ra; g_pool.out = L_wa;
                g_pool.u0 = R; g_pool.u1 = KC; g_pool.u2 = KC;
                dispatch_pool(nw);
                if (have_prev) {
                    // Finish previous mat's last chunk (incl. LoRA B) before overwriting L_t.
                    hmx_wait();
                    hmx_sync_call(C_buf[p_cur], L_t, L_wb[p_cur], scales, eye, mt, nb_t, rt, 1);
                    g_pool.kind = JOB_UNPACK_OUT;
                    g_pool.a = C_buf[p_cur]; g_pool.out = y_ptrs[p_mat] + (size_t) m_off * N + p_ni * NB;
                    g_pool.u0 = rows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
                    dispatch_pool(nw);
                    have_prev = 0;
                }
                hmx_sync_call(L_t, A_full, L_wa, scales, eye, mt, rt, kc_t, 0);
                if (mat + 1u < n_mats) {
                    dla = dma_push_1d(dq, L_ra, la_ptrs[mat + 1u], (uint32_t) ((size_t) R * KC * 2u));
                }
            }

            // Prefetch + pack LB[cur] while HMX finishes prev main chunk.
            volatile dma_desc_t * dlb = (R > 0u) ? dma_push_1d(dq, L_rb, lb_ptrs[mat] + (size_t) ni * NB * R, NB * R * 2u) : NULL;

            if (have_prev) {
                uint64_t tw0 = now_ticks();
                hmx_wait();
                g_lin_hmx_t += now_ticks() - tw0;
                if (R > 0u) {
                    hmx_sync_call(C_buf[p_cur], L_t, L_wb[p_cur], scales, eye, mt, nb_t, rt, 1);
                }
            }

            // Launch idx main HMX (27 us!) asynchronously!
            hmx_submit(C_buf[cur], A_full, Wf[cur], scales, eye, mt, nb_t, kc_t, 0);

            // Hidden inside idx HMX (27 us): unpack prev C + pack LB[cur] + dequant nxt W!
            if (have_prev) {
                uint64_t tu0 = now_ticks();
                g_pool.kind = JOB_UNPACK_OUT;
                g_pool.a = C_buf[p_cur]; g_pool.out = y_ptrs[p_mat] + (size_t) m_off * N + p_ni * NB;
                g_pool.u0 = rows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
                dispatch_pool(nw);
                g_lin_unp_t += now_ticks() - tu0;
            }
            if (R > 0u) {
                dma_wait(dlb);
                g_pool.kind = JOB_PACK_WT;
                g_pool.a = L_rb; g_pool.out = L_wb[cur];
                g_pool.u0 = NB; g_pool.u1 = R; g_pool.u2 = R;
                dispatch_pool(nw);
            }
            if (idx + 1u < total_chunks) {
                dma_wait(dw); dw = NULL;
                if (idx + 2u < total_chunks) {
                    uint32_t nm2 = (idx + 2u) / n_n, nn2 = (idx + 2u) % n_n;
                    dw = dma_push_2d(dq, Wq[cur], wq_ptrs[nm2] + (size_t) nn2 * NB * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
                    dw = dma_push_2d(dq, Wsm[cur], wsm_ptrs[nm2] + (size_t) nn2 * NB * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
                }
                uint64_t td1 = now_ticks();
                g_pool.kind = JOB_DEQUANT_QI21;
                g_pool.a = Wq[nxt]; g_pool.b = Wsm[nxt]; g_pool.out = Wf[nxt];
                g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
                dispatch_pool(nw);
                g_lin_deq_t += now_ticks() - td1;
            }

            have_prev = 1; p_cur = cur; p_mat = mat; p_ni = ni;
        }
        if (have_prev) {
            uint64_t tw0 = now_ticks();
            hmx_wait();
            g_lin_hmx_t += now_ticks() - tw0;
            if (R > 0u) {
                hmx_sync_call(C_buf[p_cur], L_t, L_wb[p_cur], scales, eye, mt, nb_t, rt, 1);
            }
            uint64_t tu0 = now_ticks();
            g_pool.kind = JOB_UNPACK_OUT;
            g_pool.a = C_buf[p_cur]; g_pool.out = y_ptrs[p_mat] + (size_t) m_off * N + p_ni * NB;
            g_pool.u0 = rows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
            dispatch_pool(nw);
            g_lin_unp_t += now_ticks() - tu0;
        }
        dma_drain(dq);
    }
    for (uint32_t m = 0; m < n_mats; m++) {
        if (flush_mask & (1u << m)) hex_l2flush(y_ptrs[m], (size_t) M * N * 2u);
    }
}

// Full-K (KC=4096, n_k=1) fused gate_up + in-place tiled SwiGLU!
// Writes Act_tiled in [MLP/1024, M_pad/32, 32, 1024] layout via hardware 2D DMA,
// overlapped with HMX of the next (gate/up) chunk!
static void w4_gate_up_swiglu_htp_fullk(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_ddr, __fp16 * Act_tiled,
    const uint8_t * wq_ddr, const uint16_t * wsm_ddr,
    uint32_t M, uint32_t M_pad, uint32_t MLP, uint32_t K, uint32_t nw)
{
    const uint32_t MB = (M_pad >= 512u) ? 512u : M_pad;
    const uint32_t NB = 128u;
    const uint32_t KC = K; // 4096
    const uint32_t kc_t = KC / 32u; // 128
    const uint32_t nb_t = NB / 32u; // 4
    const uint32_t n_m = (M_pad + MB - 1u) / MB;
    const uint32_t n_n = MLP / NB;  // 96
    const uint32_t N_full = MLP * 2u;
    const uint32_t total_steps = n_n * 2u;
    const uint32_t sr_step = (MB < 128u) ? MB : 128u;
    const size_t k512_slice_elms = (size_t) M_pad * 512u;

    // VTCM layout (MB=512, NB=128, KC=4096 -> 7.13 MB <= 8.00 MB):
    //   A_full 4.00 MB | Wf[2] 2.00 MB | Wq[2] 0.50 MB | Wsm[2] 0.125 MB
    //   C_gate[2] 0.25 MB | C_up[2] 0.25 MB | scales/eye 4 KB
    uint8_t * ptr = ctx->vtcm_base;
    __fp16 * A_full = (__fp16 *) ptr; ptr += (size_t) MB * KC * 2u;
    __fp16 * Wf[2];
    Wf[0] = (__fp16 *) ptr; ptr += (size_t) nb_t * kc_t * HMX_TILE_BYTES;
    Wf[1] = (__fp16 *) ptr; ptr += (size_t) nb_t * kc_t * HMX_TILE_BYTES;
    uint8_t * Wq[2];
    Wq[0] = ptr; ptr += (size_t) kc_t * NB * 16u;
    Wq[1] = ptr; ptr += (size_t) kc_t * NB * 16u;
    uint16_t * Wsm[2];
    Wsm[0] = (uint16_t *) ptr; ptr += (size_t) kc_t * NB * 4u;
    Wsm[1] = (uint16_t *) ptr; ptr += (size_t) kc_t * NB * 4u;
    __fp16 * C_gate[2];
    C_gate[0] = (__fp16 *) ptr; ptr += (size_t) MB * NB * 2u;
    C_gate[1] = (__fp16 *) ptr; ptr += (size_t) MB * NB * 2u;
    __fp16 * C_up[2];
    C_up[0] = (__fp16 *) ptr; ptr += (size_t) MB * NB * 2u;
    C_up[1] = (__fp16 *) ptr; ptr += (size_t) MB * NB * 2u;
    ptr = (uint8_t *) (((uintptr_t) ptr + 2047u) & ~(uintptr_t) 2047u);
    uint8_t * scales = ptr; ptr += 2048u;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t wq_row_bytes = NB * 16u, wsm_row_bytes = NB * 4u;
    const uint32_t wq_src_stride = N_full * 16u, wsm_src_stride = N_full * 4u;

    dma_q_reset(dq);
    for (uint32_t m_idx = 0; m_idx < n_m; m_idx++) {
        uint32_t m_off = m_idx * MB;
        uint32_t rows = (m_off < M) ? ((m_off + MB <= M) ? MB : (M - m_off)) : 0u;
        uint32_t out_pad = (m_off + MB <= M_pad) ? MB : (M_pad - m_off);
        uint32_t mt = out_pad / 32u;

        // 1. Load & pack X[m_off:m_off+rows, 4096] -> A_full (reusing Wf[0]/Wf[1]).
        uint32_t n_ar = (rows > 0u) ? ((rows + sr_step - 1u) / sr_step) : 0u;
        if (n_ar > 0u) {
            uint32_t sr0 = (rows < sr_step) ? rows : sr_step;
            volatile dma_desc_t * da = dma_push_1d(dq, Wf[0], X_ddr + (size_t) m_off * K, sr0 * K * 2u);
            for (uint32_t a_i = 0; a_i < n_ar; a_i++) {
                uint32_t sub = a_i * sr_step;
                uint32_t sr = (sub + sr_step <= rows) ? sr_step : (rows - sub);
                uint32_t sr_pad = (sr + 31u) & ~31u;
                uint32_t ac = a_i & 1u, an = ac ^ 1u;
                dma_wait(da); da = NULL;
                if (a_i + 1u < n_ar) {
                    uint32_t nsub = (a_i + 1u) * sr_step;
                    uint32_t nsr = (nsub + sr_step <= rows) ? sr_step : (rows - nsub);
                    da = dma_push_1d(dq, Wf[an], X_ddr + (size_t) (m_off + nsub) * K, nsr * K * 2u);
                }
                if (sr < sr_pad) memset(Wf[ac] + (size_t) sr * K, 0, (size_t) (sr_pad - sr) * K * 2u);
                g_pool.kind = JOB_PACK_ACT;
                g_pool.a = Wf[ac]; g_pool.out = A_full + (size_t) (sub / 32u) * kc_t * HMX_TILE_ELMS;
                g_pool.u0 = sr_pad; g_pool.u1 = K; g_pool.u2 = K;
                dispatch_pool(nw);
            }
        }
        uint32_t rows_pad = (rows + 31u) & ~31u;
        if (rows_pad < out_pad) {
            memset(A_full + (size_t) (rows_pad / 32u) * kc_t * HMX_TILE_ELMS, 0,
                   (size_t) ((out_pad - rows_pad) / 32u) * kc_t * HMX_TILE_BYTES);
        }

        // 2. Prefetch & dequant step 0 (gate ni=0), prefetch step 1 (up ni=0).
        volatile dma_desc_t * dw = dma_push_2d(dq, Wq[0], wq_ddr, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
        dw = dma_push_2d(dq, Wsm[0], wsm_ddr, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        dma_wait(dw); dw = NULL;
        if (total_steps > 1u) {
            dw = dma_push_2d(dq, Wq[1], wq_ddr + (size_t) MLP * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
            dw = dma_push_2d(dq, Wsm[1], wsm_ddr + (size_t) MLP * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
        }
        g_pool.kind = JOB_DEQUANT_QI21;
        g_pool.a = Wq[0]; g_pool.b = Wsm[0]; g_pool.out = Wf[0];
        g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
        dispatch_pool(nw);

        volatile dma_desc_t * do_dma[2] = {NULL, NULL};
        int hmx_pending = 0;
        uint32_t p_ni = 0, p_up = 0, p_slot = 0;

        for (uint32_t idx = 0; idx < total_steps; idx++) {
            uint32_t ni = idx >> 1;
            uint32_t is_up = idx & 1u;
            uint32_t slot = ni & 1u;
            uint32_t cur = idx & 1u, nxt = cur ^ 1u;

            int sw_ready = 0;
            uint32_t sw_ni = 0, sw_slot = 0;
            if (hmx_pending) {
                hmx_wait();
                hmx_pending = 0;
                if (p_up) { sw_ready = 1; sw_ni = p_ni; sw_slot = p_slot; }
            }
            if (!is_up && do_dma[slot]) {
                dma_wait(do_dma[slot]);
                do_dma[slot] = NULL;
            }

            hmx_submit(is_up ? C_up[slot] : C_gate[slot], A_full, Wf[cur], scales, eye, mt, nb_t, kc_t, 0);
            hmx_pending = 1; p_ni = ni; p_up = is_up; p_slot = slot;

            // Hidden behind idx HMX (27 us): SwiGLU + 2D DMA of prev (gate,up) + dequant nxt W!
            if (sw_ready) {
                g_pool.kind = JOB_SWIGLU_TILED;
                g_pool.out = C_gate[sw_slot]; g_pool.b = C_up[sw_slot];
                g_pool.u0 = mt * nb_t * 16u;
                dispatch_pool(nw);
                uint32_t n_big = sw_ni / 4u;
                uint32_t n_sub = sw_ni % 4u;
                __fp16 * dst = Act_tiled + (size_t) n_big * k512_slice_elms
                             + (size_t) (m_off / 32u) * 16u * HMX_TILE_ELMS
                             + (size_t) n_sub * nb_t * HMX_TILE_ELMS;
                do_dma[sw_slot] = dma_push_2d(dq, dst, C_gate[sw_slot], 16u * HMX_TILE_BYTES, nb_t * HMX_TILE_BYTES, nb_t * HMX_TILE_BYTES, mt);
            }
            if (idx + 1u < total_steps) {
                dma_wait(dw); dw = NULL;
                if (idx + 2u < total_steps) {
                    uint32_t n2_ni = (idx + 2u) >> 1;
                    uint32_t n2_up = (idx + 2u) & 1u;
                    uint32_t ncol = n2_ni * NB + (n2_up ? MLP : 0u);
                    dw = dma_push_2d(dq, Wq[cur], wq_ddr + (size_t) ncol * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
                    dw = dma_push_2d(dq, Wsm[cur], wsm_ddr + (size_t) ncol * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
                }
                g_pool.kind = JOB_DEQUANT_QI21;
                g_pool.a = Wq[nxt]; g_pool.b = Wsm[nxt]; g_pool.out = Wf[nxt];
                g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
                dispatch_pool(nw);
            }
        }
        if (hmx_pending) {
            hmx_wait();
            g_pool.kind = JOB_SWIGLU_TILED;
            g_pool.out = C_gate[p_slot]; g_pool.b = C_up[p_slot];
            g_pool.u0 = mt * nb_t * 16u;
            dispatch_pool(nw);
            uint32_t n_big = p_ni / 4u;
            uint32_t n_sub = p_ni % 4u;
            __fp16 * dst = Act_tiled + (size_t) n_big * k512_slice_elms
                         + (size_t) (m_off / 32u) * 16u * HMX_TILE_ELMS
                         + (size_t) n_sub * nb_t * HMX_TILE_ELMS;
            do_dma[p_slot] = dma_push_2d(dq, dst, C_gate[p_slot], 16u * HMX_TILE_BYTES, nb_t * HMX_TILE_BYTES, nb_t * HMX_TILE_BYTES, mt);
        }
        dma_drain(dq);
    }
}

// Weight-stationary KC=1024 W4 linear (for mlp_out reading Act_tiled[MLP/1024, M_pad/32, 32, 1024]):
//   Full 32-tile HMX bursts (rem=0), 2x weight reuse (MB_OUT=2048), AND next-wk dequant
//   fully overlapped inside the s=0..n_sub-1 HMX loop! (5.63 MB <= 8.00 MB VTCM)
// Weight-stationary KC=512 NB=1024 W4 linear (reads Act_tiled[MLP/512, M_pad/32, 16, 1024]):
//   Halves Act_tiled DDR traffic (805 -> 402 MB/layer, -25.8 GB per 2-step 1024x1024!)
//   while keeping 2x weight reuse (MB_OUT=2048) inside 7.13 MB <= 8.00 MB VTCM!
static void w4_linear_htp_kc1024_ws(
    htp_ctx_t * ctx, dma_q_t * dq,
    const __fp16 * X_tiled, __fp16 * Y_ddr,
    const uint8_t * wq_ddr, const uint16_t * wsm_ddr,
    uint32_t M, uint32_t M_pad, uint32_t N, uint32_t K, uint32_t nw, int flush_out)
{
    const uint32_t KC = 512u;
    const uint32_t NB = 1024u;
    const uint32_t MB_OUT = (M_pad < 2048u) ? M_pad : 2048u;
    const uint32_t MB_A = 256u;
    const uint32_t kc_t = KC / 32u; // 16
    const uint32_t nb_t = NB / 32u; // 32
    const uint32_t n_m_out = (M_pad + MB_OUT - 1u) / MB_OUT;
    const uint32_t n_n = N / NB;
    const uint32_t n_k = K / KC;
    const size_t k_slice_elms = (size_t) M_pad * KC;

    uint8_t * ptr = ctx->vtcm_base;
    __fp16 * C_all = (__fp16 *) ptr; ptr += (size_t) MB_OUT * NB * 2u;
    __fp16 * A_tile[2];
    A_tile[0] = (__fp16 *) ptr; ptr += (size_t) MB_A * KC * 2u;
    A_tile[1] = (__fp16 *) ptr; ptr += (size_t) MB_A * KC * 2u;
    uint8_t * Wq[2];
    Wq[0] = ptr; ptr += (size_t) kc_t * NB * 16u;
    Wq[1] = ptr; ptr += (size_t) kc_t * NB * 16u;
    uint16_t * Wsm[2];
    Wsm[0] = (uint16_t *) ptr; ptr += (size_t) kc_t * NB * 4u;
    Wsm[1] = (uint16_t *) ptr; ptr += (size_t) kc_t * NB * 4u;
    __fp16 * Wf[2];
    Wf[0] = (__fp16 *) ptr; ptr += (size_t) nb_t * kc_t * HMX_TILE_BYTES;
    Wf[1] = (__fp16 *) ptr; ptr += (size_t) nb_t * kc_t * HMX_TILE_BYTES;
    ptr = (uint8_t *) (((uintptr_t) ptr + 2047u) & ~(uintptr_t) 2047u);
    uint8_t * scales = ptr; ptr += 2048u;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales, 0x3C00u);
    hmx_init_eye_f16(eye);

    const uint32_t wq_row_bytes = NB * 16u, wsm_row_bytes = NB * 4u;
    const uint32_t wq_src_stride = N * 16u, wsm_src_stride = N * 4u;
    const uint32_t total_wk = n_m_out * n_n * n_k;

    dma_q_reset(dq);
    volatile dma_desc_t * dw = dma_push_2d(dq, Wq[0], wq_ddr, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
    dw = dma_push_2d(dq, Wsm[0], wsm_ddr, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
    dma_wait(dw); dw = NULL;
    if (total_wk > 1u) {
        uint32_t nrem = 1u % (n_n * n_k);
        uint32_t nn = nrem / n_k, nk = nrem % n_k;
        dw = dma_push_2d(dq, Wq[1], wq_ddr + ((size_t) nk * kc_t * N + nn * NB) * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
        dw = dma_push_2d(dq, Wsm[1], wsm_ddr + ((size_t) nk * kc_t * N + nn * NB) * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
    }
    g_pool.kind = JOB_DEQUANT_QI21;
    g_pool.a = Wq[0]; g_pool.b = Wsm[0]; g_pool.out = Wf[0];
    g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = 0u; g_pool.u4 = 0u;
    dispatch_pool(nw);

    for (uint32_t wk = 0; wk < total_wk; wk++) {
        uint32_t m_big = wk / (n_n * n_k);
        uint32_t rem = wk % (n_n * n_k);
        uint32_t n_idx = rem / n_k;
        uint32_t k_idx = rem % n_k;
        uint32_t m_big_off = m_big * MB_OUT;
        uint32_t out_pad = (m_big_off + MB_OUT <= M_pad) ? MB_OUT : (M_pad - m_big_off);
        uint32_t out_rows = (m_big_off < M) ? ((m_big_off + out_pad <= M) ? out_pad : (M - m_big_off)) : 0u;
        uint32_t n_sub = (out_pad + MB_A - 1u) / MB_A;
        uint32_t cur = wk & 1u, nxt = cur ^ 1u;

        const __fp16 * xk_base = X_tiled + (size_t) k_idx * k_slice_elms + (size_t) m_big_off * KC;
        uint32_t sr0 = (out_pad < MB_A) ? out_pad : MB_A;
        volatile dma_desc_t * da = dma_push_1d(dq, A_tile[0], xk_base, (uint32_t) ((size_t) sr0 * KC * 2u));

        const uint32_t total_t = nb_t * kc_t;
        const uint32_t deq_done_needed = (wk + 1u < total_wk);
        int dw_ready = 0;
        for (uint32_t s = 0; s < n_sub; s++) {
            uint32_t s_off = s * MB_A;
            uint32_t sr = (s_off + MB_A <= out_pad) ? MB_A : (out_pad - s_off);
            uint32_t acur = s & 1u, anxt = acur ^ 1u;
            dma_wait(da); da = NULL;
            hmx_submit(C_all + (size_t) s_off * NB, A_tile[acur], Wf[cur], scales, eye, sr / 32u, nb_t, kc_t, k_idx > 0u);
            if (s + 1u < n_sub) {
                uint32_t ns_off = (s + 1u) * MB_A;
                uint32_t nsr = (ns_off + MB_A <= out_pad) ? MB_A : (out_pad - ns_off);
                da = dma_push_1d(dq, A_tile[anxt], xk_base + (size_t) ns_off * KC, (uint32_t) ((size_t) nsr * KC * 2u));
            }
            // Slice next-wk dequant across all n_sub HMX steps (~2.7us inside ~13.5us HMX -> 0ms bubble!).
            if (deq_done_needed) {
                if (!dw_ready && (s == 0u)) {
                    dma_wait(dw); dw = NULL; dw_ready = 1;
                    if (wk + 2u < total_wk) {
                        uint32_t nrem2 = (wk + 2u) % (n_n * n_k);
                        uint32_t nn2 = nrem2 / n_k, nk2 = nrem2 % n_k;
                        dw = dma_push_2d(dq, Wq[cur], wq_ddr + ((size_t) nk2 * kc_t * N + nn2 * NB) * 16u, wq_row_bytes, wq_src_stride, wq_row_bytes, kc_t);
                        dw = dma_push_2d(dq, Wsm[cur], wsm_ddr + ((size_t) nk2 * kc_t * N + nn2 * NB) * 2u, wsm_row_bytes, wsm_src_stride, wsm_row_bytes, kc_t);
                    }
                }
                uint32_t t0 = (total_t * s) / n_sub;
                uint32_t t1 = (total_t * (s + 1u)) / n_sub;
                if (t1 > t0) {
                    g_pool.kind = JOB_DEQUANT_QI21;
                    g_pool.a = Wq[nxt]; g_pool.b = Wsm[nxt]; g_pool.out = Wf[nxt];
                    g_pool.u1 = nb_t; g_pool.u2 = kc_t; g_pool.u3 = t0; g_pool.u4 = t1 - t0;
                    dispatch_pool(nw);
                }
            }
        }
        if (k_idx == n_k - 1u) {
            hmx_wait();
            g_pool.kind = JOB_UNPACK_OUT;
            g_pool.a = C_all; g_pool.out = Y_ddr + (size_t) m_big_off * N + n_idx * NB;
            g_pool.u0 = out_rows; g_pool.u1 = NB; g_pool.u2 = N; g_pool.u3 = 0;
            dispatch_pool(nw);
        } else if ((n_sub & 1u) != 0u) {
            hmx_wait();
        }
    }
    hmx_wait();
    dma_drain(dq);
    if (flush_out) hex_l2flush(Y_ddr, (size_t) M * N * 2u);
}

// HMX FP16 FlashAttention (head_dim=128, optional block-causal mask, [P past + M cur] KV).
// Uses QB=512 when VTCM fits + fused O_f32 accumulation (zero JOB_FA_ACC_O!).
static void flash_attn_htp(
    htp_ctx_t * ctx, dma_q_t * dq,
    __fp16 * Q_ddr,
    const __fp16 * Kp_ddr, const __fp16 * Vp_ddr,
    const __fp16 * Kc_ddr, const __fp16 * Vc_ddr,
    uint32_t M, uint32_t P, uint32_t H, uint32_t nw,
    uint32_t causal, uint32_t b0s, uint32_t b0e, uint32_t b1s, uint32_t b1e)
{
    const uint32_t HD = 128;
    const uint32_t D = H * HD;
    const uint32_t kv_len = P + M;
    const uint32_t kv_pad = (kv_len + 31) & ~31u;
    const uint32_t KB = 1024;
    const uint32_t hd_t = HD / 32; // 4
    const uint32_t n_kb = (kv_len + KB - 1) / KB;
    const uint32_t qb_512 = 512u;
    const size_t need_res_512 = (size_t) kv_pad * HD * 6u + (size_t) qb_512 * (HD * 10u + KB * 4u + 192u) + 16384u;
    const uint32_t QB = (M >= 512u && kv_pad <= 4352u && need_res_512 <= ctx->vtcm_acq) ? 512u
                      : ((M >= 256u) ? 256u : ((M + 31u) & ~31u));
    const size_t need_res = (size_t) kv_pad * HD * 6u + (size_t) QB * (HD * 10u + KB * 4u + 192u) + 16384u;
    const int resident_kv = (kv_pad <= 4352u && need_res <= ctx->vtcm_acq);
    const uint32_t kv_pack_cap = resident_kv ? kv_pad : KB;

    uint8_t * ptr = ctx->vtcm_base;
    __fp16 * KV_row  = (__fp16 *) ptr; ptr += (size_t) kv_pack_cap * HD * 2;
    __fp16 * K_tiles = (__fp16 *) ptr; ptr += (size_t) kv_pack_cap * HD * 2;
    __fp16 * V_tiles = (__fp16 *) ptr; ptr += (size_t) kv_pack_cap * HD * 2;
    __fp16 * Q_row   = (__fp16 *) ptr; ptr += (size_t) QB * HD * 2;
    __fp16 * Q_tile  = (__fp16 *) ptr; ptr += (size_t) QB * HD * 2;
    __fp16 * S_tile[2];
    S_tile[0] = (__fp16 *) ptr; ptr += (size_t) QB * KB * 2;
    S_tile[1] = (__fp16 *) ptr; ptr += (size_t) QB * KB * 2;
    __fp16 * O_chk   = (__fp16 *) ptr; ptr += (size_t) QB * HD * 2;
    float  * O_f32   = (float  *) ptr; ptr += (size_t) QB * HD * 4;
    ptr = (uint8_t *) (((uintptr_t) ptr + 127u) & ~(uintptr_t) 127u);
    HVX_Vector * m_vec = (HVX_Vector *) ptr; ptr += (size_t) (QB / 2u) * 128u;
    HVX_Vector * l_vec = (HVX_Vector *) ptr; ptr += (size_t) QB * 128u;
    ptr = (uint8_t *) (((uintptr_t) ptr + 2047u) & ~(uintptr_t) 2047u);
    uint8_t * scales_s = ptr; ptr += 2048;
    uint8_t * scales_1 = ptr; ptr += 2048;
    __fp16 * eye = (__fp16 *) ptr; ptr += HMX_TILE_BYTES;

    hmx_init_scales_f16(scales_s, 0x3015u); // log2(e) / sqrt(128) = 0.127563
    hmx_init_scales_f16(scales_1, 0x3C00u);
    hmx_init_eye_f16(eye);

    dma_q_reset(dq);
    const uint32_t n_qb = (M + QB - 1) / QB;
    for (uint32_t h = 0; h < H; h++) {
        if (resident_kv) {
            uint64_t tk0 = now_ticks();
            if (P > 0) dma_push_2d(dq, KV_row, Kp_ddr + h * HD, HD * 2, D * 2, HD * 2, P);
            dma_push_2d(dq, KV_row + (size_t) P * HD, Kc_ddr + h * HD, HD * 2, D * 2, HD * 2, M);
            dma_drain(dq);
            if (kv_len < kv_pad) memset(KV_row + (size_t) kv_len * HD, 0, (size_t) (kv_pad - kv_len) * HD * 2);
            for (uint32_t kbi = 0; kbi < n_kb; kbi++) {
                uint32_t k_off = kbi * KB;
                uint32_t k_valid = (k_off + KB <= kv_len) ? KB : (kv_len - k_off);
                uint32_t k_pad = (k_valid + 31) & ~31u;
                g_pool.kind = JOB_PACK_WT;
                g_pool.a = KV_row + (size_t) k_off * HD; g_pool.out = K_tiles + (size_t) k_off * HD;
                g_pool.u0 = k_pad; g_pool.u1 = HD; g_pool.u2 = HD;
                dispatch_pool(nw);
            }
            if (P > 0) dma_push_2d(dq, KV_row, Vp_ddr + h * HD, HD * 2, D * 2, HD * 2, P);
            dma_push_2d(dq, KV_row + (size_t) P * HD, Vc_ddr + h * HD, HD * 2, D * 2, HD * 2, M);
            dma_drain(dq);
            if (kv_len < kv_pad) memset(KV_row + (size_t) kv_len * HD, 0, (size_t) (kv_pad - kv_len) * HD * 2);
            for (uint32_t kbi = 0; kbi < n_kb; kbi++) {
                uint32_t k_off = kbi * KB;
                uint32_t k_valid = (k_off + KB <= kv_len) ? KB : (kv_len - k_off);
                uint32_t k_pad = (k_valid + 31) & ~31u;
                g_pool.kind = JOB_PACK_VCOLS;
                g_pool.a = KV_row + (size_t) k_off * HD; g_pool.out = V_tiles + (size_t) k_off * HD;
                g_pool.u0 = k_pad; g_pool.u1 = HD; g_pool.u2 = HD; g_pool.u3 = k_pad / 32;
                dispatch_pool(nw);
            }
            g_fa_kv_t += now_ticks() - tk0;
        }

        for (uint32_t qbi = 0; qbi < n_qb; qbi++) {
            uint32_t q_off = qbi * QB;
            uint32_t q_rows = (q_off + QB <= M) ? QB : (M - q_off);
            uint32_t q_pad = (q_rows + 31) & ~31u;
            uint32_t qmt = q_pad / 32;

            dma_push_2d(dq, Q_row, Q_ddr + (size_t) q_off * D + h * HD, HD * 2, D * 2, HD * 2, q_rows);
            dma_drain(dq);
            if (q_rows < q_pad) memset(Q_row + (size_t) q_rows * HD, 0, (size_t) (q_pad - q_rows) * HD * 2);
            g_pool.kind = JOB_PACK_ACT;
            g_pool.a = Q_row; g_pool.out = Q_tile;
            g_pool.u0 = q_pad; g_pool.u1 = HD; g_pool.u2 = HD;
            dispatch_pool(nw);

            uint64_t ts0 = now_ticks();
            if (resident_kv) {
                uint32_t k0_valid = (KB <= kv_len) ? KB : kv_len;
                uint32_t k0_pad = (k0_valid + 31) & ~31u;
                hmx_submit(S_tile[0], Q_tile, K_tiles, scales_s, eye, qmt, k0_pad / 32, hd_t, 0);
            }

            for (uint32_t kbi = 0; kbi < n_kb; kbi++) {
                uint32_t k_off = kbi * KB;
                uint32_t k_valid = (k_off + KB <= kv_len) ? KB : (kv_len - k_off);
                uint32_t k_pad = (k_valid + 31) & ~31u;
                uint32_t knt = k_pad / 32;
                uint32_t cur = kbi & 1u;
                uint32_t nxt = cur ^ 1u;
                const __fp16 * kp_tile = resident_kv ? (K_tiles + (size_t) k_off * HD) : K_tiles;
                const __fp16 * vp_tile = resident_kv ? (V_tiles + (size_t) k_off * HD) : V_tiles;

                if (!resident_kv) {
                    // Stream K & V slice [k_off, k_off+k_valid) spanning past & current KV
                    uint32_t p_rows = (k_off < P) ? ((k_off + k_valid <= P) ? k_valid : (P - k_off)) : 0;
                    uint32_t c_start = (k_off >= P) ? (k_off - P) : 0;
                    uint32_t c_rows = k_valid - p_rows;
                    if (p_rows > 0) dma_push_2d(dq, KV_row, Kp_ddr + (size_t) k_off * D + h * HD, HD * 2, D * 2, HD * 2, p_rows);
                    if (c_rows > 0) dma_push_2d(dq, KV_row + (size_t) p_rows * HD, Kc_ddr + (size_t) c_start * D + h * HD, HD * 2, D * 2, HD * 2, c_rows);
                    dma_drain(dq);
                    if (k_valid < k_pad) memset(KV_row + (size_t) k_valid * HD, 0, (size_t) (k_pad - k_valid) * HD * 2);
                    g_pool.kind = JOB_PACK_WT;
                    g_pool.a = KV_row; g_pool.out = K_tiles; g_pool.u0 = k_pad; g_pool.u1 = HD; g_pool.u2 = HD;
                    dispatch_pool(nw);
                    hmx_submit(S_tile[cur], Q_tile, kp_tile, scales_s, eye, qmt, knt, hd_t, 0);
                    if (p_rows > 0) dma_push_2d(dq, KV_row, Vp_ddr + (size_t) k_off * D + h * HD, HD * 2, D * 2, HD * 2, p_rows);
                    if (c_rows > 0) dma_push_2d(dq, KV_row + (size_t) p_rows * HD, Vc_ddr + (size_t) c_start * D + h * HD, HD * 2, D * 2, HD * 2, c_rows);
                    dma_drain(dq);
                    if (k_valid < k_pad) memset(KV_row + (size_t) k_valid * HD, 0, (size_t) (k_pad - k_valid) * HD * 2);
                    g_pool.kind = JOB_PACK_VCOLS;
                    g_pool.a = KV_row; g_pool.out = V_tiles; g_pool.u0 = k_pad; g_pool.u1 = HD; g_pool.u2 = HD; g_pool.u3 = knt;
                    dispatch_pool(nw);
                }

                hmx_wait();
                uint64_t t2 = now_ticks(); g_fa_qk_t += t2 - ts0;

                g_pool.kind = JOB_FA_SOFTMAX_AND_ACC;
                g_pool.a = S_tile[cur]; g_pool.out = S_tile[cur]; g_pool.aux = O_f32;
                g_pool.b = m_vec; g_pool.c = l_vec; g_pool.d = O_chk;
                g_pool.u0 = q_rows; g_pool.u1 = k_valid; g_pool.u2 = k_pad;
                g_pool.u3 = (kbi == 0) ? 1u : 0u;
                g_pool.u4 = (kbi > 0) ? 1u : 0u;
                g_pool.f0 = (kbi == 1) ? 1.0f : 0.0f;
                g_pool.m_causal = causal; g_pool.m_qoff = q_off; g_pool.m_koff = k_off;
                g_pool.m_b0s = b0s; g_pool.m_b0e = b0e; g_pool.m_b1s = b1s; g_pool.m_b1e = b1e;
                dispatch_pool(nw);
                uint64_t t3 = now_ticks(); g_fa_sm_t += t3 - t2;

                hmx_sync_call(O_chk, S_tile[cur], vp_tile, scales_1, eye, qmt, hd_t, knt, 0);
                uint64_t t4 = now_ticks(); g_fa_pv_t += t4 - t3;

                ts0 = t4;
                if (resident_kv && kbi + 1 < n_kb) {
                    uint32_t nk_off = (kbi + 1) * KB;
                    uint32_t nk_valid = (nk_off + KB <= kv_len) ? KB : (kv_len - nk_off);
                    uint32_t nk_pad = (nk_valid + 31) & ~31u;
                    hmx_submit(S_tile[nxt], Q_tile, K_tiles + (size_t) nk_off * HD, scales_s, eye, qmt, nk_pad / 32, hd_t, 0);
                }
            }

            uint64_t tn0 = now_ticks();
            g_pool.kind = JOB_FA_NORM_O;
            g_pool.a = O_f32; g_pool.b = l_vec; g_pool.d = O_chk;
            g_pool.out = Q_ddr + (size_t) q_off * D + h * HD;
            g_pool.u0 = q_rows; g_pool.u1 = D; g_pool.u3 = n_kb;
            dispatch_pool(nw);
            g_fa_acc_t += now_ticks() - tn0;
        }
    }
    hex_l2flush(Q_ddr, (size_t) M * D * 2);
}

// -----------------------------------------------------------------------------
// Main Entry: run_layer
// -----------------------------------------------------------------------------
AEEResult qi21_htp_run_layer(
    remote_handle64 handle,
    int32_t layer_fd, uint64_t layer_bytes,
    int32_t act_fd, uint64_t act_bytes,
    int32_t kv_past_fd, uint64_t kv_past_bytes,
    int32_t rope_fd, uint64_t rope_bytes,
    int32_t mod_fd, uint64_t mod_bytes,
    uint32_t M, uint32_t P, uint32_t D, uint32_t H, uint32_t MLP, uint32_t R,
    const uint64_t * l_offs, int l_offsLen,
    const uint32_t * causal_cfg, int causal_cfgLen,
    uint32_t flags,
    uint64_t * prof_us, int prof_usLen)
{
    htp_ctx_t * ctx = (htp_ctx_t *) handle;
    if (!ctx || l_offsLen < L_COUNT || prof_usLen < P_COUNT) return AEE_EBADPARM;
    int err = ensure_init(ctx);
    if (err != AEE_SUCCESS) return err;
    start_workers(ctx);

    const uint32_t causal = (causal_cfg && causal_cfgLen >= 1) ? causal_cfg[0] : 0u;
    const uint32_t b0s = (causal_cfg && causal_cfgLen >= 5) ? causal_cfg[1] : 0u;
    const uint32_t b0e = (causal_cfg && causal_cfgLen >= 5) ? causal_cfg[2] : 0u;
    const uint32_t b1s = (causal_cfg && causal_cfgLen >= 5) ? causal_cfg[3] : 0u;
    const uint32_t b1e = (causal_cfg && causal_cfgLen >= 5) ? causal_cfg[4] : 0u;

    uint8_t * l_base = (uint8_t *) qi21_hap_mmap(NULL, (size_t) layer_bytes, HAP_PROT_READ, 0, (uint32_t) layer_fd, 0);
    uint8_t * a_base = (uint8_t *) qi21_hap_mmap(NULL, (size_t) act_bytes, HAP_PROT_READ | HAP_PROT_WRITE, 0, (uint32_t) act_fd, 0);
    uint8_t * kv_base = (kv_past_bytes > 0) ? (uint8_t *) qi21_hap_mmap(NULL, (size_t) kv_past_bytes, HAP_PROT_READ, 0, (uint32_t) kv_past_fd, 0) : NULL;
    uint8_t * rp_base = (uint8_t *) qi21_hap_mmap(NULL, (size_t) rope_bytes, HAP_PROT_READ, 0, (uint32_t) rope_fd, 0);
    uint8_t * md_base = (uint8_t *) qi21_hap_mmap(NULL, (size_t) mod_bytes, HAP_PROT_READ, 0, (uint32_t) mod_fd, 0);
    if (!l_base || l_base == (void *)-1 || !a_base || a_base == (void *)-1 ||
        !rp_base || rp_base == (void *)-1 || !md_base || md_base == (void *)-1) {
        if (l_base && l_base != (void *)-1) qi21_hap_munmap(l_base, (size_t) layer_bytes);
        if (a_base && a_base != (void *)-1) qi21_hap_munmap(a_base, (size_t) act_bytes);
        if (kv_base && kv_base != (void *)-1) qi21_hap_munmap(kv_base, (size_t) kv_past_bytes);
        if (rp_base && rp_base != (void *)-1) qi21_hap_munmap(rp_base, (size_t) rope_bytes);
        if (md_base && md_base != (void *)-1) qi21_hap_munmap(md_base, (size_t) mod_bytes);
        return AEE_EFAILED;
    }

    const uint32_t M_pad = (M + 31u) & ~31u;
    size_t md_bytes = (size_t) M_pad * D * 2;
    size_t lora_bytes = (size_t) M_pad * R * 2;
    size_t need_kv = (flags & QI21_FLAG_NEED_KV_OUT) ? (2u * md_bytes) : 0u;
    size_t req_act = 6 * md_bytes + lora_bytes + need_kv;
    if (act_bytes < req_act) {
        qi21_hap_munmap(l_base, (size_t) layer_bytes);
        qi21_hap_munmap(a_base, (size_t) act_bytes);
        if (kv_base) qi21_hap_munmap(kv_base, (size_t) kv_past_bytes);
        qi21_hap_munmap(rp_base, (size_t) rope_bytes);
        qi21_hap_munmap(md_base, (size_t) mod_bytes);
        return AEE_EBADPARM;
    }

    __fp16 * buf_H     = (__fp16 *) (a_base + 0 * md_bytes);
    __fp16 * buf_Xnorm = (__fp16 *) (a_base + 1 * md_bytes);
    __fp16 * buf_Q     = (__fp16 *) (a_base + 2 * md_bytes);
    __fp16 * buf_K     = (__fp16 *) (a_base + 3 * md_bytes);
    __fp16 * buf_V     = (__fp16 *) (a_base + 4 * md_bytes);
    __fp16 * buf_Proj  = (__fp16 *) (a_base + 5 * md_bytes);
    __fp16 * buf_MlpAct = buf_K; // reuses K + V + Proj (3 * M_pad * D = M_pad * MLP!)
    __fp16 * buf_LoraTmp = (__fp16 *) (a_base + 6 * md_bytes);
    __fp16 * buf_K_out = (flags & QI21_FLAG_NEED_KV_OUT) ? (__fp16 *) (a_base + 6 * md_bytes + lora_bytes) : NULL;
    __fp16 * buf_V_out = buf_K_out ? (buf_K_out + (size_t) M_pad * D) : NULL;

    const float * scale1 = (const float *) (md_base + 0 * D * 4);
    const float * gate1  = (const float *) (md_base + 1 * D * 4);
    const float * scale2 = (const float *) (md_base + 2 * D * 4);
    const float * gate2  = (const float *) (md_base + 3 * D * 4);
    const float * cos_t  = (const float *) (rp_base);
    const float * sin_t  = (const float *) (rp_base + (size_t) M * 64 * 4);
    const __fp16 * K_past = kv_base ? (const __fp16 *) kv_base : NULL;
    const __fp16 * V_past = kv_base ? (const __fp16 *) (kv_base + (size_t) P * D * 2) : NULL;

    static float t_gate1[4096], t_gate2[4096];
    static dma_q_t dq;
    for (uint32_t d = 0; d < D && d < 4096; d++) {
        t_gate1[d] = tanhf(gate1[d]);
        t_gate2[d] = tanhf(gate2[d]);
    }

    const uint32_t eff_nw = ctx->eff_nw;
    if (!ctx->vtcm_held && HAP_compute_res_acquire_cached(ctx->vtcm_rctx, 5000000u) == 0) ctx->vtcm_held = 1;
    qurt_hvx_lock(QURT_HVX_MODE_128B);
    memset(&dq, 0, sizeof(dq));
    memset(prof_us, 0, sizeof(uint64_t) * P_COUNT);
    g_lin_dma_t = g_lin_pack_t = g_lin_deq_t = g_lin_hmx_t = g_lin_unp_t = 0;
    g_fa_kv_t = g_fa_qk_t = g_fa_sm_t = g_fa_pv_t = g_fa_acc_t = 0;

    if (flags & QI21_FLAG_FIRST_LAYER) {
        hex_l2flush(a_base, (size_t) act_bytes);
    } else {
        hex_l2flush(buf_H, (size_t) M * D * 2);
    }
    hex_l2flush(rp_base, (size_t) rope_bytes);
    hex_l2flush(md_base, (size_t) mod_bytes);
    if (kv_base) hex_l2flush(kv_base, (size_t) kv_past_bytes);

    uint64_t t_all0 = now_ticks(), t0;

    const int use_fullk = (ctx->vtcm_acq >= 7800000u && D == 4096u && MLP == 12288u &&
                           (R == 0u || R == 32u) && M >= 32u);
    const int use_ws = (!use_fullk && M_pad >= 1024u && M_pad <= 4096u && ctx->vtcm_acq >= 7500000u &&
                        (D % 512u) == 0u && (MLP % 512u) == 0u && (R == 0u || R == 32u));
    // In fullk mode, buf_Q/K/V are ALL L2-flushed before gate_up; reuse them so buf_Proj needs zero 32MB flush!
    if (use_fullk) buf_MlpAct = buf_Q;

    // 1. LayerNorm + scale1
    t0 = now_ticks();
    g_pool.kind = JOB_LN_MOD;
    g_pool.a = buf_H; g_pool.b = scale1; g_pool.out = buf_Xnorm;
    g_pool.u0 = M; g_pool.u1 = D;
    dispatch_pool(eff_nw);
    if (!use_ws) hex_l2flush(buf_Xnorm, (size_t) M * D * 2);
    prof_us[P_LN1] = ticks_to_us(now_ticks() - t0);

    // 2. Q, K, V
    if (use_fullk) {
        const uint8_t * qkv_wq[3] = { l_base + l_offs[L_TO_Q_Q], l_base + l_offs[L_TO_K_Q], l_base + l_offs[L_TO_V_Q] };
        const uint16_t * qkv_sm[3] = { (const uint16_t *)(l_base + l_offs[L_TO_Q_SM]), (const uint16_t *)(l_base + l_offs[L_TO_K_SM]), (const uint16_t *)(l_base + l_offs[L_TO_V_SM]) };
        const __fp16 * qkv_la[3] = { (const __fp16 *)(l_base + l_offs[L_TO_Q_LA]), (const __fp16 *)(l_base + l_offs[L_TO_K_LA]), (const __fp16 *)(l_base + l_offs[L_TO_V_LA]) };
        const __fp16 * qkv_lb[3] = { (const __fp16 *)(l_base + l_offs[L_TO_Q_LB]), (const __fp16 *)(l_base + l_offs[L_TO_K_LB]), (const __fp16 *)(l_base + l_offs[L_TO_V_LB]) };
        __fp16 * qkv_y[3] = { buf_Q, buf_K, buf_V };
        t0 = now_ticks();
        w4_multi_linear_htp_fullk(ctx, &dq, buf_Xnorm, M, D, D, R, 3u, qkv_wq, qkv_sm, qkv_la, qkv_lb, qkv_y, 4u, eff_nw);
        prof_us[P_QKV] = ticks_to_us(now_ticks() - t0);
        prof_us[P_LORA] = 0;
    } else if (use_ws) {
        t0 = now_ticks();
        g_pool.kind = JOB_PACK_ACT_TILED;
        g_pool.a = buf_Xnorm; g_pool.out = buf_Proj;
        g_pool.u0 = M; g_pool.u1 = D; g_pool.u2 = M_pad;
        dispatch_pool(eff_nw);
        hex_l2flush(buf_Proj, (size_t) M_pad * D * 2u);
        g_lin_pack_t += now_ticks() - t0;

        t0 = now_ticks();
        if (R > 0) lora_stage1_htp_tiled(ctx, &dq, buf_Proj, (const __fp16 *)(l_base + l_offs[L_TO_Q_LA]), buf_LoraTmp, M_pad, D, R, eff_nw);
        prof_us[P_LORA] = ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_ws(ctx, &dq, buf_Proj, buf_Q, l_base + l_offs[L_TO_Q_Q], (const uint16_t *)(l_base + l_offs[L_TO_Q_SM]),
                         buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_Q_LB]), R, M, M_pad, D, D, 4096u, 512u, eff_nw, 0);
        prof_us[P_QKV] = ticks_to_us(now_ticks() - t0);

        t0 = now_ticks();
        if (R > 0) lora_stage1_htp_tiled(ctx, &dq, buf_Proj, (const __fp16 *)(l_base + l_offs[L_TO_K_LA]), buf_LoraTmp, M_pad, D, R, eff_nw);
        prof_us[P_LORA] += ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_ws(ctx, &dq, buf_Proj, buf_K, l_base + l_offs[L_TO_K_Q], (const uint16_t *)(l_base + l_offs[L_TO_K_SM]),
                         buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_K_LB]), R, M, M_pad, D, D, 4096u, 512u, eff_nw, 0);
        prof_us[P_QKV] += ticks_to_us(now_ticks() - t0);

        t0 = now_ticks();
        if (R > 0) lora_stage1_htp_tiled(ctx, &dq, buf_Proj, (const __fp16 *)(l_base + l_offs[L_TO_V_LA]), buf_LoraTmp, M_pad, D, R, eff_nw);
        prof_us[P_LORA] += ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_ws(ctx, &dq, buf_Proj, buf_V, l_base + l_offs[L_TO_V_Q], (const uint16_t *)(l_base + l_offs[L_TO_V_SM]),
                         buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_V_LB]), R, M, M_pad, D, D, 4096u, 512u, eff_nw, 1);
        prof_us[P_QKV] += ticks_to_us(now_ticks() - t0);
    } else {
        t0 = now_ticks();
        if (R > 0) lora_stage1_htp(ctx, &dq, buf_Xnorm, (const __fp16 *)(l_base + l_offs[L_TO_Q_LA]), buf_LoraTmp, M, D, R, eff_nw);
        prof_us[P_LORA] = ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_lora(ctx, &dq, buf_Xnorm, buf_Q, l_base + l_offs[L_TO_Q_Q], (const uint16_t *)(l_base + l_offs[L_TO_Q_SM]),
                           buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_Q_LB]), R, M, D, D, eff_nw, 0);
        prof_us[P_QKV] = ticks_to_us(now_ticks() - t0);

        t0 = now_ticks();
        if (R > 0) lora_stage1_htp(ctx, &dq, buf_Xnorm, (const __fp16 *)(l_base + l_offs[L_TO_K_LA]), buf_LoraTmp, M, D, R, eff_nw);
        prof_us[P_LORA] += ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_lora(ctx, &dq, buf_Xnorm, buf_K, l_base + l_offs[L_TO_K_Q], (const uint16_t *)(l_base + l_offs[L_TO_K_SM]),
                           buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_K_LB]), R, M, D, D, eff_nw, 0);
        prof_us[P_QKV] += ticks_to_us(now_ticks() - t0);

        t0 = now_ticks();
        if (R > 0) lora_stage1_htp(ctx, &dq, buf_Xnorm, (const __fp16 *)(l_base + l_offs[L_TO_V_LA]), buf_LoraTmp, M, D, R, eff_nw);
        prof_us[P_LORA] += ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_lora(ctx, &dq, buf_Xnorm, buf_V, l_base + l_offs[L_TO_V_Q], (const uint16_t *)(l_base + l_offs[L_TO_V_SM]),
                           buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_V_LB]), R, M, D, D, eff_nw, 1);
        prof_us[P_QKV] += ticks_to_us(now_ticks() - t0);
    }

    // 3. RMSNorm + RoPE on Q, K
    t0 = now_ticks();
    g_pool.kind = JOB_RMS_ROPE;
    g_pool.a = l_base + l_offs[L_NORM_Q]; g_pool.b = cos_t; g_pool.c = sin_t; g_pool.out = buf_Q;
    g_pool.u0 = M; g_pool.u1 = H;
    dispatch_pool(eff_nw);
    g_pool.a = l_base + l_offs[L_NORM_K]; g_pool.out = buf_K;
    dispatch_pool(eff_nw);
    hex_l2flush(buf_Q, (size_t) M * D * 2);
    hex_l2flush(buf_K, (size_t) M * D * 2);
    if (flags & QI21_FLAG_NEED_KV_OUT) {
        memcpy(buf_K_out, buf_K, (size_t) M * D * 2);
        memcpy(buf_V_out, buf_V, (size_t) M * D * 2);
        hex_l2flush(buf_K_out, (size_t) M * D * 2);
        hex_l2flush(buf_V_out, (size_t) M * D * 2);
    }
    prof_us[P_QK_NORM_ROPE] = ticks_to_us(now_ticks() - t0);

    if (flags & QI21_FLAG_SKIP_POST_QKV) {
        prof_us[P_TOTAL] = ticks_to_us(now_ticks() - t_all0);
        goto cleanup;
    }

    // 4. HMX FP16 FlashAttention (overwrites buf_Q with Attn out!)
    t0 = now_ticks();
    flash_attn_htp(ctx, &dq, buf_Q, K_past, V_past, buf_K, buf_V, M, P, H, eff_nw, causal, b0s, b0e, b1s, b1e);
    prof_us[P_FLASH_ATTN] = ticks_to_us(now_ticks() - t0);

    // 5. to_out (fused Q4 + LoRA in VTCM!) -> buf_Proj
    if (use_fullk) {
        const uint8_t * o_wq[1] = { l_base + l_offs[L_TO_OUT_Q] };
        const uint16_t * o_sm[1] = { (const uint16_t *)(l_base + l_offs[L_TO_OUT_SM]) };
        const __fp16 * o_la[1] = { (const __fp16 *)(l_base + l_offs[L_TO_OUT_LA]) };
        const __fp16 * o_lb[1] = { (const __fp16 *)(l_base + l_offs[L_TO_OUT_LB]) };
        __fp16 * o_y[1] = { buf_Proj };
        t0 = now_ticks();
        w4_multi_linear_htp_fullk(ctx, &dq, buf_Q, M, D, D, R, 1u, o_wq, o_sm, o_la, o_lb, o_y, 0u, eff_nw);
        prof_us[P_TO_OUT] = ticks_to_us(now_ticks() - t0);
    } else if (use_ws) {
        t0 = now_ticks();
        g_pool.kind = JOB_PACK_ACT_TILED;
        g_pool.a = buf_Q; g_pool.out = buf_K;
        g_pool.u0 = M; g_pool.u1 = D; g_pool.u2 = M_pad;
        dispatch_pool(eff_nw);
        hex_l2flush(buf_K, (size_t) M_pad * D * 2u);
        g_lin_pack_t += now_ticks() - t0;

        t0 = now_ticks();
        if (R > 0) lora_stage1_htp_tiled(ctx, &dq, buf_K, (const __fp16 *)(l_base + l_offs[L_TO_OUT_LA]), buf_LoraTmp, M_pad, D, R, eff_nw);
        prof_us[P_LORA] += ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_ws(ctx, &dq, buf_K, buf_Proj, l_base + l_offs[L_TO_OUT_Q], (const uint16_t *)(l_base + l_offs[L_TO_OUT_SM]),
                         buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_OUT_LB]), R, M, M_pad, D, D, 4096u, 512u, eff_nw, 0);
        prof_us[P_TO_OUT] = ticks_to_us(now_ticks() - t0);
    } else {
        t0 = now_ticks();
        if (R > 0) lora_stage1_htp(ctx, &dq, buf_Q, (const __fp16 *)(l_base + l_offs[L_TO_OUT_LA]), buf_LoraTmp, M, D, R, eff_nw);
        prof_us[P_LORA] += ticks_to_us(now_ticks() - t0);
        t0 = now_ticks();
        w4_linear_htp_lora(ctx, &dq, buf_Q, buf_Proj, l_base + l_offs[L_TO_OUT_Q], (const uint16_t *)(l_base + l_offs[L_TO_OUT_SM]),
                           buf_LoraTmp, (const __fp16 *)(l_base + l_offs[L_TO_OUT_LB]), R, M, D, D, eff_nw, 0);
        prof_us[P_TO_OUT] = ticks_to_us(now_ticks() - t0);
    }

    // 6 + 7. Fused Residual gate 1 + LayerNorm + scale2 (single DDR pass over H!)
    t0 = now_ticks();
    g_pool.kind = JOB_RES_LN_MOD;
    g_pool.a = buf_Proj; g_pool.b = t_gate1; g_pool.c = scale2;
    g_pool.out = buf_H; g_pool.aux = buf_Xnorm;
    g_pool.u0 = M; g_pool.u1 = D;
    dispatch_pool(eff_nw);
    if (!use_ws) hex_l2flush(buf_Xnorm, (size_t) M * D * 2);
    prof_us[P_RES1] = ticks_to_us(now_ticks() - t0);
    prof_us[P_LN2] = 0;

    // 8 + 9. Fused gate_up + in-place tiled SwiGLU -> buf_MlpAct, then mlp_out!
    if (use_fullk) {
        t0 = now_ticks();
        w4_gate_up_swiglu_htp_fullk(ctx, &dq, buf_Xnorm, buf_MlpAct, l_base + l_offs[L_GATE_UP_Q],
                                    (const uint16_t *)(l_base + l_offs[L_GATE_UP_SM]), M, M_pad, MLP, D, eff_nw);
        prof_us[P_GATE_UP_SWIGLU] = ticks_to_us(now_ticks() - t0);

        t0 = now_ticks();
        w4_linear_htp_kc1024_ws(ctx, &dq, buf_MlpAct, buf_Xnorm, l_base + l_offs[L_MLP_OUT_Q],
                                (const uint16_t *)(l_base + l_offs[L_MLP_OUT_SM]), M, M_pad, D, MLP, eff_nw, 0);
        prof_us[P_MLP_OUT] = ticks_to_us(now_ticks() - t0);
    } else if (use_ws) {
        t0 = now_ticks();
        g_pool.kind = JOB_PACK_ACT_TILED;
        g_pool.a = buf_Xnorm; g_pool.out = buf_Q;
        g_pool.u0 = M; g_pool.u1 = D; g_pool.u2 = M_pad;
        dispatch_pool(eff_nw);
        hex_l2flush(buf_Q, (size_t) M_pad * D * 2u);
        g_lin_pack_t += now_ticks() - t0;

        t0 = now_ticks();
        w4_gate_up_swiglu_htp_ws(ctx, &dq, buf_Q, buf_MlpAct, l_base + l_offs[L_GATE_UP_Q],
                                 (const uint16_t *)(l_base + l_offs[L_GATE_UP_SM]), M_pad, MLP, D, eff_nw);
        prof_us[P_GATE_UP_SWIGLU] = ticks_to_us(now_ticks() - t0);

        t0 = now_ticks();
        w4_linear_htp_ws(ctx, &dq, buf_MlpAct, buf_Xnorm, l_base + l_offs[L_MLP_OUT_Q],
                         (const uint16_t *)(l_base + l_offs[L_MLP_OUT_SM]), NULL, NULL, 0u,
                         M, M_pad, D, MLP, 2048u, 1024u, eff_nw, 0);
        prof_us[P_MLP_OUT] = ticks_to_us(now_ticks() - t0);
    } else {
        t0 = now_ticks();
        w4_gate_up_swiglu_htp(ctx, &dq, buf_Xnorm, buf_MlpAct, l_base + l_offs[L_GATE_UP_Q], (const uint16_t *)(l_base + l_offs[L_GATE_UP_SM]), M, MLP, D, eff_nw);
        prof_us[P_GATE_UP_SWIGLU] = ticks_to_us(now_ticks() - t0);

        t0 = now_ticks();
        w4_linear_htp(ctx, &dq, buf_MlpAct, buf_Xnorm, l_base + l_offs[L_MLP_OUT_Q], (const uint16_t *)(l_base + l_offs[L_MLP_OUT_SM]), M, D, MLP, eff_nw, 0);
        prof_us[P_MLP_OUT] = ticks_to_us(now_ticks() - t0);
    }

    // 10. Residual gate 2: H += tanh(gate2) * Xnorm
    t0 = now_ticks();
    g_pool.kind = JOB_RES_GATE;
    g_pool.a = buf_Xnorm; g_pool.b = t_gate2; g_pool.out = buf_H;
    g_pool.u0 = M; g_pool.u1 = D;
    dispatch_pool(eff_nw);
    hex_l2flush(buf_H, (size_t) M * D * 2);
    prof_us[P_RES2] = ticks_to_us(now_ticks() - t0);

    prof_us[P_TOTAL] = ticks_to_us(now_ticks() - t_all0);
    if (prof_usLen >= 22) {
        prof_us[12] = ticks_to_us(g_lin_dma_t);
        prof_us[13] = ticks_to_us(g_lin_pack_t);
        prof_us[14] = ticks_to_us(g_lin_deq_t);
        prof_us[15] = ticks_to_us(g_lin_hmx_t);
        prof_us[16] = ticks_to_us(g_lin_unp_t);
        prof_us[17] = ticks_to_us(g_fa_kv_t);
        prof_us[18] = ticks_to_us(g_fa_qk_t);
        prof_us[19] = ticks_to_us(g_fa_sm_t);
        prof_us[20] = ticks_to_us(g_fa_pv_t);
        prof_us[21] = ticks_to_us(g_fa_acc_t);
    }

cleanup:
    qurt_hvx_unlock();
    unlock_res(ctx);
    qi21_hap_munmap(l_base, (size_t) layer_bytes);
    qi21_hap_munmap(a_base, (size_t) act_bytes);
    if (kv_base) qi21_hap_munmap(kv_base, (size_t) kv_past_bytes);
    qi21_hap_munmap(rp_base, (size_t) rope_bytes);
    qi21_hap_munmap(md_base, (size_t) mod_bytes);
    return AEE_SUCCESS;
}
