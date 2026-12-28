#include "dit_engine.h"
#include "kernels_cl.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace qi21 {

namespace {

inline float fp16ToFp32(uint16_t h) {
    uint32_t s = (uint32_t)(h >> 15) << 31;
    uint32_t e = (h >> 10) & 0x1F;
    uint32_t m = h & 0x3FF;
    uint32_t f;
    if (e == 0) {
        if (m == 0) {
            f = s;
        } else {
            e = 1;
            while ((m & 0x400) == 0) { m <<= 1; e--; }
            m &= 0x3FF;
            f = s | ((e + 112) << 23) | (m << 13);
        }
    } else if (e == 31) {
        f = s | 0x7F800000 | (m << 13);
    } else {
        f = s | ((e + 112) << 23) | (m << 13);
    }
    float out;
    memcpy(&out, &f, 4);
    return out;
}

inline uint16_t fp32ToFp16(float x) {
    uint32_t f;
    memcpy(&f, &x, 4);
    uint32_t s = (f >> 16) & 0x8000;
    int32_t e = (int32_t)((f >> 23) & 0xFF) - 127 + 15;
    uint32_t m = f & 0x7FFFFF;
    if (e <= 0) {
        if (e < -10) return (uint16_t)s;
        m = (m | 0x800000) >> (1 - e);
        return (uint16_t)(s | ((m + 0x1000) >> 13));
    } else if (e >= 31) {
        return (uint16_t)(s | 0x7C00);
    }
    return (uint16_t)(s | (e << 10) | ((m + 0x1000) >> 13));
}

bool preadExact(int fd, void* dst, size_t bytes, off_t off) {
    uint8_t* p = static_cast<uint8_t*>(dst);
    size_t done = 0;
    while (done < bytes) {
        ssize_t n = pread(fd, p + done, bytes - done, off + static_cast<off_t>(done));
        if (n <= 0) return false;
        done += static_cast<size_t>(n);
    }
    return true;
}

void matvecFp16Cpu(const float* x, const uint16_t* w, float* y, int N, int K) {
#if defined(__ARM_FP16_FORMAT_IEEE)
    const __fp16* wh = reinterpret_cast<const __fp16*>(w);
    for (int n = 0; n < N; ++n) {
        const __fp16* wp = wh + (size_t)n * K;
        float acc0 = 0.0f, acc1 = 0.0f, acc2 = 0.0f, acc3 = 0.0f;
        int k = 0;
        for (; k + 3 < K; k += 4) {
            acc0 += x[k + 0] * (float)wp[k + 0];
            acc1 += x[k + 1] * (float)wp[k + 1];
            acc2 += x[k + 2] * (float)wp[k + 2];
            acc3 += x[k + 3] * (float)wp[k + 3];
        }
        float acc = (acc0 + acc1) + (acc2 + acc3);
        for (; k < K; ++k) acc += x[k] * (float)wp[k];
        y[n] = acc;
    }
#else
    for (int n = 0; n < N; ++n) {
        const uint16_t* wp = w + (size_t)n * K;
        float acc = 0.0f;
        for (int k = 0; k < K; ++k) {
            acc += x[k] * fp16ToFp32(wp[k]);
        }
        y[n] = acc;
    }
#endif
}

size_t ceilDiv(size_t a, size_t b) { return (a + b - 1) / b; }

}  // namespace

void Qi21Engine::readMemoryMB(double& cur_rss_mb, double& peak_rss_mb) {
    cur_rss_mb = 0.0;
    peak_rss_mb = 0.0;
#if defined(__linux__) || defined(__ANDROID__)
    std::ifstream f("/proc/self/status");
    std::string line;
    while (std::getline(f, line)) {
        long kb = 0;
        if (sscanf(line.c_str(), "VmRSS: %ld kB", &kb) == 1) cur_rss_mb = kb / 1024.0;
        if (sscanf(line.c_str(), "VmHWM: %ld kB", &kb) == 1) peak_rss_mb = kb / 1024.0;
    }
#endif
}

void Qi21Engine::buildT2IRope(int L, int H, int W, std::vector<float>& cos_tab, std::vector<float>& sin_tab) {
    const int N = H * W;
    const int total = L + N;
    std::vector<int> f(total), hp(total), wp(total);
    for (int i = 0; i < L; ++i) {
        f[i] = i; hp[i] = i; wp[i] = i;
    }
    int idx = L;
    for (int y = -(H - H / 2); y < H / 2; ++y) {
        for (int x = -(W - W / 2); x < W / 2; ++x) {
            f[idx] = L;
            hp[idx] = y;
            wp[idx] = x;
            ++idx;
        }
    }
    const int axes[3] = {16, 56, 56};
    cos_tab.resize((size_t)total * 64);
    sin_tab.resize((size_t)total * 64);
    for (int row = 0; row < total; ++row) {
        int pos[3] = {f[row], hp[row], wp[row]};
        int col = 0;
        for (int a = 0; a < 3; ++a) {
            for (int i = 0; i < axes[a] / 2; ++i) {
                double ang = pos[a] / std::pow(10000.0, (2.0 * i) / axes[a]);
                cos_tab[(size_t)row * 64 + col] = (float)std::cos(ang);
                sin_tab[(size_t)row * 64 + col] = (float)std::sin(ang);
                ++col;
            }
        }
    }
}

bool Qi21Engine::buildKernels() {
    const char* src = kQi21KernelsCl;
    size_t len = strlen(src);
    cl_int err = CL_SUCCESS;
    program_ = env_.api.clCreateProgramWithSource(env_.context, 1, &src, &len, &err);
    if (err != CL_SUCCESS || !program_) {
        fprintf(stderr, "[Qi21Engine] clCreateProgramWithSource failed: %d\n", err);
        return false;
    }
    const char* opts = "-cl-std=CL2.0 -cl-fast-relaxed-math -cl-mad-enable";
    err = env_.api.clBuildProgram(program_, 1, &env_.device, opts, nullptr, nullptr);
    if (err != CL_SUCCESS) {
        size_t log_len = 0;
        env_.api.clGetProgramBuildInfo(program_, env_.device, CL_PROGRAM_BUILD_LOG, 0, nullptr, &log_len);
        std::string log(log_len, '\0');
        env_.api.clGetProgramBuildInfo(program_, env_.device, CL_PROGRAM_BUILD_LOG, log_len, log.data(), nullptr);
        fprintf(stderr, "[Qi21Engine] clBuildProgram failed (%d):\n%s\n", err, log.c_str());
        return false;
    }

#define MAKE_KERNEL(var, name)                                                   \
    do {                                                                         \
        var = env_.api.clCreateKernel(program_, name, &err);                     \
        if (err != CL_SUCCESS || !var) {                                         \
            fprintf(stderr, "[Qi21Engine] clCreateKernel(%s) failed: %d\n", name, err); \
            return false;                                                        \
        }                                                                        \
    } while (0)

    MAKE_KERNEL(k_gemm_q4_, "gemm_q4_w4a16");
    MAKE_KERNEL(k_gemm_q8_, "gemm_q8_w8a16");
    MAKE_KERNEL(k_gemm_fp16_, "gemm_fp16");
    MAKE_KERNEL(k_layernorm_mod_, "layernorm_mod");
    MAKE_KERNEL(k_rmsnorm_rope_, "rmsnorm_rope_qk");
    MAKE_KERNEL(k_flash_attn_, "flash_attn_2");
    MAKE_KERNEL(k_residual_gate_, "residual_gate");
    MAKE_KERNEL(k_swiglu_, "swiglu_gate_up");
    MAKE_KERNEL(k_rmsnorm_f32_f16_, "rmsnorm_fp32_to_fp16");
    MAKE_KERNEL(k_gelu_, "gelu_tanh_inplace");
#undef MAKE_KERNEL
    return true;
}

bool Qi21Engine::load(const std::string& qi21_path, bool verbose) {
    unload();
    fd_ = open(qi21_path.c_str(), O_RDONLY);
    if (fd_ < 0) {
        fprintf(stderr, "[Qi21Engine] failed to open %s\n", qi21_path.c_str());
        return false;
    }
    if (!preadExact(fd_, &hdr_, sizeof(hdr_), 0)) {
        fprintf(stderr, "[Qi21Engine] failed to read header\n");
        unload();
        return false;
    }
    if (memcmp(hdr_.magic, "QI21CL01", 8) != 0 ||
        (hdr_.version != kFormatVersion && hdr_.version != kFormatVersionQ8)) {
        fprintf(stderr, "[Qi21Engine] invalid .qi21 header (version=%u)\n", hdr_.version);
        unload();
        return false;
    }
    if (verbose) {
        printf("[Qi21Engine] Loaded %s: layers=%u dim=%u heads=%u mlp=%u lora_r=%u stride=%.1f MiB\n",
               qi21_path.c_str(), hdr_.num_layers, hdr_.dim, hdr_.heads, hdr_.mlp_dim,
               hdr_.lora_rank, hdr_.layer_stride / 1048576.0);
    }

    if (!env_.init(verbose)) { unload(); return false; }
    if (!buildKernels()) { unload(); return false; }
    if (!ring_.init(&env_, fd_, hdr_.layers_offset, hdr_.layer_stride, hdr_.num_layers)) {
        unload();
        return false;
    }

    // Load only the two tiny resident global weights: img_in_w (0.5 MiB) & proj_out_w (0.5 MiB)
    cl_int err = CL_SUCCESS;
    size_t img_in_bytes = (size_t)hdr_.dim * hdr_.in_ch * 2;
    size_t proj_out_bytes = (size_t)hdr_.in_ch * hdr_.dim * 2;
    std::vector<uint8_t> tmp(std::max(img_in_bytes, proj_out_bytes));

    if (!preadExact(fd_, tmp.data(), img_in_bytes, (off_t)(hdr_.global_offset + hdr_.global_offsets[G_IMG_IN_W]))) {
        unload(); return false;
    }
    buf_img_in_w_ = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                            img_in_bytes, tmp.data(), &err);
    if (err != CL_SUCCESS) { unload(); return false; }

    if (!preadExact(fd_, tmp.data(), proj_out_bytes, (off_t)(hdr_.global_offset + hdr_.global_offsets[G_PROJ_OUT_W]))) {
        unload(); return false;
    }
    buf_proj_out_w_ = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                              proj_out_bytes, tmp.data(), &err);
    if (err != CL_SUCCESS) { unload(); return false; }

    // Small fixed modulation vector buffers (5 x 4096 floats = 80 KiB)
    size_t mod_vec_bytes = (size_t)hdr_.dim * sizeof(float);
    buf_scale1_    = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY, mod_vec_bytes, nullptr, &err);
    buf_gate1_     = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY, mod_vec_bytes, nullptr, &err);
    buf_scale2_    = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY, mod_vec_bytes, nullptr, &err);
    buf_gate2_     = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY, mod_vec_bytes, nullptr, &err);
    buf_scale_out_ = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY, mod_vec_bytes, nullptr, &err);
    uint16_t zero = 0;
    buf_dummy_kv_  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                             sizeof(zero), &zero, &err);
    return err == CL_SUCCESS;
}

void Qi21Engine::releaseWorkBuffers() {
    auto rel = [&](cl_mem& m) { if (m) { env_.api.clReleaseMemObject(m); m = nullptr; } };
    rel(buf_h_); rel(buf_xnorm_); rel(buf_q_); rel(buf_k_); rel(buf_v_);
    rel(buf_attn_); rel(buf_proj_); rel(buf_lora_tmp_); rel(buf_mlp_gu_); rel(buf_mlp_act_);
    max_M_ = 0;
}

bool Qi21Engine::ensureWorkBuffers(int M) {
    if (M <= max_M_) return true;
    releaseWorkBuffers();
    cl_int err = CL_SUCCESS;
    auto mk = [&](size_t bytes) -> cl_mem {
        cl_mem m = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_WRITE, bytes, nullptr, &err);
        if (err != CL_SUCCESS) fprintf(stderr, "[Qi21Engine] work alloc %.1f MiB failed: %d\n", bytes / 1048576.0, err);
        return m;
    };
    size_t md = (size_t)M * hdr_.dim * 2;
    buf_h_        = mk(md);
    buf_xnorm_    = mk(md);
    buf_q_        = mk(md);
    buf_k_        = mk(md);
    buf_v_        = mk(md);
    buf_attn_     = mk(md);
    buf_proj_     = mk(md);
    buf_lora_tmp_ = mk((size_t)M * std::max<uint32_t>(1, hdr_.lora_rank) * 2);
    buf_mlp_gu_   = mk((size_t)M * hdr_.mlp_dim * 2 * 2);
    buf_mlp_act_  = mk((size_t)M * hdr_.mlp_dim * 2);
    if (err != CL_SUCCESS) { releaseWorkBuffers(); return false; }
    max_M_ = M;
    return true;
}

void Qi21Engine::unload() {
    ring_.destroy();
    if (env_.context) {
        releaseWorkBuffers();
        auto rel = [&](cl_mem& m) { if (m) { env_.api.clReleaseMemObject(m); m = nullptr; } };
        rel(buf_img_in_w_); rel(buf_proj_out_w_);
        rel(buf_scale1_); rel(buf_gate1_); rel(buf_scale2_); rel(buf_gate2_);
        rel(buf_scale_out_); rel(buf_dummy_kv_);
        auto relK = [&](cl_kernel& k) { if (k) { env_.api.clReleaseKernel(k); k = nullptr; } };
        relK(k_gemm_q4_); relK(k_gemm_q8_); relK(k_gemm_fp16_); relK(k_layernorm_mod_); relK(k_rmsnorm_rope_);
        relK(k_flash_attn_); relK(k_residual_gate_); relK(k_swiglu_); relK(k_rmsnorm_f32_f16_); relK(k_gelu_);
        if (program_) { env_.api.clReleaseProgram(program_); program_ = nullptr; }
    }
    env_.destroy();
    if (fd_ >= 0) { close(fd_); fd_ = -1; }
}

bool Qi21Engine::computeTimestepMod(float sigma,
                                    std::vector<float>& scale1, std::vector<float>& gate1,
                                    std::vector<float>& scale2, std::vector<float>& gate2,
                                    std::vector<float>& scale_out) {
    const int D = (int)hdr_.dim;
    // Sinusoidal embedding [256]
    float emb[256];
    for (int i = 0; i < 128; ++i) {
        double freq = std::exp(-std::log(10000.0) * i / 128.0);
        double ang = (1000.0 * sigma) * freq;
        emb[i]       = (float)std::cos(ang);
        emb[128 + i] = (float)std::sin(ang);
    }

    // Stream-read each small modulation matrix from disk & drop page cache immediately
    auto readGlobal = [&](GlobalIdx gi, size_t elems, std::vector<uint16_t>& out) -> bool {
        out.resize(elems);
        off_t off = (off_t)(hdr_.global_offset + hdr_.global_offsets[gi]);
        bool ok = preadExact(fd_, out.data(), elems * 2, off);
#if defined(__linux__) || defined(__ANDROID__)
        posix_fadvise(fd_, off, (off_t)(elems * 2), POSIX_FADV_DONTNEED);
#endif
        return ok;
    };

    std::vector<uint16_t> w;
    std::vector<float> h1(D), temb(D), silu_temb(D), mod(4 * D);

    if (!readGlobal(G_T_LIN1_W, (size_t)D * 256, w)) return false;
    matvecFp16Cpu(emb, w.data(), h1.data(), D, 256);
    for (int i = 0; i < D; ++i) h1[i] = h1[i] / (1.0f + std::exp(-h1[i]));

    if (!readGlobal(G_T_LIN2_W, (size_t)D * D, w)) return false;
    matvecFp16Cpu(h1.data(), w.data(), temb.data(), D, D);
    for (int i = 0; i < D; ++i) silu_temb[i] = temb[i] / (1.0f + std::exp(-temb[i]));

    if (!readGlobal(G_MOD_W, (size_t)4 * D * D, w)) return false;
    matvecFp16Cpu(silu_temb.data(), w.data(), mod.data(), 4 * D, D);

    scale1.assign(mod.begin(), mod.begin() + D);
    gate1.assign(mod.begin() + D, mod.begin() + 2 * D);
    scale2.assign(mod.begin() + 2 * D, mod.begin() + 3 * D);
    gate2.assign(mod.begin() + 3 * D, mod.begin() + 4 * D);

    scale_out.resize(D);
    if (!readGlobal(G_NORM_OUT_W, (size_t)D * D, w)) return false;
    matvecFp16Cpu(silu_temb.data(), w.data(), scale_out.data(), D, D);
    return true;
}

bool Qi21Engine::runQ4Linear(cl_mem X, cl_mem layer_blob, uint64_t q_off, uint64_t sm_off,
                             cl_mem Y, int M, int N, int K) {
    cl_kernel ker = (hdr_.version == kFormatVersionQ8) ? k_gemm_q8_ : k_gemm_q4_;
    cl_uint q_u4 = (cl_uint)(q_off >> 4);
    cl_uint sm_h2 = (cl_uint)(sm_off >> 2);
    env_.api.clSetKernelArg(ker, 0, sizeof(cl_mem), &X);
    env_.api.clSetKernelArg(ker, 1, sizeof(cl_mem), &layer_blob);
    env_.api.clSetKernelArg(ker, 2, sizeof(cl_uint), &q_u4);
    env_.api.clSetKernelArg(ker, 3, sizeof(cl_mem), &layer_blob);
    env_.api.clSetKernelArg(ker, 4, sizeof(cl_uint), &sm_h2);
    env_.api.clSetKernelArg(ker, 5, sizeof(cl_mem), &Y);
    env_.api.clSetKernelArg(ker, 6, sizeof(int), &M);
    env_.api.clSetKernelArg(ker, 7, sizeof(int), &N);
    env_.api.clSetKernelArg(ker, 8, sizeof(int), &K);

    size_t g0 = ceilDiv((size_t)N, 4);
    size_t g1 = ceilDiv((size_t)M, 4);
    size_t lsz[2] = {16, 4};
    size_t gsz[2] = {ceilDiv(g0, 16) * 16, ceilDiv(g1, 4) * 4};
    cl_int err = env_.api.clEnqueueNDRangeKernel(env_.queue, ker, 2, nullptr, gsz, lsz, 0, nullptr, nullptr);
    if (err != CL_SUCCESS) { fprintf(stderr, "[Qi21Engine] gemm_q4/q8 failed: %d\n", err); return false; }
    return true;
}

bool Qi21Engine::runFp16Linear(cl_mem X, cl_mem w_blob, uint64_t w_off,
                               cl_mem Y, int M, int N, int K, bool add_to_y) {
    cl_ulong wo = w_off;
    int add_i = add_to_y ? 1 : 0;
    env_.api.clSetKernelArg(k_gemm_fp16_, 0, sizeof(cl_mem), &X);
    env_.api.clSetKernelArg(k_gemm_fp16_, 1, sizeof(cl_mem), &w_blob);
    env_.api.clSetKernelArg(k_gemm_fp16_, 2, sizeof(cl_ulong), &wo);
    env_.api.clSetKernelArg(k_gemm_fp16_, 3, sizeof(cl_mem), &Y);
    env_.api.clSetKernelArg(k_gemm_fp16_, 4, sizeof(int), &M);
    env_.api.clSetKernelArg(k_gemm_fp16_, 5, sizeof(int), &N);
    env_.api.clSetKernelArg(k_gemm_fp16_, 6, sizeof(int), &K);
    env_.api.clSetKernelArg(k_gemm_fp16_, 7, sizeof(int), &add_i);

    size_t g0 = ceilDiv((size_t)N, 4);
    size_t g1 = ceilDiv((size_t)M, 4);
    size_t lsz[2] = {16, 4};
    size_t gsz[2] = {ceilDiv(g0, 16) * 16, ceilDiv(g1, 4) * 4};
    cl_int err = env_.api.clEnqueueNDRangeKernel(env_.queue, k_gemm_fp16_, 2, nullptr, gsz, lsz, 0, nullptr, nullptr);
    if (err != CL_SUCCESS) { fprintf(stderr, "[Qi21Engine] gemm_fp16 failed: %d\n", err); return false; }
    return true;
}

bool Qi21Engine::runLoRABranch(cl_mem X, cl_mem layer_blob, uint64_t la_off, uint64_t lb_off,
                               cl_mem Y, int M, int N, int K) {
    if (hdr_.lora_rank == 0) return true;
    int R = (int)hdr_.lora_rank;
    if (!runFp16Linear(X, layer_blob, la_off, buf_lora_tmp_, M, R, K, false)) return false;
    if (!runFp16Linear(buf_lora_tmp_, layer_blob, lb_off, Y, M, N, R, true)) return false;
    return true;
}

bool Qi21Engine::embedText(const float* text_hidden, int L, std::vector<uint16_t>& txt_h_fp16) {
    const int D = (int)hdr_.dim;
    cl_int err = CL_SUCCESS;
    // Temporarily load txt_norm_w + txt_in_w1 + txt_in_w2 (~64 MiB), run on GPU, immediately free.
    size_t g_txt_bytes = hdr_.global_offsets[G_IMG_IN_W];  // everything before img_in_w
    std::vector<uint8_t> gtmp(g_txt_bytes);
    if (!preadExact(fd_, gtmp.data(), g_txt_bytes, (off_t)hdr_.global_offset)) return false;
#if defined(__linux__) || defined(__ANDROID__)
    posix_fadvise(fd_, (off_t)hdr_.global_offset, (off_t)g_txt_bytes, POSIX_FADV_DONTNEED);
#endif

    cl_mem b_gw  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR, g_txt_bytes, gtmp.data(), &err);
    cl_mem b_in  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR, (size_t)L * D * 4, (void*)text_hidden, &err);
    cl_mem b_t1  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_WRITE, (size_t)L * D * 2, nullptr, &err);
    cl_mem b_t2  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_WRITE, (size_t)L * D * 2, nullptr, &err);
    if (err != CL_SUCCESS) return false;

    // 1. RMSNorm fp32 -> fp16
    cl_ulong nw_off = hdr_.global_offsets[G_TXT_NORM_W];
    env_.api.clSetKernelArg(k_rmsnorm_f32_f16_, 0, sizeof(cl_mem), &b_in);
    env_.api.clSetKernelArg(k_rmsnorm_f32_f16_, 1, sizeof(cl_mem), &b_gw);
    env_.api.clSetKernelArg(k_rmsnorm_f32_f16_, 2, sizeof(cl_ulong), &nw_off);
    env_.api.clSetKernelArg(k_rmsnorm_f32_f16_, 3, sizeof(cl_mem), &b_t1);
    env_.api.clSetKernelArg(k_rmsnorm_f32_f16_, 4, sizeof(int), &L);
    env_.api.clSetKernelArg(k_rmsnorm_f32_f16_, 5, sizeof(int), &D);
    size_t lsz = 128, gsz = (size_t)L * 128;
    env_.api.clEnqueueNDRangeKernel(env_.queue, k_rmsnorm_f32_f16_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);

    // 2. in_layer + GELU(tanh) + out_layer
    runFp16Linear(b_t1, b_gw, hdr_.global_offsets[G_TXT_IN_W1], b_t2, L, D, D, false);
    int total = L * D;
    env_.api.clSetKernelArg(k_gelu_, 0, sizeof(cl_mem), &b_t2);
    env_.api.clSetKernelArg(k_gelu_, 1, sizeof(int), &total);
    size_t g_gelu = (size_t)total;
    env_.api.clEnqueueNDRangeKernel(env_.queue, k_gelu_, 1, nullptr, &g_gelu, nullptr, 0, nullptr, nullptr);
    runFp16Linear(b_t2, b_gw, hdr_.global_offsets[G_TXT_IN_W2], b_t1, L, D, D, false);

    txt_h_fp16.resize((size_t)L * D);
    env_.api.clEnqueueReadBuffer(env_.queue, b_t1, CL_TRUE, 0, (size_t)L * D * 2, txt_h_fp16.data(), 0, nullptr, nullptr);

    env_.api.clReleaseMemObject(b_gw);
    env_.api.clReleaseMemObject(b_in);
    env_.api.clReleaseMemObject(b_t1);
    env_.api.clReleaseMemObject(b_t2);
    return true;
}

bool Qi21Engine::embedImage(const float* latents_fp32, int N, std::vector<uint16_t>& img_h_fp16) {
    const int D = (int)hdr_.dim;
    const int C = (int)hdr_.in_ch;
    cl_int err = CL_SUCCESS;
    std::vector<uint16_t> lat_f16((size_t)N * C);
    for (size_t i = 0; i < lat_f16.size(); ++i) lat_f16[i] = fp32ToFp16(latents_fp32[i]);
    cl_mem b_in  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                           lat_f16.size() * 2, lat_f16.data(), &err);
    cl_mem b_out = env_.api.clCreateBuffer(env_.context, CL_MEM_WRITE_ONLY, (size_t)N * D * 2, nullptr, &err);
    if (err != CL_SUCCESS) {
        if (b_in) env_.api.clReleaseMemObject(b_in);
        if (b_out) env_.api.clReleaseMemObject(b_out);
        return false;
    }
    runFp16Linear(b_in, buf_img_in_w_, 0, b_out, N, D, C, false);
    img_h_fp16.resize((size_t)N * D);
    env_.api.clEnqueueReadBuffer(env_.queue, b_out, CL_TRUE, 0, (size_t)N * D * 2, img_h_fp16.data(), 0, nullptr, nullptr);
    env_.api.clReleaseMemObject(b_in);
    env_.api.clReleaseMemObject(b_out);
    return true;
}

bool Qi21Engine::runPrefix(const uint16_t* txt_h_fp16, int P,
                           const float* rope_cos, const float* rope_sin,
                           std::vector<std::vector<uint16_t>>& prefix_k,
                           std::vector<std::vector<uint16_t>>& prefix_v,
                           StepTimings* timings,
                           int override_layers,
                           int b0s, int b0e, int b1s, int b1e) {
    auto t0 = std::chrono::steady_clock::now();
    const int D = (int)hdr_.dim;
    const int H = (int)hdr_.heads;
    const int MLP = (int)hdr_.mlp_dim;
    const int nlayers = override_layers > 0 ? override_layers : (int)hdr_.num_layers;

    if (!ensureWorkBuffers(P)) return false;

    std::vector<float> s1, g1, s2, g2, sout;
    if (!computeTimestepMod(0.0f, s1, g1, s2, g2, sout)) return false;

    cl_int err = CL_SUCCESS;
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_h_, CL_FALSE, 0, (size_t)P * D * 2, txt_h_fp16, 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_scale1_, CL_FALSE, 0, (size_t)D * 4, s1.data(), 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_gate1_,  CL_FALSE, 0, (size_t)D * 4, g1.data(), 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_scale2_, CL_FALSE, 0, (size_t)D * 4, s2.data(), 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_gate2_,  CL_FALSE, 0, (size_t)D * 4, g2.data(), 0, nullptr, nullptr);

    cl_mem b_cos = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                           (size_t)P * 64 * 4, (void*)rope_cos, &err);
    cl_mem b_sin = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                           (size_t)P * 64 * 4, (void*)rope_sin, &err);

    prefix_k.resize(nlayers);
    prefix_v.resize(nlayers);

    ring_.beginPass(nlayers);
    for (int i = 0; i < nlayers; ++i) {
        cl_mem blob = ring_.acquire(i);
        if (!blob) { ring_.endPass(); return false; }

        // 1. LayerNorm + scale1
        {
            env_.api.clSetKernelArg(k_layernorm_mod_, 0, sizeof(cl_mem), &buf_h_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 1, sizeof(cl_mem), &buf_scale1_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 2, sizeof(cl_mem), &buf_xnorm_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 3, sizeof(int), &P);
            env_.api.clSetKernelArg(k_layernorm_mod_, 4, sizeof(int), &D);
            size_t lsz = 128, gsz = (size_t)P * 128;
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_layernorm_mod_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
        }
        // 2. Q, K, V (Q4_K + DMD2 LoRA branch)
        runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_Q_Q], hdr_.layer_offsets[L_TO_Q_SM], buf_q_, P, D, D);
        runLoRABranch(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_Q_LA], hdr_.layer_offsets[L_TO_Q_LB], buf_q_, P, D, D);

        runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_K_Q], hdr_.layer_offsets[L_TO_K_SM], buf_k_, P, D, D);
        runLoRABranch(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_K_LA], hdr_.layer_offsets[L_TO_K_LB], buf_k_, P, D, D);

        runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_V_Q], hdr_.layer_offsets[L_TO_V_SM], buf_v_, P, D, D);
        runLoRABranch(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_V_LA], hdr_.layer_offsets[L_TO_V_LB], buf_v_, P, D, D);

        // 3. RMSNorm + RoPE on Q, K
        {
            size_t lsz = 64, gsz = (size_t)P * H * 64;
            cl_ulong nq_o = hdr_.layer_offsets[L_NORM_Q];
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 0, sizeof(cl_mem), &buf_q_);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 1, sizeof(cl_mem), &blob);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 2, sizeof(cl_ulong), &nq_o);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 3, sizeof(cl_mem), &b_cos);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 4, sizeof(cl_mem), &b_sin);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 5, sizeof(int), &P);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 6, sizeof(int), &H);
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_rmsnorm_rope_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);

            cl_ulong nk_o = hdr_.layer_offsets[L_NORM_K];
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 0, sizeof(cl_mem), &buf_k_);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 2, sizeof(cl_ulong), &nk_o);
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_rmsnorm_rope_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
        }

        // Save K/V for this layer (async readback before finish)
        prefix_k[i].resize((size_t)P * D);
        prefix_v[i].resize((size_t)P * D);
        env_.api.clEnqueueReadBuffer(env_.queue, buf_k_, CL_FALSE, 0, (size_t)P * D * 2, prefix_k[i].data(), 0, nullptr, nullptr);
        env_.api.clEnqueueReadBuffer(env_.queue, buf_v_, CL_FALSE, 0, (size_t)P * D * 2, prefix_v[i].data(), 0, nullptr, nullptr);

        // If this is the last layer, we don't even need attn/MLP for prefix pass (only K/V are outputs)!
        if (i + 1 < nlayers) {
            // 4. Causal FlashAttention-2 (P_past = 0, is_causal = 1)
            {
                int P_past = 0, causal = 1;
                env_.api.clSetKernelArg(k_flash_attn_, 0, sizeof(cl_mem), &buf_q_);
                env_.api.clSetKernelArg(k_flash_attn_, 1, sizeof(cl_mem), &buf_dummy_kv_);
                env_.api.clSetKernelArg(k_flash_attn_, 2, sizeof(cl_mem), &buf_dummy_kv_);
                env_.api.clSetKernelArg(k_flash_attn_, 3, sizeof(cl_mem), &buf_k_);
                env_.api.clSetKernelArg(k_flash_attn_, 4, sizeof(cl_mem), &buf_v_);
                env_.api.clSetKernelArg(k_flash_attn_, 5, sizeof(cl_mem), &buf_attn_);
                env_.api.clSetKernelArg(k_flash_attn_, 6, sizeof(int), &P);
                env_.api.clSetKernelArg(k_flash_attn_, 7, sizeof(int), &P_past);
                env_.api.clSetKernelArg(k_flash_attn_, 8, sizeof(int), &H);
                env_.api.clSetKernelArg(k_flash_attn_, 9, sizeof(int), &causal);
                env_.api.clSetKernelArg(k_flash_attn_, 10, sizeof(int), &b0s);
                env_.api.clSetKernelArg(k_flash_attn_, 11, sizeof(int), &b0e);
                env_.api.clSetKernelArg(k_flash_attn_, 12, sizeof(int), &b1s);
                env_.api.clSetKernelArg(k_flash_attn_, 13, sizeof(int), &b1e);
                size_t lsz = 32, gsz = ceilDiv((size_t)P, 4) * (size_t)H * 32;
                env_.api.clEnqueueNDRangeKernel(env_.queue, k_flash_attn_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
            }
            // 5. to_out (Q4_K + LoRA) + residual(gate1)
            runQ4Linear(buf_attn_, blob, hdr_.layer_offsets[L_TO_OUT_Q], hdr_.layer_offsets[L_TO_OUT_SM], buf_proj_, P, D, D);
            runLoRABranch(buf_attn_, blob, hdr_.layer_offsets[L_TO_OUT_LA], hdr_.layer_offsets[L_TO_OUT_LB], buf_proj_, P, D, D);
            {
                env_.api.clSetKernelArg(k_residual_gate_, 0, sizeof(cl_mem), &buf_h_);
                env_.api.clSetKernelArg(k_residual_gate_, 1, sizeof(cl_mem), &buf_proj_);
                env_.api.clSetKernelArg(k_residual_gate_, 2, sizeof(cl_mem), &buf_gate1_);
                env_.api.clSetKernelArg(k_residual_gate_, 3, sizeof(int), &P);
                env_.api.clSetKernelArg(k_residual_gate_, 4, sizeof(int), &D);
                size_t gsz[2] = {(size_t)D, (size_t)P};
                env_.api.clEnqueueNDRangeKernel(env_.queue, k_residual_gate_, 2, nullptr, gsz, nullptr, 0, nullptr, nullptr);
            }
            // 6. LayerNorm + scale2 -> MLP (gate_up -> SwiGLU -> mlp_out) + residual(gate2)
            {
                env_.api.clSetKernelArg(k_layernorm_mod_, 0, sizeof(cl_mem), &buf_h_);
                env_.api.clSetKernelArg(k_layernorm_mod_, 1, sizeof(cl_mem), &buf_scale2_);
                env_.api.clSetKernelArg(k_layernorm_mod_, 2, sizeof(cl_mem), &buf_xnorm_);
                env_.api.clSetKernelArg(k_layernorm_mod_, 3, sizeof(int), &P);
                env_.api.clSetKernelArg(k_layernorm_mod_, 4, sizeof(int), &D);
                size_t lsz = 128, gsz = (size_t)P * 128;
                env_.api.clEnqueueNDRangeKernel(env_.queue, k_layernorm_mod_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
            }
            runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_GATE_UP_Q], hdr_.layer_offsets[L_GATE_UP_SM],
                        buf_mlp_gu_, P, MLP * 2, D);
            {
                env_.api.clSetKernelArg(k_swiglu_, 0, sizeof(cl_mem), &buf_mlp_gu_);
                env_.api.clSetKernelArg(k_swiglu_, 1, sizeof(cl_mem), &buf_mlp_act_);
                env_.api.clSetKernelArg(k_swiglu_, 2, sizeof(int), &P);
                env_.api.clSetKernelArg(k_swiglu_, 3, sizeof(int), &MLP);
                size_t gsz[2] = {(size_t)MLP, (size_t)P};
                env_.api.clEnqueueNDRangeKernel(env_.queue, k_swiglu_, 2, nullptr, gsz, nullptr, 0, nullptr, nullptr);
            }
            runQ4Linear(buf_mlp_act_, blob, hdr_.layer_offsets[L_MLP_OUT_Q], hdr_.layer_offsets[L_MLP_OUT_SM],
                        buf_proj_, P, D, MLP);
            {
                env_.api.clSetKernelArg(k_residual_gate_, 0, sizeof(cl_mem), &buf_h_);
                env_.api.clSetKernelArg(k_residual_gate_, 1, sizeof(cl_mem), &buf_proj_);
                env_.api.clSetKernelArg(k_residual_gate_, 2, sizeof(cl_mem), &buf_gate2_);
                env_.api.clSetKernelArg(k_residual_gate_, 3, sizeof(int), &P);
                env_.api.clSetKernelArg(k_residual_gate_, 4, sizeof(int), &D);
                size_t gsz[2] = {(size_t)D, (size_t)P};
                env_.api.clEnqueueNDRangeKernel(env_.queue, k_residual_gate_, 2, nullptr, gsz, nullptr, 0, nullptr, nullptr);
            }
        }

        // Wait for this layer's GPU work to finish before releasing its ring slot for prefetch!
        env_.api.clFinish(env_.queue);
        ring_.release(i);
    }
    ring_.endPass();

    env_.api.clReleaseMemObject(b_cos);
    env_.api.clReleaseMemObject(b_sin);

    if (timings) {
        auto t1 = std::chrono::steady_clock::now();
        timings->total_ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        timings->io_ms = ring_.totalIoMs();
        timings->gpu_ms = timings->total_ms;
        readMemoryMB(timings->cur_rss_mb, timings->peak_rss_mb);
    }
    return true;
}

bool Qi21Engine::runStep(const float* latents_fp32, int N, float sigma,
                         const float* rope_cos, const float* rope_sin,
                         const std::vector<std::vector<uint16_t>>& prefix_k,
                         const std::vector<std::vector<uint16_t>>& prefix_v,
                         int P,
                         std::vector<float>& velocity_fp32,
                         StepTimings* timings,
                         int override_layers) {
    auto t0 = std::chrono::steady_clock::now();
    const int D = (int)hdr_.dim;
    const int H = (int)hdr_.heads;
    const int MLP = (int)hdr_.mlp_dim;
    const int C = (int)hdr_.in_ch;
    const int nlayers = override_layers > 0 ? override_layers : (int)hdr_.num_layers;

    if (!ensureWorkBuffers(N)) return false;

    std::vector<float> s1, g1, s2, g2, sout;
    if (!computeTimestepMod(sigma, s1, g1, s2, g2, sout)) return false;

    cl_int err = CL_SUCCESS;
    std::vector<uint16_t> lat_f16((size_t)N * C);
    for (size_t i = 0; i < lat_f16.size(); ++i) lat_f16[i] = fp32ToFp16(latents_fp32[i]);

    cl_mem b_lat = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_WRITE | CL_MEM_COPY_HOST_PTR,
                                           lat_f16.size() * 2, lat_f16.data(), &err);
    cl_mem b_cos = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                           (size_t)N * 64 * 4, (void*)rope_cos, &err);
    cl_mem b_sin = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR,
                                           (size_t)N * 64 * 4, (void*)rope_sin, &err);
    cl_mem b_pk  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY,
                                           std::max<size_t>(2, (size_t)P * D * 2), nullptr, &err);
    cl_mem b_pv  = env_.api.clCreateBuffer(env_.context, CL_MEM_READ_ONLY,
                                           std::max<size_t>(2, (size_t)P * D * 2), nullptr, &err);

    env_.api.clEnqueueWriteBuffer(env_.queue, buf_scale1_,    CL_FALSE, 0, (size_t)D * 4, s1.data(), 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_gate1_,     CL_FALSE, 0, (size_t)D * 4, g1.data(), 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_scale2_,    CL_FALSE, 0, (size_t)D * 4, s2.data(), 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_gate2_,     CL_FALSE, 0, (size_t)D * 4, g2.data(), 0, nullptr, nullptr);
    env_.api.clEnqueueWriteBuffer(env_.queue, buf_scale_out_, CL_FALSE, 0, (size_t)D * 4, sout.data(), 0, nullptr, nullptr);

    // img_in: [N, 64] -> buf_h_ [N, 4096]
    runFp16Linear(b_lat, buf_img_in_w_, 0, buf_h_, N, D, C, false);

    ring_.beginPass(nlayers);
    for (int i = 0; i < nlayers; ++i) {
        cl_mem blob = ring_.acquire(i);
        if (!blob) { ring_.endPass(); return false; }

        if (P > 0) {
            int kv_idx = i % (int)prefix_k.size();
            env_.api.clEnqueueWriteBuffer(env_.queue, b_pk, CL_FALSE, 0, (size_t)P * D * 2, prefix_k[kv_idx].data(), 0, nullptr, nullptr);
            env_.api.clEnqueueWriteBuffer(env_.queue, b_pv, CL_FALSE, 0, (size_t)P * D * 2, prefix_v[kv_idx].data(), 0, nullptr, nullptr);
        }

        // 1. LayerNorm + scale1
        {
            env_.api.clSetKernelArg(k_layernorm_mod_, 0, sizeof(cl_mem), &buf_h_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 1, sizeof(cl_mem), &buf_scale1_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 2, sizeof(cl_mem), &buf_xnorm_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 3, sizeof(int), &N);
            env_.api.clSetKernelArg(k_layernorm_mod_, 4, sizeof(int), &D);
            size_t lsz = 128, gsz = (size_t)N * 128;
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_layernorm_mod_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
        }
        // 2. Q, K, V (Q4_K + LoRA branch)
        runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_Q_Q], hdr_.layer_offsets[L_TO_Q_SM], buf_q_, N, D, D);
        runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_K_Q], hdr_.layer_offsets[L_TO_K_SM], buf_k_, N, D, D);
        runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_V_Q], hdr_.layer_offsets[L_TO_V_SM], buf_v_, N, D, D);
        runLoRABranch(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_Q_LA], hdr_.layer_offsets[L_TO_Q_LB], buf_q_, N, D, D);
        runLoRABranch(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_K_LA], hdr_.layer_offsets[L_TO_K_LB], buf_k_, N, D, D);
        runLoRABranch(buf_xnorm_, blob, hdr_.layer_offsets[L_TO_V_LA], hdr_.layer_offsets[L_TO_V_LB], buf_v_, N, D, D);
        // 3. RMSNorm + RoPE on Q, K
        {
            size_t lsz = 64, gsz = (size_t)N * H * 64;
            cl_ulong nq_o = hdr_.layer_offsets[L_NORM_Q];
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 0, sizeof(cl_mem), &buf_q_);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 1, sizeof(cl_mem), &blob);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 2, sizeof(cl_ulong), &nq_o);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 3, sizeof(cl_mem), &b_cos);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 4, sizeof(cl_mem), &b_sin);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 5, sizeof(int), &N);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 6, sizeof(int), &H);
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_rmsnorm_rope_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);

            cl_ulong nk_o = hdr_.layer_offsets[L_NORM_K];
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 0, sizeof(cl_mem), &buf_k_);
            env_.api.clSetKernelArg(k_rmsnorm_rope_, 2, sizeof(cl_ulong), &nk_o);
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_rmsnorm_rope_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
        }
        // 4. FlashAttention-2 (non-causal over [past_P, cur_N])
        {
            int causal = 0;
            env_.api.clSetKernelArg(k_flash_attn_, 0, sizeof(cl_mem), &buf_q_);
            env_.api.clSetKernelArg(k_flash_attn_, 1, sizeof(cl_mem), &b_pk);
            env_.api.clSetKernelArg(k_flash_attn_, 2, sizeof(cl_mem), &b_pv);
            env_.api.clSetKernelArg(k_flash_attn_, 3, sizeof(cl_mem), &buf_k_);
            env_.api.clSetKernelArg(k_flash_attn_, 4, sizeof(cl_mem), &buf_v_);
            env_.api.clSetKernelArg(k_flash_attn_, 5, sizeof(cl_mem), &buf_attn_);
            env_.api.clSetKernelArg(k_flash_attn_, 6, sizeof(int), &N);
            env_.api.clSetKernelArg(k_flash_attn_, 7, sizeof(int), &P);
            env_.api.clSetKernelArg(k_flash_attn_, 8, sizeof(int), &H);
            int z0 = 0;
            env_.api.clSetKernelArg(k_flash_attn_, 9, sizeof(int), &causal);
            env_.api.clSetKernelArg(k_flash_attn_, 10, sizeof(int), &z0);
            env_.api.clSetKernelArg(k_flash_attn_, 11, sizeof(int), &z0);
            env_.api.clSetKernelArg(k_flash_attn_, 12, sizeof(int), &z0);
            env_.api.clSetKernelArg(k_flash_attn_, 13, sizeof(int), &z0);
            size_t lsz = 32, gsz = ceilDiv((size_t)N, 4) * (size_t)H * 32;
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_flash_attn_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
        }
        // 5. to_out (Q4_K + LoRA) + residual(gate1)
        runQ4Linear(buf_attn_, blob, hdr_.layer_offsets[L_TO_OUT_Q], hdr_.layer_offsets[L_TO_OUT_SM], buf_proj_, N, D, D);
        runLoRABranch(buf_attn_, blob, hdr_.layer_offsets[L_TO_OUT_LA], hdr_.layer_offsets[L_TO_OUT_LB], buf_proj_, N, D, D);
        {
            env_.api.clSetKernelArg(k_residual_gate_, 0, sizeof(cl_mem), &buf_h_);
            env_.api.clSetKernelArg(k_residual_gate_, 1, sizeof(cl_mem), &buf_proj_);
            env_.api.clSetKernelArg(k_residual_gate_, 2, sizeof(cl_mem), &buf_gate1_);
            env_.api.clSetKernelArg(k_residual_gate_, 3, sizeof(int), &N);
            env_.api.clSetKernelArg(k_residual_gate_, 4, sizeof(int), &D);
            size_t gsz[2] = {(size_t)D, (size_t)N};
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_residual_gate_, 2, nullptr, gsz, nullptr, 0, nullptr, nullptr);
        }
        // 6. LayerNorm + scale2 -> MLP -> residual(gate2)
        {
            env_.api.clSetKernelArg(k_layernorm_mod_, 0, sizeof(cl_mem), &buf_h_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 1, sizeof(cl_mem), &buf_scale2_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 2, sizeof(cl_mem), &buf_xnorm_);
            env_.api.clSetKernelArg(k_layernorm_mod_, 3, sizeof(int), &N);
            env_.api.clSetKernelArg(k_layernorm_mod_, 4, sizeof(int), &D);
            size_t lsz = 128, gsz = (size_t)N * 128;
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_layernorm_mod_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
        }
        runQ4Linear(buf_xnorm_, blob, hdr_.layer_offsets[L_GATE_UP_Q], hdr_.layer_offsets[L_GATE_UP_SM],
                    buf_mlp_gu_, N, MLP * 2, D);
        {
            env_.api.clSetKernelArg(k_swiglu_, 0, sizeof(cl_mem), &buf_mlp_gu_);
            env_.api.clSetKernelArg(k_swiglu_, 1, sizeof(cl_mem), &buf_mlp_act_);
            env_.api.clSetKernelArg(k_swiglu_, 2, sizeof(int), &N);
            env_.api.clSetKernelArg(k_swiglu_, 3, sizeof(int), &MLP);
            size_t gsz[2] = {(size_t)MLP, (size_t)N};
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_swiglu_, 2, nullptr, gsz, nullptr, 0, nullptr, nullptr);
        }
        runQ4Linear(buf_mlp_act_, blob, hdr_.layer_offsets[L_MLP_OUT_Q], hdr_.layer_offsets[L_MLP_OUT_SM],
                    buf_proj_, N, D, MLP);
        {
            env_.api.clSetKernelArg(k_residual_gate_, 0, sizeof(cl_mem), &buf_h_);
            env_.api.clSetKernelArg(k_residual_gate_, 1, sizeof(cl_mem), &buf_proj_);
            env_.api.clSetKernelArg(k_residual_gate_, 2, sizeof(cl_mem), &buf_gate2_);
            env_.api.clSetKernelArg(k_residual_gate_, 3, sizeof(int), &N);
            env_.api.clSetKernelArg(k_residual_gate_, 4, sizeof(int), &D);
            size_t gsz[2] = {(size_t)D, (size_t)N};
            env_.api.clEnqueueNDRangeKernel(env_.queue, k_residual_gate_, 2, nullptr, gsz, nullptr, 0, nullptr, nullptr);
        }

        env_.api.clFinish(env_.queue);
        ring_.release(i);
    }
    ring_.endPass();

    // Final norm_out + proj_out
    {
        env_.api.clSetKernelArg(k_layernorm_mod_, 0, sizeof(cl_mem), &buf_h_);
        env_.api.clSetKernelArg(k_layernorm_mod_, 1, sizeof(cl_mem), &buf_scale_out_);
        env_.api.clSetKernelArg(k_layernorm_mod_, 2, sizeof(cl_mem), &buf_xnorm_);
        env_.api.clSetKernelArg(k_layernorm_mod_, 3, sizeof(int), &N);
        env_.api.clSetKernelArg(k_layernorm_mod_, 4, sizeof(int), &D);
        size_t lsz = 128, gsz = (size_t)N * 128;
        env_.api.clEnqueueNDRangeKernel(env_.queue, k_layernorm_mod_, 1, nullptr, &gsz, &lsz, 0, nullptr, nullptr);
    }
    runFp16Linear(buf_xnorm_, buf_proj_out_w_, 0, b_lat, N, C, D, false);

    env_.api.clEnqueueReadBuffer(env_.queue, b_lat, CL_TRUE, 0, lat_f16.size() * 2, lat_f16.data(), 0, nullptr, nullptr);
    velocity_fp32.resize(lat_f16.size());
    for (size_t i = 0; i < lat_f16.size(); ++i) velocity_fp32[i] = fp16ToFp32(lat_f16[i]);

    env_.api.clReleaseMemObject(b_lat);
    env_.api.clReleaseMemObject(b_cos);
    env_.api.clReleaseMemObject(b_sin);
    env_.api.clReleaseMemObject(b_pk);
    env_.api.clReleaseMemObject(b_pv);

    if (timings) {
        auto t1 = std::chrono::steady_clock::now();
        timings->total_ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        timings->io_ms = ring_.totalIoMs();
        timings->gpu_ms = timings->total_ms;
        readMemoryMB(timings->cur_rss_mb, timings->peak_rss_mb);
    }
    return true;
}

bool Qi21Engine::denoise2Step(const float* noise_fp32, int N,
                              const float* rope_cos_target, const float* rope_sin_target,
                              const std::vector<std::vector<uint16_t>>& prefix_k,
                              const std::vector<std::vector<uint16_t>>& prefix_v,
                              int P,
                              std::vector<float>& out_latents_fp32,
                              std::function<void(int, double)> step_cb,
                              int override_layers) {
    const float sigmas[3] = {1.0f, 0.5f, 0.0f};
    const int C = (int)hdr_.in_ch;
    out_latents_fp32.assign(noise_fp32, noise_fp32 + (size_t)N * C);
    std::vector<float> vel;
    for (int s = 0; s < 2; ++s) {
        StepTimings tm;
        if (!runStep(out_latents_fp32.data(), N, sigmas[s], rope_cos_target, rope_sin_target,
                     prefix_k, prefix_v, P, vel, &tm, override_layers)) {
            return false;
        }
        float dt = sigmas[s + 1] - sigmas[s];
        for (size_t i = 0; i < out_latents_fp32.size(); ++i) {
            out_latents_fp32[i] += dt * vel[i];
        }
        if (step_cb) step_cb(s, tm.total_ms);
    }
    return true;
}

}  // namespace qi21
