#pragma once
namespace qi21 {
static const char* kQi21KernelsCl = R"QI21CL(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#ifdef cl_khr_subgroups
#pragma OPENCL EXTENSION cl_khr_subgroups : enable
#endif

// -----------------------------------------------------------------------------
// 1. Zero-spill Register-Tiled 4x4 W4A16 GEMM (Adreno hardware mad() f16):
//    Y[M, N] = X[M, K] @ W_q4^T   (ZERO local mem, ZERO barriers!)
//    Wq  : uint4 [K/32, N]  (each uint4 = 32 x 4-bit unsigned ints in [0..15])
//    Wsm : half2 [K/32, N]  (scale, minv) where w = scale * q - minv
//    Algebraic trick: sum(x * (scale*q - minv)) = scale*sum(x*q) - minv*sum(x)
// -----------------------------------------------------------------------------
#define QI21_STEP_WORD(u0, u1, u2, u3, c_base) \
    { \
        const half4 x0a = X4[r0 * K4 + (c_base)]; \
        const half4 x1a = X4[r1 * K4 + (c_base)]; \
        const half4 x2a = X4[r2 * K4 + (c_base)]; \
        const half4 x3a = X4[r3 * K4 + (c_base)]; \
        s0 += (x0a.x + x0a.y) + (x0a.z + x0a.w); \
        s1 += (x1a.x + x1a.y) + (x1a.z + x1a.w); \
        s2 += (x2a.x + x2a.y) + (x2a.z + x2a.w); \
        s3 += (x3a.x + x3a.y) + (x3a.z + x3a.w); \
        half4 w; \
        w = (half4)((half)((u0) & 15u), (half)((u1) & 15u), (half)((u2) & 15u), (half)((u3) & 15u)); \
        d0 = mad((half4)(x0a.x), w, d0); d1 = mad((half4)(x1a.x), w, d1); d2 = mad((half4)(x2a.x), w, d2); d3 = mad((half4)(x3a.x), w, d3); \
        w = (half4)((half)(((u0) >> 4) & 15u), (half)(((u1) >> 4) & 15u), (half)(((u2) >> 4) & 15u), (half)(((u3) >> 4) & 15u)); \
        d0 = mad((half4)(x0a.y), w, d0); d1 = mad((half4)(x1a.y), w, d1); d2 = mad((half4)(x2a.y), w, d2); d3 = mad((half4)(x3a.y), w, d3); \
        w = (half4)((half)(((u0) >> 8) & 15u), (half)(((u1) >> 8) & 15u), (half)(((u2) >> 8) & 15u), (half)(((u3) >> 8) & 15u)); \
        d0 = mad((half4)(x0a.z), w, d0); d1 = mad((half4)(x1a.z), w, d1); d2 = mad((half4)(x2a.z), w, d2); d3 = mad((half4)(x3a.z), w, d3); \
        w = (half4)((half)(((u0) >> 12) & 15u), (half)(((u1) >> 12) & 15u), (half)(((u2) >> 12) & 15u), (half)(((u3) >> 12) & 15u)); \
        d0 = mad((half4)(x0a.w), w, d0); d1 = mad((half4)(x1a.w), w, d1); d2 = mad((half4)(x2a.w), w, d2); d3 = mad((half4)(x3a.w), w, d3); \
        const half4 x0b = X4[r0 * K4 + (c_base) + 1]; \
        const half4 x1b = X4[r1 * K4 + (c_base) + 1]; \
        const half4 x2b = X4[r2 * K4 + (c_base) + 1]; \
        const half4 x3b = X4[r3 * K4 + (c_base) + 1]; \
        s0 += (x0b.x + x0b.y) + (x0b.z + x0b.w); \
        s1 += (x1b.x + x1b.y) + (x1b.z + x1b.w); \
        s2 += (x2b.x + x2b.y) + (x2b.z + x2b.w); \
        s3 += (x3b.x + x3b.y) + (x3b.z + x3b.w); \
        w = (half4)((half)(((u0) >> 16) & 15u), (half)(((u1) >> 16) & 15u), (half)(((u2) >> 16) & 15u), (half)(((u3) >> 16) & 15u)); \
        d0 = mad((half4)(x0b.x), w, d0); d1 = mad((half4)(x1b.x), w, d1); d2 = mad((half4)(x2b.x), w, d2); d3 = mad((half4)(x3b.x), w, d3); \
        w = (half4)((half)(((u0) >> 20) & 15u), (half)(((u1) >> 20) & 15u), (half)(((u2) >> 20) & 15u), (half)(((u3) >> 20) & 15u)); \
        d0 = mad((half4)(x0b.y), w, d0); d1 = mad((half4)(x1b.y), w, d1); d2 = mad((half4)(x2b.y), w, d2); d3 = mad((half4)(x3b.y), w, d3); \
        w = (half4)((half)(((u0) >> 24) & 15u), (half)(((u1) >> 24) & 15u), (half)(((u2) >> 24) & 15u), (half)(((u3) >> 24) & 15u)); \
        d0 = mad((half4)(x0b.z), w, d0); d1 = mad((half4)(x1b.z), w, d1); d2 = mad((half4)(x2b.z), w, d2); d3 = mad((half4)(x3b.z), w, d3); \
        w = (half4)((half)(((u0) >> 28) & 15u), (half)(((u1) >> 28) & 15u), (half)(((u2) >> 28) & 15u), (half)(((u3) >> 28) & 15u)); \
        d0 = mad((half4)(x0b.w), w, d0); d1 = mad((half4)(x1b.w), w, d1); d2 = mad((half4)(x2b.w), w, d2); d3 = mad((half4)(x3b.w), w, d3); \
    }

__kernel void gemm_q4_w4a16(
    __global const half4* restrict X4,
    __global const uint4* restrict Wq,
    const uint q_off_u4,
    __global const half2* restrict Wsm,
    const uint sm_off_h2,
    __global half* restrict Y,
    const int M,
    const int N,
    const int K)
{
    const int n0 = get_global_id(0) << 2;
    const int m0 = get_global_id(1) << 2;
    if (n0 >= N || m0 >= M) return;

    const int K4 = K >> 2;
    const int nblocks = K >> 5;
    const int r0 = m0;
    const int r1 = min(m0 + 1, M - 1);
    const int r2 = min(m0 + 2, M - 1);
    const int r3 = min(m0 + 3, M - 1);

    float4 acc0 = 0.0f, acc1 = 0.0f, acc2 = 0.0f, acc3 = 0.0f;

    __global const uint4* Wsm4 = (__global const uint4*)(Wsm + sm_off_h2);

    for (int kb = 0; kb < nblocks; ++kb) {
        const uint wbase = (uint)kb * (uint)N + (uint)n0;
        // Single coalesced 128-bit load avoids an Adreno 830 OpenCL 3.0 compiler
        // miscompilation when loading 4 consecutive half2 elements (n0+2, n0+3).
        const uint4 sm_raw = Wsm4[wbase >> 2];
        const half2 sm0 = as_half2(sm_raw.x);
        const half2 sm1 = as_half2(sm_raw.y);
        const half2 sm2 = as_half2(sm_raw.z);
        const half2 sm3 = as_half2(sm_raw.w);
        const float4 sc = (float4)((float)sm0.x, (float)sm1.x, (float)sm2.x, (float)sm3.x);
        const float4 mn = (float4)((float)sm0.y, (float)sm1.y, (float)sm2.y, (float)sm3.y);

        const uint4 q0 = Wq[q_off_u4 + wbase + 0];
        const uint4 q1 = Wq[q_off_u4 + wbase + 1];
        const uint4 q2 = Wq[q_off_u4 + wbase + 2];
        const uint4 q3 = Wq[q_off_u4 + wbase + 3];

        half4 d0 = (half4)(0.0h), d1 = (half4)(0.0h), d2 = (half4)(0.0h), d3 = (half4)(0.0h);
        half s0 = 0.0h, s1 = 0.0h, s2 = 0.0h, s3 = 0.0h;

        const int bx = kb << 3;
        QI21_STEP_WORD(q0.x, q1.x, q2.x, q3.x, bx + 0);
        QI21_STEP_WORD(q0.y, q1.y, q2.y, q3.y, bx + 2);
        QI21_STEP_WORD(q0.z, q1.z, q2.z, q3.z, bx + 4);
        QI21_STEP_WORD(q0.w, q1.w, q2.w, q3.w, bx + 6);

        acc0 = mad(sc, convert_float4(d0), mad(-mn, (float4)((float)s0), acc0));
        acc1 = mad(sc, convert_float4(d1), mad(-mn, (float4)((float)s1), acc1));
        acc2 = mad(sc, convert_float4(d2), mad(-mn, (float4)((float)s2), acc2));
        acc3 = mad(sc, convert_float4(d3), mad(-mn, (float4)((float)s3), acc3));
    }

    if (m0 + 0 < M) vstore4(convert_half4(acc0), 0, Y + (ulong)(m0 + 0) * N + n0);
    if (m0 + 1 < M) vstore4(convert_half4(acc1), 0, Y + (ulong)(m0 + 1) * N + n0);
    if (m0 + 2 < M) vstore4(convert_half4(acc2), 0, Y + (ulong)(m0 + 2) * N + n0);
    if (m0 + 3 < M) vstore4(convert_half4(acc3), 0, Y + (ulong)(m0 + 3) * N + n0);
}

// -----------------------------------------------------------------------------
// 1b. Zero-spill Register-Tiled 4x4 W8A16 GEMM (Adreno hardware mad() f16):
//     Y[M, N] = X[M, K] @ W_q8^T
//     Wq  : uint4 [K/32, N, 2]  (each 2 uint4s = 32 x int8 signed weights)
//     Wsm : half2 [K/32, N]     (.x = scale, .y = 0)
// -----------------------------------------------------------------------------
#define QI21_STEP_Q8_WORD(u0, u1, u2, u3, cb) \
    { \
        const half4 x0 = X4[r0 * K4 + (cb)] * (half4)(0.0078125h); \
        const half4 x1 = X4[r1 * K4 + (cb)] * (half4)(0.0078125h); \
        const half4 x2 = X4[r2 * K4 + (cb)] * (half4)(0.0078125h); \
        const half4 x3 = X4[r3 * K4 + (cb)] * (half4)(0.0078125h); \
        half4 w; \
        w = (half4)((half)(char)((u0) & 255u), (half)(char)((u1) & 255u), (half)(char)((u2) & 255u), (half)(char)((u3) & 255u)); \
        d0 = mad((half4)(x0.x), w, d0); d1 = mad((half4)(x1.x), w, d1); d2 = mad((half4)(x2.x), w, d2); d3 = mad((half4)(x3.x), w, d3); \
        w = (half4)((half)(char)(((u0) >> 8) & 255u), (half)(char)(((u1) >> 8) & 255u), (half)(char)(((u2) >> 8) & 255u), (half)(char)(((u3) >> 8) & 255u)); \
        d0 = mad((half4)(x0.y), w, d0); d1 = mad((half4)(x1.y), w, d1); d2 = mad((half4)(x2.y), w, d2); d3 = mad((half4)(x3.y), w, d3); \
        w = (half4)((half)(char)(((u0) >> 16) & 255u), (half)(char)(((u1) >> 16) & 255u), (half)(char)(((u2) >> 16) & 255u), (half)(char)(((u3) >> 16) & 255u)); \
        d0 = mad((half4)(x0.z), w, d0); d1 = mad((half4)(x1.z), w, d1); d2 = mad((half4)(x2.z), w, d2); d3 = mad((half4)(x3.z), w, d3); \
        w = (half4)((half)(char)(((u0) >> 24) & 255u), (half)(char)(((u1) >> 24) & 255u), (half)(char)(((u2) >> 24) & 255u), (half)(char)(((u3) >> 24) & 255u)); \
        d0 = mad((half4)(x0.w), w, d0); d1 = mad((half4)(x1.w), w, d1); d2 = mad((half4)(x2.w), w, d2); d3 = mad((half4)(x3.w), w, d3); \
    }

__kernel void gemm_q8_w8a16(
    __global const half4* restrict X4,
    __global const uint4* restrict Wq,
    const uint q_off_u4,
    __global const half2* restrict Wsm,
    const uint sm_off_h2,
    __global half* restrict Y,
    const int M,
    const int N,
    const int K)
{
    const int n0 = get_global_id(0) << 2;
    const int m0 = get_global_id(1) << 2;
    if (n0 >= N || m0 >= M) return;

    const int K4 = K >> 2;
    const int nblocks = K >> 5;
    const int r0 = m0;
    const int r1 = min(m0 + 1, M - 1);
    const int r2 = min(m0 + 2, M - 1);
    const int r3 = min(m0 + 3, M - 1);

    float4 acc0 = 0.0f, acc1 = 0.0f, acc2 = 0.0f, acc3 = 0.0f;

    __global const uint4* Wsm4 = (__global const uint4*)(Wsm + sm_off_h2);

    for (int kb = 0; kb < nblocks; ++kb) {
        const uint wbase = (uint)kb * (uint)N + (uint)n0;
        // Single coalesced 128-bit load avoids the Adreno 830 OpenCL 3.0 half2[2..3] miscompilation.
        const uint4 sm_raw = Wsm4[wbase >> 2];
        const float4 sc = (float4)(
            (float)as_half2(sm_raw.x).x,
            (float)as_half2(sm_raw.y).x,
            (float)as_half2(sm_raw.z).x,
            (float)as_half2(sm_raw.w).x) * 128.0f;

        const uint qb = q_off_u4 + wbase * 2u;
        const uint4 a0 = Wq[qb + 0], b0 = Wq[qb + 1];
        const uint4 a1 = Wq[qb + 2], b1 = Wq[qb + 3];
        const uint4 a2 = Wq[qb + 4], b2 = Wq[qb + 5];
        const uint4 a3 = Wq[qb + 6], b3 = Wq[qb + 7];

        half4 d0 = (half4)(0.0h), d1 = (half4)(0.0h), d2 = (half4)(0.0h), d3 = (half4)(0.0h);
        const int bx = kb << 3;
        QI21_STEP_Q8_WORD(a0.x, a1.x, a2.x, a3.x, bx + 0);
        QI21_STEP_Q8_WORD(a0.y, a1.y, a2.y, a3.y, bx + 1);
        QI21_STEP_Q8_WORD(a0.z, a1.z, a2.z, a3.z, bx + 2);
        QI21_STEP_Q8_WORD(a0.w, a1.w, a2.w, a3.w, bx + 3);
        QI21_STEP_Q8_WORD(b0.x, b1.x, b2.x, b3.x, bx + 4);
        QI21_STEP_Q8_WORD(b0.y, b1.y, b2.y, b3.y, bx + 5);
        QI21_STEP_Q8_WORD(b0.z, b1.z, b2.z, b3.z, bx + 6);
        QI21_STEP_Q8_WORD(b0.w, b1.w, b2.w, b3.w, bx + 7);

        acc0 = mad(sc, convert_float4(d0), acc0);
        acc1 = mad(sc, convert_float4(d1), acc1);
        acc2 = mad(sc, convert_float4(d2), acc2);
        acc3 = mad(sc, convert_float4(d3), acc3);
    }

    if (m0 + 0 < M) vstore4(convert_half4(acc0), 0, Y + (ulong)(m0 + 0) * N + n0);
    if (m0 + 1 < M) vstore4(convert_half4(acc1), 0, Y + (ulong)(m0 + 1) * N + n0);
    if (m0 + 2 < M) vstore4(convert_half4(acc2), 0, Y + (ulong)(m0 + 2) * N + n0);
    if (m0 + 3 < M) vstore4(convert_half4(acc3), 0, Y + (ulong)(m0 + 3) * N + n0);
}

// -----------------------------------------------------------------------------
// 2. Register-Tiled 4x4 FP16 GEMM (Adreno hardware mad() f16):
//    Y[M, N] = (add ? Y[M, N] : 0) + X[M, K] @ W[N, K]^T
//    Used for LoRA rank-32 A/B branches, txt_in, img_in, proj_out.
// -----------------------------------------------------------------------------
__kernel void gemm_fp16(
    __global const half4* restrict X4,
    __global const uchar* restrict w_blob,
    const ulong w_off,
    __global half* restrict Y,
    const int M,
    const int N,
    const int K,
    const int add_to_y)
{
    const int n0 = get_global_id(0) << 2;
    const int m0 = get_global_id(1) << 2;
    if (n0 >= N || m0 >= M) return;

    const int K4 = K >> 2;
    __global const half4* W4 = (__global const half4*)(w_blob + w_off);

    const int r0 = m0;
    const int r1 = min(m0 + 1, M - 1);
    const int r2 = min(m0 + 2, M - 1);
    const int r3 = min(m0 + 3, M - 1);
    const int c0 = n0;
    const int c1 = min(n0 + 1, N - 1);
    const int c2 = min(n0 + 2, N - 1);
    const int c3 = min(n0 + 3, N - 1);

    float4 acc0 = 0.0f, acc1 = 0.0f, acc2 = 0.0f, acc3 = 0.0f;

    for (int k = 0; k < K4; ++k) {
        const half4 x0 = X4[r0 * K4 + k];
        const half4 x1 = X4[r1 * K4 + k];
        const half4 x2 = X4[r2 * K4 + k];
        const half4 x3 = X4[r3 * K4 + k];

        const half4 w0 = W4[c0 * K4 + k];
        const half4 w1 = W4[c1 * K4 + k];
        const half4 w2 = W4[c2 * K4 + k];
        const half4 w3 = W4[c3 * K4 + k];

        half4 wt0 = (half4)(w0.x, w1.x, w2.x, w3.x);
        half4 wt1 = (half4)(w0.y, w1.y, w2.y, w3.y);
        half4 wt2 = (half4)(w0.z, w1.z, w2.z, w3.z);
        half4 wt3 = (half4)(w0.w, w1.w, w2.w, w3.w);

        half4 d0 = mad((half4)(x0.x), wt0, mad((half4)(x0.y), wt1, mad((half4)(x0.z), wt2, (half4)(x0.w) * wt3)));
        half4 d1 = mad((half4)(x1.x), wt0, mad((half4)(x1.y), wt1, mad((half4)(x1.z), wt2, (half4)(x1.w) * wt3)));
        half4 d2 = mad((half4)(x2.x), wt0, mad((half4)(x2.y), wt1, mad((half4)(x2.z), wt2, (half4)(x2.w) * wt3)));
        half4 d3 = mad((half4)(x3.x), wt0, mad((half4)(x3.y), wt1, mad((half4)(x3.z), wt2, (half4)(x3.w) * wt3)));

        acc0 += convert_float4(d0);
        acc1 += convert_float4(d1);
        acc2 += convert_float4(d2);
        acc3 += convert_float4(d3);
    }

    if (add_to_y) {
        if (m0 + 0 < M) vstore4(convert_half4(acc0 + convert_float4(vload4(0, Y + (ulong)(m0 + 0) * N + n0))), 0, Y + (ulong)(m0 + 0) * N + n0);
        if (m0 + 1 < M) vstore4(convert_half4(acc1 + convert_float4(vload4(0, Y + (ulong)(m0 + 1) * N + n0))), 0, Y + (ulong)(m0 + 1) * N + n0);
        if (m0 + 2 < M) vstore4(convert_half4(acc2 + convert_float4(vload4(0, Y + (ulong)(m0 + 2) * N + n0))), 0, Y + (ulong)(m0 + 2) * N + n0);
        if (m0 + 3 < M) vstore4(convert_half4(acc3 + convert_float4(vload4(0, Y + (ulong)(m0 + 3) * N + n0))), 0, Y + (ulong)(m0 + 3) * N + n0);
    } else {
        if (m0 + 0 < M) vstore4(convert_half4(acc0), 0, Y + (ulong)(m0 + 0) * N + n0);
        if (m0 + 1 < M) vstore4(convert_half4(acc1), 0, Y + (ulong)(m0 + 1) * N + n0);
        if (m0 + 2 < M) vstore4(convert_half4(acc2), 0, Y + (ulong)(m0 + 2) * N + n0);
        if (m0 + 3 < M) vstore4(convert_half4(acc3), 0, Y + (ulong)(m0 + 3) * N + n0);
    }
}

// -----------------------------------------------------------------------------
// 3. Fused LayerNorm + AdaLN modulation:
//    out[m, d] = ((h[m, d] - mean) * rsqrt(var + eps)) * (1 + scale[d])
//    1 workgroup (128 threads) per row m.
// -----------------------------------------------------------------------------
__kernel void layernorm_mod(
    __global const half* restrict H,
    __global const float* restrict scale,
    __global half* restrict Out,
    const int M,
    const int D)
{
    const int m = get_group_id(0);
    const int lid = get_local_id(0);
    if (m >= M) return;

    __local float s_sum[128];
    __local float s_sq[128];

    __global const half* hp = H + (ulong)m * D;
    float sum = 0.0f;
    float sq = 0.0f;
    for (int d = lid; d < D; d += 128) {
        float v = (float)hp[d];
        sum += v;
        sq += v * v;
    }
    s_sum[lid] = sum;
    s_sq[lid] = sq;
    barrier(CLK_LOCAL_MEM_FENCE);

    for (int stride = 64; stride > 0; stride >>= 1) {
        if (lid < stride) {
            s_sum[lid] += s_sum[lid + stride];
            s_sq[lid] += s_sq[lid + stride];
        }
        barrier(CLK_LOCAL_MEM_FENCE);
    }

    const float mean = s_sum[0] / (float)D;
    const float var = fmax(s_sq[0] / (float)D - mean * mean, 0.0f);
    const float inv_std = rsqrt(var + 1e-6f);

    __global half* op = Out + (ulong)m * D;
    for (int d = lid; d < D; d += 128) {
        float norm = ((float)hp[d] - mean) * inv_std;
        op[d] = (half)(norm * (1.0f + scale[d]));
    }
}

// -----------------------------------------------------------------------------
// 4. Fused RMSNorm + Interleaved Complex RoPE (in-place on Q or K):
//    X: half [N, HEADS, 128], W: float [128] (at blob + w_off)
//    cos_tab / sin_tab: float [N, 64]
//    1 workgroup (64 threads) per (n, head); thread t handles pair (2t, 2t+1).
// -----------------------------------------------------------------------------
__kernel void rmsnorm_rope_qk(
    __global half* restrict X,
    __global const uchar* restrict blob,
    const ulong w_off,
    __global const float* restrict cos_tab,
    __global const float* restrict sin_tab,
    const int N,
    const int HEADS)
{
    const int nh = get_group_id(0);
    const int t = get_local_id(0);  // 0..63
    const int n = nh / HEADS;
    const int h = nh % HEADS;
    if (n >= N) return;

    __global const float* W = (__global const float*)(blob + w_off);
    __global half* xp = X + ((ulong)n * HEADS + h) * 128;

    const float x0 = (float)xp[2 * t];
    const float x1 = (float)xp[2 * t + 1];

    __local float sq[64];
    sq[t] = x0 * x0 + x1 * x1;
    barrier(CLK_LOCAL_MEM_FENCE);

    for (int stride = 32; stride > 0; stride >>= 1) {
        if (t < stride) sq[t] += sq[t + stride];
        barrier(CLK_LOCAL_MEM_FENCE);
    }

    const float inv_rms = rsqrt(sq[0] * (1.0f / 128.0f) + 1e-6f);
    const float r0 = x0 * inv_rms * W[2 * t];
    const float r1 = x1 * inv_rms * W[2 * t + 1];

    const float c = cos_tab[(ulong)n * 64 + t];
    const float s = sin_tab[(ulong)n * 64 + t];

    xp[2 * t]     = (half)(r0 * c - r1 * s);
    xp[2 * t + 1] = (half)(r0 * s + r1 * c);
}

// -----------------------------------------------------------------------------
// 5. Fast 4-Query-Row Subgroup FlashAttention-2 (Online Softmax, HEAD_DIM=128):
//    1 workgroup of 32 threads (= 1 subgroup on Adreno 740!) handles 4 query rows
//    (q0..q3) for 1 head h. Each thread owns 4 dims (half4) -> 32 * 4 = 128.
//    ZERO barriers, ZERO local memory when get_num_sub_groups() == 1!
// -----------------------------------------------------------------------------
__kernel void flash_attn_2(
    __global const half4* restrict Q4,
    __global const half4* restrict K_past4,
    __global const half4* restrict V_past4,
    __global const half4* restrict K_cur4,
    __global const half4* restrict V_cur4,
    __global half4* restrict Out4,
    const int N,
    const int P,
    const int HEADS,
    const int is_causal,
    const int b0s,
    const int b0e,
    const int b1s,
    const int b1e)
{
    const int wg = get_group_id(0);
    const int t = get_local_id(0);  // 0..31, owns dims [4t .. 4t+3]
    const int h = wg % HEADS;
    const int q_base = (wg / HEADS) << 2;
    if (q_base >= N) return;

    const int n0 = q_base;
    const int n1 = min(q_base + 1, N - 1);
    const int n2 = min(q_base + 2, N - 1);
    const int n3 = min(q_base + 3, N - 1);

    const float inv_sqrt_d = 0.08838834764831845f;
    const ulong head_stride4 = (ulong)HEADS * 32;  // 128 / 4 = 32 half4 per head
    const ulong h_off4 = (ulong)h * 32 + (ulong)t;

    const float4 q0 = convert_float4(Q4[(ulong)n0 * head_stride4 + h_off4]) * inv_sqrt_d;
    const float4 q1 = convert_float4(Q4[(ulong)n1 * head_stride4 + h_off4]) * inv_sqrt_d;
    const float4 q2 = convert_float4(Q4[(ulong)n2 * head_stride4 + h_off4]) * inv_sqrt_d;
    const float4 q3 = convert_float4(Q4[(ulong)n3 * head_stride4 + h_off4]) * inv_sqrt_d;

    int kv_len = P + N;
    if (is_causal) {
        int max_k = n3 + 1;
        if (n0 < b0e && n3 >= b0s) max_k = max(max_k, b0e);
        if (n0 < b1e && n3 >= b1s) max_k = max(max_k, b1e);
        kv_len = min(P + N, P + max_k);
    }

    float m0 = -1e30f, l0 = 0.0f; float4 o0 = (float4)(0.0f);
    float m1 = -1e30f, l1 = 0.0f; float4 o1 = (float4)(0.0f);
    float m2 = -1e30f, l2 = 0.0f; float4 o2 = (float4)(0.0f);
    float m3 = -1e30f, l3 = 0.0f; float4 o3 = (float4)(0.0f);

    __local float sm0[32], sm1[32], sm2[32], sm3[32];

    for (int k = 0; k < kv_len; ++k) {
        half4 kh, vh;
        if (k < P) {
            kh = K_past4[(ulong)k * head_stride4 + h_off4];
            vh = V_past4[(ulong)k * head_stride4 + h_off4];
        } else {
            const int kc = k - P;
            kh = K_cur4[(ulong)kc * head_stride4 + h_off4];
            vh = V_cur4[(ulong)kc * head_stride4 + h_off4];
        }
        const float4 kv = convert_float4(kh);
        const float4 vv = convert_float4(vh);

        sm0[t] = dot(q0, kv);
        sm1[t] = dot(q1, kv);
        sm2[t] = dot(q2, kv);
        sm3[t] = dot(q3, kv);
        barrier(CLK_LOCAL_MEM_FENCE);
        if (t < 16) { sm0[t]+=sm0[t+16]; sm1[t]+=sm1[t+16]; sm2[t]+=sm2[t+16]; sm3[t]+=sm3[t+16]; }
        barrier(CLK_LOCAL_MEM_FENCE);
        if (t < 8)  { sm0[t]+=sm0[t+8];  sm1[t]+=sm1[t+8];  sm2[t]+=sm2[t+8];  sm3[t]+=sm3[t+8];  }
        barrier(CLK_LOCAL_MEM_FENCE);
        if (t < 4)  { sm0[t]+=sm0[t+4];  sm1[t]+=sm1[t+4];  sm2[t]+=sm2[t+4];  sm3[t]+=sm3[t+4];  }
        barrier(CLK_LOCAL_MEM_FENCE);
        if (t < 2)  { sm0[t]+=sm0[t+2];  sm1[t]+=sm1[t+2];  sm2[t]+=sm2[t+2];  sm3[t]+=sm3[t+2];  }
        barrier(CLK_LOCAL_MEM_FENCE);
        float s0 = sm0[0] + sm0[1];
        float s1 = sm1[0] + sm1[1];
        float s2 = sm2[0] + sm2[1];
        float s3 = sm3[0] + sm3[1];
        barrier(CLK_LOCAL_MEM_FENCE);

        if (is_causal) {
            const int in0_k = (k >= P + b0s && k < P + b0e);
            const int in1_k = (k >= P + b1s && k < P + b1e);
            if (k > P + n0 && !((n0 >= b0s && n0 < b0e && in0_k) || (n0 >= b1s && n0 < b1e && in1_k))) s0 = -1e30f;
            if (k > P + n1 && !((n1 >= b0s && n1 < b0e && in0_k) || (n1 >= b1s && n1 < b1e && in1_k))) s1 = -1e30f;
            if (k > P + n2 && !((n2 >= b0s && n2 < b0e && in0_k) || (n2 >= b1s && n2 < b1e && in1_k))) s2 = -1e30f;
            if (k > P + n3 && !((n3 >= b0s && n3 < b0e && in0_k) || (n3 >= b1s && n3 < b1e && in1_k))) s3 = -1e30f;
        }

        { float nm = fmax(m0, s0); float eo = exp(m0 - nm); float en = exp(s0 - nm); l0 = mad(l0, eo, en); m0 = nm; o0 = mad(o0, (float4)(eo), vv * en); }
        { float nm = fmax(m1, s1); float eo = exp(m1 - nm); float en = exp(s1 - nm); l1 = mad(l1, eo, en); m1 = nm; o1 = mad(o1, (float4)(eo), vv * en); }
        { float nm = fmax(m2, s2); float eo = exp(m2 - nm); float en = exp(s2 - nm); l2 = mad(l2, eo, en); m2 = nm; o2 = mad(o2, (float4)(eo), vv * en); }
        { float nm = fmax(m3, s3); float eo = exp(m3 - nm); float en = exp(s3 - nm); l3 = mad(l3, eo, en); m3 = nm; o3 = mad(o3, (float4)(eo), vv * en); }
    }

    if (q_base + 0 < N) Out4[(ulong)(q_base + 0) * head_stride4 + h_off4] = convert_half4(o0 / l0);
    if (q_base + 1 < N) Out4[(ulong)(q_base + 1) * head_stride4 + h_off4] = convert_half4(o1 / l1);
    if (q_base + 2 < N) Out4[(ulong)(q_base + 2) * head_stride4 + h_off4] = convert_half4(o2 / l2);
    if (q_base + 3 < N) Out4[(ulong)(q_base + 3) * head_stride4 + h_off4] = convert_half4(o3 / l3);
}

// -----------------------------------------------------------------------------
// 6. Residual + tanh(gate) scaling: H[m, d] += tanh(gate[d]) * X[m, d]
// -----------------------------------------------------------------------------
__kernel void residual_gate(
    __global half* restrict H,
    __global const half* restrict X,
    __global const float* restrict gate,
    const int M,
    const int D)
{
    const int d = get_global_id(0);
    const int m = get_global_id(1);
    if (d >= D || m >= M) return;
    const ulong idx = (ulong)m * D + d;
    const float g = tanh(gate[d]);
    H[idx] = (half)((float)H[idx] + g * (float)X[idx]);
}

// -----------------------------------------------------------------------------
// 7. Fused SwiGLU over gate_up[M, 2*MLP]: Out[m, j] = silu(gu[m, j]) * gu[m, j + MLP]
// -----------------------------------------------------------------------------
__kernel void swiglu_gate_up(
    __global const half* restrict GU,
    __global half* restrict Out,
    const int M,
    const int MLP)
{
    const int j = get_global_id(0);
    const int m = get_global_id(1);
    if (j >= MLP || m >= M) return;
    const ulong base = (ulong)m * (MLP * 2);
    const float g = (float)GU[base + j];
    const float p = (float)GU[base + MLP + j];
    const float silu_g = g / (1.0f + exp(-g));
    Out[(ulong)m * MLP + j] = (half)(silu_g * p);
}

// -----------------------------------------------------------------------------
// 8. txt_in RMSNorm: Out[m, d] = (X[m, d] * rsqrt(mean(X^2) + eps)) * W[d]
// -----------------------------------------------------------------------------
__kernel void rmsnorm_fp32_to_fp16(
    __global const float* restrict X,
    __global const uchar* restrict g_blob,
    const ulong w_off,
    __global half* restrict Out,
    const int M,
    const int D)
{
    const int m = get_group_id(0);
    const int lid = get_local_id(0);
    if (m >= M) return;

    __global const float* W = (__global const float*)(g_blob + w_off);
    __global const float* xp = X + (ulong)m * D;
    __local float sq[128];

    float s = 0.0f;
    for (int d = lid; d < D; d += 128) {
        float v = xp[d];
        s += v * v;
    }
    sq[lid] = s;
    barrier(CLK_LOCAL_MEM_FENCE);
    for (int stride = 64; stride > 0; stride >>= 1) {
        if (lid < stride) sq[lid] += sq[lid + stride];
        barrier(CLK_LOCAL_MEM_FENCE);
    }
    const float inv_rms = rsqrt(sq[0] / (float)D + 1e-6f);
    __global half* op = Out + (ulong)m * D;
    for (int d = lid; d < D; d += 128) {
        op[d] = (half)(xp[d] * inv_rms * W[d]);
    }
}

// -----------------------------------------------------------------------------
// 9. GELU (tanh approximation) in-place on half buffer
// -----------------------------------------------------------------------------
__kernel void gelu_tanh_inplace(
    __global half* restrict X,
    const int total)
{
    const int i = get_global_id(0);
    if (i >= total) return;
    const float x = (float)X[i];
    const float c = 0.7978845608f;  // sqrt(2 / pi)
    const float y = 0.5f * x * (1.0f + tanh(c * (x + 0.044715f * x * x * x)));
    X[i] = (half)y;
}

)QI21CL";
}
