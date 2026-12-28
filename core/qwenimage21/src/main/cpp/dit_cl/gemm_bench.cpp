#include "gemm_bench.h"
#include "cl_loader.h"
#include "vk_loader.h"
#include "vk_shaders_spv.h"

#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <sstream>
#include <vector>

namespace qi21 {

static const char* kBenchClSource = R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#define STEP_WORD(u0, u1, u2, u3, cb) { \
    const half4 x0a = X4[r0 * K4 + (cb)]; const half4 x1a = X4[r1 * K4 + (cb)]; \
    const half4 x2a = X4[r2 * K4 + (cb)]; const half4 x3a = X4[r3 * K4 + (cb)]; \
    s0 += (x0a.x + x0a.y) + (x0a.z + x0a.w); s1 += (x1a.x + x1a.y) + (x1a.z + x1a.w); \
    s2 += (x2a.x + x2a.y) + (x2a.z + x2a.w); s3 += (x3a.x + x3a.y) + (x3a.z + x3a.w); \
    half4 w; \
    w = (half4)((half)((u0)&15u),(half)((u1)&15u),(half)((u2)&15u),(half)((u3)&15u)); \
    d0 = mad((half4)(x0a.x),w,d0); d1 = mad((half4)(x1a.x),w,d1); d2 = mad((half4)(x2a.x),w,d2); d3 = mad((half4)(x3a.x),w,d3); \
    w = (half4)((half)(((u0)>>4)&15u),(half)(((u1)>>4)&15u),(half)(((u2)>>4)&15u),(half)(((u3)>>4)&15u)); \
    d0 = mad((half4)(x0a.y),w,d0); d1 = mad((half4)(x1a.y),w,d1); d2 = mad((half4)(x2a.y),w,d2); d3 = mad((half4)(x3a.y),w,d3); \
    w = (half4)((half)(((u0)>>8)&15u),(half)(((u1)>>8)&15u),(half)(((u2)>>8)&15u),(half)(((u3)>>8)&15u)); \
    d0 = mad((half4)(x0a.z),w,d0); d1 = mad((half4)(x1a.z),w,d1); d2 = mad((half4)(x2a.z),w,d2); d3 = mad((half4)(x3a.z),w,d3); \
    w = (half4)((half)(((u0)>>12)&15u),(half)(((u1)>>12)&15u),(half)(((u2)>>12)&15u),(half)(((u3)>>12)&15u)); \
    d0 = mad((half4)(x0a.w),w,d0); d1 = mad((half4)(x1a.w),w,d1); d2 = mad((half4)(x2a.w),w,d2); d3 = mad((half4)(x3a.w),w,d3); \
    const half4 x0b = X4[r0 * K4 + (cb) + 1]; const half4 x1b = X4[r1 * K4 + (cb) + 1]; \
    const half4 x2b = X4[r2 * K4 + (cb) + 1]; const half4 x3b = X4[r3 * K4 + (cb) + 1]; \
    s0 += (x0b.x + x0b.y) + (x0b.z + x0b.w); s1 += (x1b.x + x1b.y) + (x1b.z + x1b.w); \
    s2 += (x2b.x + x2b.y) + (x2b.z + x2b.w); s3 += (x3b.x + x3b.y) + (x3b.z + x3b.w); \
    w = (half4)((half)(((u0)>>16)&15u),(half)(((u1)>>16)&15u),(half)(((u2)>>16)&15u),(half)(((u3)>>16)&15u)); \
    d0 = mad((half4)(x0b.x),w,d0); d1 = mad((half4)(x1b.x),w,d1); d2 = mad((half4)(x2b.x),w,d2); d3 = mad((half4)(x3b.x),w,d3); \
    w = (half4)((half)(((u0)>>20)&15u),(half)(((u1)>>20)&15u),(half)(((u2)>>20)&15u),(half)(((u3)>>20)&15u)); \
    d0 = mad((half4)(x0b.y),w,d0); d1 = mad((half4)(x1b.y),w,d1); d2 = mad((half4)(x2b.y),w,d2); d3 = mad((half4)(x3b.y),w,d3); \
    w = (half4)((half)(((u0)>>24)&15u),(half)(((u1)>>24)&15u),(half)(((u2)>>24)&15u),(half)(((u3)>>24)&15u)); \
    d0 = mad((half4)(x0b.z),w,d0); d1 = mad((half4)(x1b.z),w,d1); d2 = mad((half4)(x2b.z),w,d2); d3 = mad((half4)(x3b.z),w,d3); \
    w = (half4)((half)(((u0)>>28)&15u),(half)(((u1)>>28)&15u),(half)(((u2)>>28)&15u),(half)(((u3)>>28)&15u)); \
    d0 = mad((half4)(x0b.w),w,d0); d1 = mad((half4)(x1b.w),w,d1); d2 = mad((half4)(x2b.w),w,d2); d3 = mad((half4)(x3b.w),w,d3); \
}
__kernel void gemm_q4_w4a16(
    __global const half4* restrict X4, __global const uint4* restrict Wq, const uint q_off_u4,
    __global const half2* restrict Wsm, const uint sm_off_h2, __global half* restrict Y,
    const int M, const int N, const int K) {
    const int n0 = get_global_id(0) << 2; const int m0 = get_global_id(1) << 2;
    if (n0 >= N || m0 >= M) return;
    const int K4 = K >> 2; const int nblocks = K >> 5;
    const int r0 = m0, r1 = min(m0+1,M-1), r2 = min(m0+2,M-1), r3 = min(m0+3,M-1);
    float4 acc0 = 0.0f, acc1 = 0.0f, acc2 = 0.0f, acc3 = 0.0f;
    for (int kb = 0; kb < nblocks; ++kb) {
        const uint wbase = (uint)kb * (uint)N + (uint)n0;
        const half2 sm0 = Wsm[sm_off_h2+wbase+0], sm1 = Wsm[sm_off_h2+wbase+1];
        const half2 sm2 = Wsm[sm_off_h2+wbase+2], sm3 = Wsm[sm_off_h2+wbase+3];
        const float4 sc = (float4)((float)sm0.x,(float)sm1.x,(float)sm2.x,(float)sm3.x);
        const float4 mn = (float4)((float)sm0.y,(float)sm1.y,(float)sm2.y,(float)sm3.y);
        const uint4 q0 = Wq[q_off_u4+wbase+0], q1 = Wq[q_off_u4+wbase+1];
        const uint4 q2 = Wq[q_off_u4+wbase+2], q3 = Wq[q_off_u4+wbase+3];
        half4 d0=(half4)(0.0h), d1=(half4)(0.0h), d2=(half4)(0.0h), d3=(half4)(0.0h);
        half s0=0.0h, s1=0.0h, s2=0.0h, s3=0.0h;
        const int bx = kb << 3;
        STEP_WORD(q0.x,q1.x,q2.x,q3.x,bx+0); STEP_WORD(q0.y,q1.y,q2.y,q3.y,bx+2);
        STEP_WORD(q0.z,q1.z,q2.z,q3.z,bx+4); STEP_WORD(q0.w,q1.w,q2.w,q3.w,bx+6);
        acc0 = mad(sc, convert_float4(d0), mad(-mn, (float4)((float)s0), acc0));
        acc1 = mad(sc, convert_float4(d1), mad(-mn, (float4)((float)s1), acc1));
        acc2 = mad(sc, convert_float4(d2), mad(-mn, (float4)((float)s2), acc2));
        acc3 = mad(sc, convert_float4(d3), mad(-mn, (float4)((float)s3), acc3));
    }
    if (m0+0 < M) vstore4(convert_half4(acc0), 0, Y + (ulong)(m0+0)*N + n0);
    if (m0+1 < M) vstore4(convert_half4(acc1), 0, Y + (ulong)(m0+1)*N + n0);
    if (m0+2 < M) vstore4(convert_half4(acc2), 0, Y + (ulong)(m0+2)*N + n0);
    if (m0+3 < M) vstore4(convert_half4(acc3), 0, Y + (ulong)(m0+3)*N + n0);
}
)CLC";

static inline uint16_t f32_to_f16(float f) {
    uint32_t x;
    memcpy(&x, &f, 4);
    uint32_t sign = (x >> 16) & 0x8000u;
    int exp = (int)((x >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = (x >> 13) & 0x3FFu;
    if (exp <= 0) return (uint16_t)sign;
    if (exp >= 31) return (uint16_t)(sign | 0x7C00u);
    return (uint16_t)(sign | ((uint32_t)exp << 10) | mant);
}

static inline float f16_to_f32(uint16_t h) {
    uint32_t sign = ((uint32_t)(h & 0x8000u)) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x3FFu;
    uint32_t out = 0;
    if (exp == 0) {
        if (mant != 0) {
            exp = 127 - 14;
            while ((mant & 0x400u) == 0) { mant <<= 1; --exp; }
            mant &= 0x3FFu;
            out = sign | (exp << 23) | (mant << 13);
        } else {
            out = sign;
        }
    } else if (exp == 31) {
        out = sign | 0x7F800000u | (mant << 13);
    } else {
        out = sign | ((exp + 112u) << 23) | (mant << 13);
    }
    float f;
    memcpy(&f, &out, 4);
    return f;
}

static double now_ms() {
    using clk = std::chrono::steady_clock;
    return std::chrono::duration<double, std::milli>(clk::now().time_since_epoch()).count();
}

GemmBenchResult runGemmMicroBenchmark() {
    GemmBenchResult res;
    constexpr int M = 1024;
    constexpr int N = 12288;
    constexpr int K = 4096;
    constexpr int K_BLOCKS = K / 32;  // 128
    constexpr double flops = 2.0 * (double)M * (double)N * (double)K;  // 103.079 GFLOPs
    constexpr int kWarmup = 2;
    constexpr int kIters = 5;

    // Deterministic synthetic Q4 weights & FP16 input
    std::vector<uint16_t> hX((size_t)M * K);
    for (size_t i = 0; i < hX.size(); ++i) {
        float v = ((int)((i * 2654435761u) & 255u) - 128) * 0.004f;
        hX[i] = f32_to_f16(v);
    }
    std::vector<uint8_t> hWq((size_t)K_BLOCKS * N * 16);
    for (size_t i = 0; i < hWq.size(); ++i) {
        hWq[i] = (uint8_t)((i * 1103515245u + 12345u) >> 16);
    }
    std::vector<uint16_t> hWsm((size_t)K_BLOCKS * N * 2);
    for (size_t i = 0; i < (size_t)K_BLOCKS * N; ++i) {
        hWsm[2 * i + 0] = f32_to_f16(0.015f);
        hWsm[2 * i + 1] = f32_to_f16(0.1125f);
    }

    std::vector<uint16_t> yCl, yVk;

    // -------------------- 1. OpenCL Benchmark --------------------
    {
        ClEnv cl;
        if (cl.init(false)) {
            res.opencl_device = cl.device_name;
            cl_int err = 0;
            const char* src = kBenchClSource;
            size_t len = strlen(src);
            cl_program prog = cl.api.clCreateProgramWithSource(cl.context, 1, &src, &len, &err);
            err = cl.api.clBuildProgram(prog, 1, &cl.device, "-cl-mad-enable -cl-fast-relaxed-math", nullptr, nullptr);
            if (err == CL_SUCCESS) {
                cl_kernel ker = cl.api.clCreateKernel(prog, "gemm_q4_w4a16", &err);
                cl_mem bX = cl.api.clCreateBuffer(cl.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                                  hX.size() * 2, hX.data(), &err);
                cl_mem bWq = cl.api.clCreateBuffer(cl.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                                   hWq.size(), hWq.data(), &err);
                cl_mem bWsm = cl.api.clCreateBuffer(cl.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                                    hWsm.size() * 2, hWsm.data(), &err);
                cl_mem bY = cl.api.clCreateBuffer(cl.context, CL_MEM_WRITE_ONLY,
                                                  (size_t)M * N * 2, nullptr, &err);
                if (ker && bX && bWq && bWsm && bY) {
                    cl_uint q_off = 0, sm_off = 0;
                    cl.api.clSetKernelArg(ker, 0, sizeof(cl_mem), &bX);
                    cl.api.clSetKernelArg(ker, 1, sizeof(cl_mem), &bWq);
                    cl.api.clSetKernelArg(ker, 2, sizeof(cl_uint), &q_off);
                    cl.api.clSetKernelArg(ker, 3, sizeof(cl_mem), &bWsm);
                    cl.api.clSetKernelArg(ker, 4, sizeof(cl_uint), &sm_off);
                    cl.api.clSetKernelArg(ker, 5, sizeof(cl_mem), &bY);
                    cl.api.clSetKernelArg(ker, 6, sizeof(int), &M);
                    cl.api.clSetKernelArg(ker, 7, sizeof(int), &N);
                    cl.api.clSetKernelArg(ker, 8, sizeof(int), &K);
                    size_t gsz[2] = {(size_t)(N / 4), (size_t)(M / 4)};
                    size_t lsz[2] = {16, 4};

                    for (int i = 0; i < kWarmup; ++i) {
                        cl.api.clEnqueueNDRangeKernel(cl.queue, ker, 2, nullptr, gsz, lsz, 0, nullptr, nullptr);
                    }
                    cl.api.clFinish(cl.queue);

                    double t0 = now_ms();
                    for (int i = 0; i < kIters; ++i) {
                        cl.api.clEnqueueNDRangeKernel(cl.queue, ker, 2, nullptr, gsz, lsz, 0, nullptr, nullptr);
                    }
                    cl.api.clFinish(cl.queue);
                    double dt = (now_ms() - t0) / kIters;

                    res.opencl_ok = true;
                    res.opencl_ms = dt;
                    res.opencl_gflops = flops / (dt * 1e6);

                    yCl.resize((size_t)M * N);
                    cl.api.clEnqueueReadBuffer(cl.queue, bY, CL_TRUE, 0, yCl.size() * 2, yCl.data(), 0, nullptr, nullptr);
                }
                if (bY) cl.api.clReleaseMemObject(bY);
                if (bWsm) cl.api.clReleaseMemObject(bWsm);
                if (bWq) cl.api.clReleaseMemObject(bWq);
                if (bX) cl.api.clReleaseMemObject(bX);
                if (ker) cl.api.clReleaseKernel(ker);
            }
            if (prog) cl.api.clReleaseProgram(prog);
            cl.destroy();
        }
    }

    // -------------------- 2. Vulkan Compute Benchmark --------------------
    {
        VkEnv vk;
        if (vk.init(false)) {
            res.vulkan_device = vk.device_name;
            struct Push { int M, N, K; uint32_t q_off, sm_off; } pc{M, N, K, 0, 0};
            VkPipe pipe{};
            VkBufferObj bX{}, bWq{}, bWsm{}, bY{};
            const VkBufferUsageFlags u = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT |
                                         VK_BUFFER_USAGE_TRANSFER_DST_BIT |
                                         VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
            const VkMemoryPropertyFlags devMem = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
            if (vk.createPipe(qi21_vk::kSpv_gemm_q4, qi21_vk::kSpv_gemm_q4_size, 4, sizeof(Push), pipe) &&
                vk.createBuffer(hX.size() * 2, u, devMem, bX) &&
                vk.createBuffer(hWq.size(), u, devMem, bWq) &&
                vk.createBuffer(hWsm.size() * 2, u, devMem, bWsm) &&
                vk.createBuffer((size_t)M * N * 2, u, devMem, bY) &&
                vk.uploadBuffer(bX, hX.data(), hX.size() * 2) &&
                vk.uploadBuffer(bWq, hWq.data(), hWq.size()) &&
                vk.uploadBuffer(bWsm, hWsm.data(), hWsm.size() * 2)) {

                VkBuffer bufs[4] = {bX.buffer, bWq.buffer, bWsm.buffer, bY.buffer};
                VkDeviceSize szs[4] = {bX.size, bWq.size, bWsm.size, bY.size};
                VkDescriptorSet ds = vk.bindBuffers(pipe, bufs, szs);

                uint32_t gx = (uint32_t)((N / 4 + 15) / 16);
                uint32_t gy = (uint32_t)((M / 4 + 3) / 4);

                for (int i = 0; i < kWarmup; ++i) {
                    vk.beginCmd();
                    vk.api.vkCmdBindPipeline(vk.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipe.pipeline);
                    vk.api.vkCmdBindDescriptorSets(vk.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipe.layout, 0, 1, &ds, 0, nullptr);
                    vk.api.vkCmdPushConstants(vk.cmd, pipe.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Push), &pc);
                    vk.api.vkCmdDispatch(vk.cmd, gx, gy, 1);
                    vk.submitAndWait();
                }

                double t0 = now_ms();
                vk.beginCmd();
                vk.api.vkCmdBindPipeline(vk.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipe.pipeline);
                vk.api.vkCmdBindDescriptorSets(vk.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipe.layout, 0, 1, &ds, 0, nullptr);
                vk.api.vkCmdPushConstants(vk.cmd, pipe.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Push), &pc);
                for (int i = 0; i < kIters; ++i) {
                    vk.api.vkCmdDispatch(vk.cmd, gx, gy, 1);
                    if (i + 1 < kIters) vk.barrierCompute();
                }
                vk.submitAndWait();
                double dt = (now_ms() - t0) / kIters;

                res.vulkan_ok = true;
                res.vulkan_ms = dt;
                res.vulkan_gflops = flops / (dt * 1e6);

                yVk.resize((size_t)M * N);
                vk.downloadBuffer(bY, yVk.data(), yVk.size() * 2);
            }
            vk.destroyBuffer(bY);
            vk.destroyBuffer(bWsm);
            vk.destroyBuffer(bWq);
            vk.destroyBuffer(bX);
            vk.destroyPipe(pipe);
            vk.destroy();
        }
    }

    // Cosine similarity check (subsample every 64th element for speed)
    if (res.opencl_ok && res.vulkan_ok && yCl.size() == yVk.size()) {
        double dot = 0, na = 0, nb = 0;
        for (size_t i = 0; i < yCl.size(); i += 64) {
            double a = f16_to_f32(yCl[i]);
            double b = f16_to_f32(yVk[i]);
            dot += a * b;
            na += a * a;
            nb += b * b;
        }
        res.cosine_sim = (na > 0 && nb > 0) ? dot / (std::sqrt(na) * std::sqrt(nb)) : 0.0;
    }

    std::ostringstream ss;
    ss << "GEMM W4A16 (1024 x 12288 x 4096)\n";
    if (res.opencl_ok) {
        char buf[256];
        snprintf(buf, sizeof(buf), "OpenCL : %.2f ms  (%.1f GFLOPS)  [%s]\n",
                 res.opencl_ms, res.opencl_gflops, res.opencl_device.c_str());
        ss << buf;
    } else {
        ss << "OpenCL : unavailable\n";
    }
    if (res.vulkan_ok) {
        char buf[256];
        snprintf(buf, sizeof(buf), "Vulkan : %.2f ms  (%.1f GFLOPS)  [%s]\n",
                 res.vulkan_ms, res.vulkan_gflops, res.vulkan_device.c_str());
        ss << buf;
    } else {
        ss << "Vulkan : unavailable\n";
    }
    if (res.opencl_ok && res.vulkan_ok) {
        double ratio = res.vulkan_ms / res.opencl_ms;
        char buf[256];
        snprintf(buf, sizeof(buf), "Ratio  : OpenCL is %.2fx %s than Vulkan (cos=%.6f)",
                 ratio >= 1.0 ? ratio : 1.0 / ratio,
                 ratio >= 1.0 ? "faster" : "slower",
                 res.cosine_sim);
        ss << buf;
    }
    res.summary = ss.str();
    return res;
}

}  // namespace qi21
