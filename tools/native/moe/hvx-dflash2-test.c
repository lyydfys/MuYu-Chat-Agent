// Hexagon simulator only. Use the actual unfused kernels as the oracle.
// The transport is a deferred DMA queue and an intentionally reversed
// worker schedule. No device, model, or timing data is involved.
#include "binary-ops.c"
#include "repeat-ops.c"
#include <stdio.h>
#include <stdlib.h>

static void require(bool pass, const char * what) {
    if (!pass) {
        printf("FAILED: %s\n", what);
        exit(1);
    }
}

struct copy_task { dma_data addr; size_t ds, ss, width, rows; };
static struct copy_task pending[4];
static unsigned count, visits;
static bool enqueue(dma_queue_t q, dma_data addr, size_t ds, size_t ss, size_t width, size_t rows) {
    (void) q;
    require(count < 4, "DMA depth");
    pending[count++] = (struct copy_task){addr, ds, ss, width, rows};
    ++visits;
    return true;
}
static void finish(dma_queue_t q) {
    (void) q;
    while (count) {
        struct copy_task t = pending[--count];
        for (size_t i = 0; i < t.rows; ++i)
            memcpy((void *) (uintptr_t) (t.addr.dst + t.ds * i),
                   (const void *) (uintptr_t) (t.addr.src + t.ss * i), t.width);
    }
}
static bool schedule(work_queue_t q, work_queue_func_t fn, void * data, unsigned n) {
    (void) q;
    struct htp_thread_trace trace = {0};
    htp_thread_t thread = {.trace = &trace};
    require(!count, "read completion before compute");
    for (unsigned i = n; i-- > 0;) fn(&thread, n, i, data);
    return true;
}

#define work_queue_run schedule
#define dma_queue_push enqueue
#define dma_queue_flush finish
#include "dflash2-conv.c"

#define ALIGN __attribute__((aligned(128)))
#define MAX_H 3072
#define MAX_G (MAX_H / 16)
#define MAX_T 8
static ALIGN struct htp_context ctx;
static ALIGN uint8_t scratch[324 * 1024 + 128];
static ALIGN uint8_t x[MAX_T * MAX_H * 4], dyn[MAX_T * 4 * MAX_G * 4], base[4 * MAX_H * 4], residual[MAX_T * MAX_H * 4];
static ALIGN uint8_t dest[MAX_T * MAX_H * 4 + 128], expected[MAX_T * MAX_H * 4];
static ALIGN uint8_t zero[MAX_H * 4], spread[MAX_H * 4], repeated[MAX_H * 4], weights[MAX_H * 4], terms[2][MAX_H * 4], sum[MAX_H * 4];
static struct htp_tensor t[5];
static unsigned cases;

typedef void (*binary_fn)(uint8_t *, const uint8_t *, const uint8_t *, uint32_t);
#define OPS(name) { hvx_##name##_f16_aaa, binary_##name##_f16_f16_f32, \
    binary_##name##_f16_f32_f16, binary_##name##_f16_f32_f32, \
    binary_##name##_f32_f16_f16, binary_##name##_f32_f16_f32, \
    binary_##name##_f32_f32_f16, hvx_##name##_f32_aaa }
static binary_fn add[] = OPS(add);
static binary_fn mul[] = OPS(mul);

static unsigned key(unsigned a, unsigned b, unsigned d) {
    return (a == 4 ? 4 : 0) | (b == 4 ? 2 : 0) | (d == 4);
}

static void reference(unsigned h, unsigned rows, unsigned block, unsigned side, unsigned flags) {
    const unsigned g = h / 16;
    const unsigned xb = t[0].nb[0], db = t[1].nb[0], rb = t[3].nb[0], yb = t[4].nb[0];
    const unsigned cb = (flags & HTP_DF_REPEAT_F16) ? 2 : 4;
    const unsigned wb = (flags & HTP_DF_WEIGHT_F16) ? 2 : 4;
    const unsigned mb = (flags & HTP_DF_MUL_F16) ? 2 : 4;
    const unsigned sb = (flags & HTP_DF_SUM_F16) ? 2 : 4;
    for (unsigned row = 0; row < rows; ++row) {
        for (unsigned tap = 0; tap < 2; ++tap) {
            const uint8_t * coeff = dyn + db * g * (row * 4 + 2 * side + tap);
            for (unsigned c = 0; c < h; ++c) {
                if (db == 2) ((uint16_t *) spread)[c] = ((const uint16_t *) coeff)[c / 16];
                else ((uint32_t *) spread)[c] = ((const uint32_t *) coeff)[c / 16];
            }
            if (db == 4 && cb == 2) repeat_row_f32_to_f16_a(repeated, spread, h);
            else memcpy(repeated, spread, cb * h);
            add[key(cb, 4, wb)](weights, repeated, base + (side * 2 + tap) * h * 4, h);
            const uint8_t * values = tap && row % block == 0 ? zero : x + (row - tap) * h * xb;
            mul[key(wb, xb, mb)](terms[tap], weights, values, h);
        }
        add[key(mb, mb, sb)](sum, terms[0], terms[1], h);
        if (flags & HTP_DF_RESIDUAL)
            add[key(sb, rb, yb)](expected + row * h * yb, sum, residual + row * h * rb, h);
        else memcpy(expected + row * h * yb, sum, h * yb);
    }
}

static unsigned rng = 20261220u;
static void tensor(int i, void * ptr, unsigned a, unsigned b, unsigned c, bool fp16) {
    struct htp_tensor * v = &t[i];
    v->data = (uintptr_t) ptr;
    v->type = fp16 ? HTP_TYPE_F16 : HTP_TYPE_F32;
    v->ne[0] = a; v->ne[1] = b; v->ne[2] = c; v->ne[3] = 1;
    v->nb[0] = fp16 ? 2 : 4;
    for (unsigned j = 1; j < 4; ++j) v->nb[j] = v->nb[j - 1] * v->ne[j - 1];
    v->size = v->nb[3];
    if (i == 4) return;
    for (unsigned j = 0; j < a * b * c; ++j) {
        rng = rng * 1664525u + 1013904223u;
        float value = (float) (int32_t) rng * 0x1p-30f;
        if ((j & 127u) == 37u) value = -0.0f;
        if (!fp16 && (i == 1 || i == 2) && j % 509 == 71) value = 66000.f;
        if (fp16) ((__fp16 *) ptr)[j] = (__fp16) value;
        else ((float *) ptr)[j] = value;
    }
}

static void run(unsigned h, unsigned rows, unsigned block, unsigned side, unsigned flags,
                bool x16, bool d16, bool r16, bool y16, unsigned inplace) {
    const unsigned g = h / 16;
    const bool res = flags & HTP_DF_RESIDUAL;
    struct htp_ops_context * op = &ctx.octx;
    memset(op, 0, sizeof(*op));
    tensor(0, x, h, rows, 1, x16);
    tensor(1, dyn, 4 * g, rows, 1, d16);
    tensor(2, base, h, 2, 2, false);
    tensor(3, residual, h, rows, 1, r16);
    uint8_t * actual = inplace == 1 ? x : inplace == 2 ? residual : dest;
    tensor(4, actual, h, rows, 1, y16);
    memset(scratch, 0xa5, sizeof(scratch));
    memset(dest, 0x6b, sizeof(dest));
    ctx.vtcm_base = scratch;
    ctx.vtcm_size = sizeof(scratch) - 128;
    ctx.n_hvx = HTP_MAX_NHVX;
    op->ctx = &ctx;
    op->n_hvx = 1 + cases % HTP_MAX_NHVX;
    op->src[0] = t; op->src[1] = t + 1; op->src[2] = t + 2; op->src[3] = res ? t + 3 : NULL;
    op->dsts[0] = t + 4;
    struct htp_dflash2_params p = {HTP_VERIFY_GROUP_VERSION, block, side, flags};
    memcpy(op->kernel_params, &p, sizeof(p));
    reference(h, rows, block, side, flags);
    visits = 0;
    require(op_dflash2_conv(op) == HTP_STATUS_OK, "dedicated HTP op");
    require(!count && visits == (res ? 5 : 4), "completed DMA");
    if (memcmp(actual, expected, t[4].size)) {
        unsigned k = 0;
        while (k < t[4].size && actual[k] == expected[k]) ++k;
        printf("case %u h=%u rows=%u block=%u side=%u flags=%u byte=%u got=%u want=%u\n",
               cases, h, rows, block, side, flags, k, actual[k], expected[k]);
        exit(2);
    }
    for (unsigned i = 0; i < 128; ++i) {
        require(scratch[sizeof(scratch) - 128 + i] == 0xa5, "VTCM guard");
        if (!inplace) require(dest[t[4].size + i] == 0x6b, "output guard");
    }
    ++cases;
}

static void guards(void) {
    struct htp_ops_context * op = &ctx.octx;
    visits = 0;
    ctx.vtcm_size = 1024;
    require(op_dflash2_conv(op) == HTP_STATUS_VTCM_TOO_SMALL, "VTCM guard");
    ctx.vtcm_size = sizeof(scratch) - 128;
    --t[1].size;
    require(op_dflash2_conv(op) == HTP_STATUS_INVAL_PARAMS, "truncated descriptor");
    ++t[1].size;
    t[2].flags |= HTP_TENSOR_TILED;
    require(op_dflash2_conv(op) == HTP_STATUS_INVAL_PARAMS, "tiled base");
    t[2].flags = 0;
    --op->kernel_params[0];
    require(op_dflash2_conv(op) == HTP_STATUS_INVAL_PARAMS, "old protocol");
    ++op->kernel_params[0];
    op->kernel_params[1] = 3;
    require(op_dflash2_conv(op) == HTP_STATUS_INVAL_PARAMS, "partial block");
    op->kernel_params[1] = 8;
    t[0].ne[0] = 2000;
    require(op_dflash2_conv(op) == HTP_STATUS_INVAL_PARAMS, "unaligned channels");
    t[0].ne[0] = 3072;
    require(!visits && !count, "invalid descriptors never read");
}

int main(void) {
    for (unsigned rows = 2; rows <= 8; ++rows) {
        for (unsigned variant = 0; variant < 3; ++variant) {
            const unsigned side = variant != 0, r = variant == 2 ? HTP_DF_RESIDUAL : 0;
            run(2048, rows, rows, side, r, false, false, false, false, 0);
            run(2048, rows, rows, side, 31 | r, true, true, true, true, variant == 2 ? 2 : 1);
        }
    }
    run(2048, 8, 4, 0, 31, false, false, false, true, 0);
    run(2048, 8, 2, 1, 31 | HTP_DF_RESIDUAL, true, false, false, false, 0);
    run(2048, 8, 4, 1, 7 | HTP_DF_RESIDUAL, false, true, false, false, 0);
    run(2048, 8, 8, 1, 1 | HTP_DF_RESIDUAL, true, true, true, false, 0);
    run(2048, 8, 8, 1, 15 | HTP_DF_RESIDUAL, true, true, true, false, 0);
    run(2048, 8, 8, 1, HTP_DF_RESIDUAL, false, false, false, false, 2);
    for (unsigned variant = 0; variant < 3; ++variant) {
        const unsigned side = variant != 0, r = variant == 2 ? HTP_DF_RESIDUAL : 0;
        run(3072, 8, 8, side, r, false, false, false, false, 0);
        run(3072, 8, 8, side, 31 | r, true, true, true, true, variant == 2 ? 2 : 1);
    }
    run(3072, 8, 4, 0, 31, false, false, false, true, 0);
    run(3072, 8, 2, 1, 31 | HTP_DF_RESIDUAL, true, false, false, false, 0);
    run(3072, 8, 8, 1, 15 | HTP_DF_RESIDUAL, true, true, true, false, 0);
    run(3072, 8, 8, 1, HTP_DF_RESIDUAL, false, false, false, false, 2);
    guards();
    printf("DFlash2 exact=%u guards=6\n", cases);
    return 0;
}
