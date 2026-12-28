#include "htp_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#if defined(__linux__) || defined(__ANDROID__)
#include <linux/dma-buf.h>
#endif

#if defined(__ARM_NEON) && defined(__ARM_FP16_FORMAT_IEEE)
#include <arm_neon.h>
#endif

#include "AEEStdErr.h"
#include "qi21_htp.h"
#include "remote.h"

namespace {

constexpr int kRpcMemHeapIdSystem = 25;
constexpr uint32_t kRpcMemDefaultFlags = 1;
constexpr uint32_t kQi21FlagSkipPostQkv = 1u;
constexpr uint32_t kQi21FlagFirstLayer = 2u;
constexpr uint32_t kQi21FlagNeedKvOut = 4u;
constexpr int kProfSlots = 12;

using RpcmemAllocFn = void* (*)(int heapid, uint32_t flags, int size);
using RpcmemFreeFn = void (*)(void* po);
using RpcmemToFdFn = int (*)(void* po);
using FastrpcMmapFn = int (*)(int domain, int fd, void* addr, int offset, size_t length, enum fastrpc_map_flags flags);
using FastrpcMunmapFn = int (*)(int domain, int fd, void* addr, size_t length);
using RemoteSessionControlFn = int (*)(uint32_t req, void* data, uint32_t datalen);
using RemoteHandleControlFn = int (*)(uint32_t req, void* data, uint32_t datalen);
using RemoteHandle64OpenFn = int (*)(const char* name, remote_handle64* ph);
using RemoteHandle64InvokeFn = int (*)(remote_handle64 h, uint32_t dwScalars, remote_arg* pra);
using RemoteHandle64CloseFn = int (*)(remote_handle64 h);

struct RpcApi {
    std::mutex mu;
    bool attempted = false;
    bool loaded = false;
    void* lib = nullptr;
    RpcmemAllocFn alloc = nullptr;
    RpcmemFreeFn free_fn = nullptr;
    RpcmemToFdFn to_fd = nullptr;
    FastrpcMmapFn mmap_fn = nullptr;
    FastrpcMunmapFn munmap_fn = nullptr;
    RemoteSessionControlFn sctrl = nullptr;
    RemoteHandleControlFn hctrl = nullptr;
    RemoteHandle64OpenFn open_fn = nullptr;
    RemoteHandle64InvokeFn invoke_fn = nullptr;
    RemoteHandle64CloseFn close_fn = nullptr;
    std::string error;
};

RpcApi g_rpc;

bool ensureRpcLoaded(std::string* out_err) {
    std::lock_guard<std::mutex> lk(g_rpc.mu);
    if (g_rpc.attempted) {
        if (!g_rpc.loaded && out_err) *out_err = g_rpc.error;
        return g_rpc.loaded;
    }
    g_rpc.attempted = true;
    const char* candidates[] = {"/vendor/lib64/libcdsprpc.so", "libcdsprpc.so"};
    for (const char* path : candidates) {
        g_rpc.lib = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
        if (g_rpc.lib) break;
    }
    if (!g_rpc.lib) {
        const char* d = dlerror();
        g_rpc.error = std::string("dlopen libcdsprpc.so failed: ") + (d ? d : "unavailable");
        if (out_err) *out_err = g_rpc.error;
        return false;
    }
    g_rpc.alloc = reinterpret_cast<RpcmemAllocFn>(dlsym(g_rpc.lib, "rpcmem_alloc"));
    g_rpc.free_fn = reinterpret_cast<RpcmemFreeFn>(dlsym(g_rpc.lib, "rpcmem_free"));
    g_rpc.to_fd = reinterpret_cast<RpcmemToFdFn>(dlsym(g_rpc.lib, "rpcmem_to_fd"));
    g_rpc.mmap_fn = reinterpret_cast<FastrpcMmapFn>(dlsym(g_rpc.lib, "fastrpc_mmap"));
    g_rpc.munmap_fn = reinterpret_cast<FastrpcMunmapFn>(dlsym(g_rpc.lib, "fastrpc_munmap"));
    g_rpc.sctrl = reinterpret_cast<RemoteSessionControlFn>(dlsym(g_rpc.lib, "remote_session_control"));
    g_rpc.hctrl = reinterpret_cast<RemoteHandleControlFn>(dlsym(g_rpc.lib, "remote_handle_control"));
    g_rpc.open_fn = reinterpret_cast<RemoteHandle64OpenFn>(dlsym(g_rpc.lib, "remote_handle64_open"));
    g_rpc.invoke_fn = reinterpret_cast<RemoteHandle64InvokeFn>(dlsym(g_rpc.lib, "remote_handle64_invoke"));
    g_rpc.close_fn = reinterpret_cast<RemoteHandle64CloseFn>(dlsym(g_rpc.lib, "remote_handle64_close"));
    g_rpc.loaded = g_rpc.alloc && g_rpc.free_fn && g_rpc.to_fd && g_rpc.mmap_fn &&
                   g_rpc.munmap_fn && g_rpc.sctrl && g_rpc.open_fn && g_rpc.invoke_fn && g_rpc.close_fn;
    if (!g_rpc.loaded) {
        g_rpc.error = "libcdsprpc.so missing required FastRPC symbols";
        if (out_err) *out_err = g_rpc.error;
    }
    return g_rpc.loaded;
}

int queryCdspArchVersion(std::string* out_err) {
    if (!g_rpc.hctrl) {
        if (out_err) *out_err = "remote_handle_control unavailable";
        return 0;
    }
    struct remote_dsp_capability cap{};
    cap.domain = CDSP_DOMAIN_ID;
    cap.attribute_ID = ARCH_VER;
    if (g_rpc.hctrl(DSPRPC_GET_DSP_INFO, &cap, sizeof(cap)) != AEE_SUCCESS) {
        if (out_err) *out_err = "DSPRPC_GET_DSP_INFO(ARCH_VER) failed";
        return 0;
    }
    uint32_t v = cap.capability & 0xffu;
    int arch = static_cast<int>((v >> 4) * 10u + (v & 0x0fu));
    if (arch <= 0) {
        if (out_err) *out_err = "CDSP returned invalid ARCH_VER";
        return 0;
    }
    return arch;
}

bool isReadableFile(const std::string& path) {
    struct stat st{};
    return !path.empty() && stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

bool findSkelOnAdspPath(int arch_ver, std::string* out_path) {
    if (arch_ver <= 0) return false;
    const std::string name = "libqi21_htp_v" + std::to_string(arch_ver) + ".so";
    const char* env_path = getenv("ADSP_LIBRARY_PATH");
    if (env_path && *env_path) {
        std::string s(env_path);
        size_t pos = 0;
        while (pos <= s.size()) {
            size_t sep = s.find(';', pos);
            std::string dir = (sep == std::string::npos) ? s.substr(pos) : s.substr(pos, sep - pos);
            if (!dir.empty()) {
                std::string full = (dir.back() == '/') ? (dir + name) : (dir + "/" + name);
                if (isReadableFile(full)) {
                    if (out_path) *out_path = full;
                    return true;
                }
            }
            if (sep == std::string::npos) break;
            pos = sep + 1;
        }
    }
    const std::string sys_cand = "/vendor/dsp/cdsp/" + name;
    if (isReadableFile(sys_cand)) {
        if (out_path) *out_path = sys_cand;
        return true;
    }
    return false;
}

inline void dmaBufSync(int fd, uint64_t flags) {
#if (defined(__linux__) || defined(__ANDROID__)) && defined(DMA_BUF_IOCTL_SYNC)
    if (fd < 0) return;
    struct dma_buf_sync sync{};
    sync.flags = flags;
    (void)ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync);
#else
    (void)fd;
    (void)flags;
#endif
}

inline float fp16ToFp32(uint16_t h) {
#if defined(__ARM_FP16_FORMAT_IEEE)
    __fp16 x;
    memcpy(&x, &h, 2);
    return static_cast<float>(x);
#else
    uint32_t s = static_cast<uint32_t>(h >> 15) << 31;
    uint32_t e = (h >> 10) & 0x1F;
    uint32_t m = h & 0x3FF;
    uint32_t f;
    if (e == 0) {
        if (m == 0) f = s;
        else {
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
#endif
}

inline uint16_t fp32ToFp16(float x) {
#if defined(__ARM_FP16_FORMAT_IEEE)
    __fp16 h = static_cast<__fp16>(x);
    uint16_t u;
    memcpy(&u, &h, 2);
    return u;
#else
    uint32_t f;
    memcpy(&f, &x, 4);
    uint32_t s = (f >> 16) & 0x8000;
    int32_t e = static_cast<int32_t>((f >> 23) & 0xFF) - 127 + 15;
    uint32_t m = f & 0x7FFFFF;
    if (e <= 0) {
        if (e < -10) return static_cast<uint16_t>(s);
        m = (m | 0x800000) >> (1 - e);
        return static_cast<uint16_t>(s | ((m + 0x1000) >> 13));
    } else if (e >= 31) {
        return static_cast<uint16_t>(s | 0x7C00);
    }
    return static_cast<uint16_t>(s | (e << 10) | ((m + 0x1000) >> 13));
#endif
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

inline float dotF32F16(const float* x, const uint16_t* w, int K) {
#if defined(__ARM_NEON) && defined(__ARM_FP16_FORMAT_IEEE)
    const __fp16* wh = reinterpret_cast<const __fp16*>(w);
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    int k = 0;
    for (; k + 7 < K; k += 8) {
        float16x8_t hw = vld1q_f16(wh + k);
        acc0 = vfmaq_f32(acc0, vld1q_f32(x + k), vcvt_f32_f16(vget_low_f16(hw)));
        acc1 = vfmaq_f32(acc1, vld1q_f32(x + k + 4), vcvt_f32_f16(vget_high_f16(hw)));
    }
    float acc = vaddvq_f32(vaddq_f32(acc0, acc1));
    for (; k < K; ++k) acc += x[k] * static_cast<float>(wh[k]);
    return acc;
#else
    float acc = 0.0f;
    for (int k = 0; k < K; ++k) acc += x[k] * fp16ToFp32(w[k]);
    return acc;
#endif
}

inline float dotF16F16(const uint16_t* x, const uint16_t* w, int K) {
#if defined(__ARM_NEON) && defined(__ARM_FP16_FORMAT_IEEE)
    const __fp16* xh = reinterpret_cast<const __fp16*>(x);
    const __fp16* wh = reinterpret_cast<const __fp16*>(w);
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    int k = 0;
    for (; k + 7 < K; k += 8) {
        float16x8_t hx = vld1q_f16(xh + k);
        float16x8_t hw = vld1q_f16(wh + k);
        acc0 = vfmaq_f32(acc0, vcvt_f32_f16(vget_low_f16(hx)), vcvt_f32_f16(vget_low_f16(hw)));
        acc1 = vfmaq_f32(acc1, vcvt_f32_f16(vget_high_f16(hx)), vcvt_f32_f16(vget_high_f16(hw)));
    }
    float acc = vaddvq_f32(vaddq_f32(acc0, acc1));
    for (; k < K; ++k) acc += static_cast<float>(xh[k]) * static_cast<float>(wh[k]);
    return acc;
#else
    float acc = 0.0f;
    for (int k = 0; k < K; ++k) acc += fp16ToFp32(x[k]) * fp16ToFp32(w[k]);
    return acc;
#endif
}

void parallelForRows(int rows, int max_threads, const std::function<void(int, int)>& fn) {
    int nt = std::min(std::max(1, max_threads), std::max(1, rows));
    if (nt <= 1 || rows <= 2) {
        fn(0, rows);
        return;
    }
    std::vector<std::thread> pool;
    pool.reserve(static_cast<size_t>(nt - 1));
    for (int t = 1; t < nt; ++t) {
        int r0 = (rows * t) / nt;
        int r1 = (rows * (t + 1)) / nt;
        pool.emplace_back([&, r0, r1]() { fn(r0, r1); });
    }
    fn(0, rows / nt);
    for (auto& th : pool) th.join();
}

void matvecFp16Cpu(const float* x, const uint16_t* w, float* y, int N, int K) {
    parallelForRows(N, 4, [&](int n0, int n1) {
        for (int n = n0; n < n1; ++n) {
            y[n] = dotF32F16(x, w + static_cast<size_t>(n) * K, K);
        }
    });
}

void matmulF16ToF16Cpu(const uint16_t* X, const uint16_t* W, uint16_t* Y, int M, int N, int K) {
    parallelForRows(M, 4, [&](int m0, int m1) {
        for (int m = m0; m < m1; ++m) {
            const uint16_t* xm = X + static_cast<size_t>(m) * K;
            uint16_t* ym = Y + static_cast<size_t>(m) * N;
            for (int n = 0; n < N; ++n) {
                ym[n] = fp32ToFp16(dotF16F16(xm, W + static_cast<size_t>(n) * K, K));
            }
        }
    });
}

}  // namespace

// Stub forwarding symbols required by qaic-generated qi21_htp_stub.c.
extern "C" {
int remote_handle64_open(const char* name, remote_handle64* ph) {
    if (!ensureRpcLoaded(nullptr) || !g_rpc.open_fn) return AEE_EFAILED;
    return g_rpc.open_fn(name, ph);
}
int remote_handle64_invoke(remote_handle64 h, uint32_t dwScalars, remote_arg* pra) {
    if (!g_rpc.invoke_fn) return AEE_EFAILED;
    return g_rpc.invoke_fn(h, dwScalars, pra);
}
int remote_handle64_close(remote_handle64 h) {
    if (!g_rpc.close_fn) return AEE_EFAILED;
    return g_rpc.close_fn(h);
}
}  // extern "C"

namespace qi21 {

bool HtpQi21Engine::probeAvailable(int* out_arch_ver, std::string* out_reason) {
    std::string err;
    if (!ensureRpcLoaded(&err)) {
        if (out_reason) *out_reason = err;
        return false;
    }
    int arch = queryCdspArchVersion(&err);
    if (arch <= 0) {
        if (out_reason) *out_reason = err;
        return false;
    }
    if (out_arch_ver) *out_arch_ver = arch;
    std::string skel_path;
    if (!findSkelOnAdspPath(arch, &skel_path)) {
        if (out_reason) {
            *out_reason = "No matching DSP skeleton libqi21_htp_v" + std::to_string(arch) + ".so on ADSP_LIBRARY_PATH";
        }
        return false;
    }
    return true;
}

bool HtpQi21Engine::allocRpcBuf(size_t bytes, RpcBuf& out) {
    freeRpcBuf(out);
    if (bytes == 0) return true;
    if (bytes > static_cast<size_t>(INT32_MAX)) {
        last_error_ = "HTP rpcmem buffer exceeds 2 GiB";
        return false;
    }
    void* p = g_rpc.alloc(kRpcMemHeapIdSystem, kRpcMemDefaultFlags, static_cast<int>(bytes));
    if (!p) {
        last_error_ = "rpcmem_alloc failed";
        return false;
    }
    int fd = g_rpc.to_fd(p);
    if (fd < 0) {
        g_rpc.free_fn(p);
        last_error_ = "rpcmem_to_fd failed";
        return false;
    }
    int rc = g_rpc.mmap_fn(domain_, fd, p, 0, bytes, FASTRPC_MAP_FD_DELAYED);
    if (rc != AEE_SUCCESS) {
        g_rpc.free_fn(p);
        last_error_ = "fastrpc_mmap failed rc=" + std::to_string(rc);
        return false;
    }
    out.ptr = static_cast<uint8_t*>(p);
    out.fd = fd;
    out.bytes = bytes;
    out.mapped = true;
    return true;
}

void HtpQi21Engine::freeRpcBuf(RpcBuf& buf) {
    if (buf.ptr) {
        if (buf.mapped && g_rpc.munmap_fn) {
            g_rpc.munmap_fn(domain_, buf.fd, buf.ptr, buf.bytes);
        }
        if (g_rpc.free_fn) {
            g_rpc.free_fn(buf.ptr);
        }
    }
    buf = RpcBuf{};
}

void HtpQi21Engine::releaseWorkBuffers() {
    freeRpcBuf(act_buf_);
    freeRpcBuf(kv_past_buf_);
    freeRpcBuf(rope_buf_);
    act_max_M_ = 0;
    kv_past_cap_ = 0;
    rope_max_M_ = 0;
}

bool HtpQi21Engine::ensureWorkBuffers(int M, int P) {
    const int M_pad = (M + 31) & ~31;
    const size_t D = hdr_.dim;
    const size_t R = hdr_.lora_rank;
    if (M_pad > act_max_M_) {
        const size_t md_bytes = static_cast<size_t>(M_pad) * D * 2u;
        const size_t act_bytes = 6u * md_bytes + static_cast<size_t>(M_pad) * R * 2u;
        if (!allocRpcBuf(act_bytes, act_buf_)) return false;
        act_max_M_ = M_pad;
    }
    if (M > rope_max_M_) {
        const size_t rope_bytes = static_cast<size_t>(M) * 64u * 4u * 2u;
        if (!allocRpcBuf(rope_bytes, rope_buf_)) return false;
        rope_max_M_ = M;
    }
    if (P > 0) {
        const size_t kv_bytes = static_cast<size_t>(P) * D * 2u * 2u;
        if (kv_bytes > kv_past_cap_) {
            if (!allocRpcBuf(kv_bytes, kv_past_buf_)) return false;
            kv_past_cap_ = kv_bytes;
        }
    }
    return true;
}

bool HtpQi21Engine::load(const std::string& qi21_path, bool verbose) {
    unload();
    last_error_.clear();

    fd_ = open(qi21_path.c_str(), O_RDONLY);
    if (fd_ < 0) {
        last_error_ = "Failed to open .qi21 file";
        return false;
    }
    if (!preadExact(fd_, &hdr_, sizeof(hdr_), 0) || memcmp(hdr_.magic, "QI21CL01", 8) != 0) {
        last_error_ = "Invalid .qi21 header";
        unload();
        return false;
    }
    if (hdr_.version != kFormatVersion) {
        last_error_ = "HTP backend supports Q4 (.qi21 v1); falling back for v" + std::to_string(hdr_.version);
        unload();
        return false;
    }
    if (hdr_.dim == 0 || hdr_.heads == 0 || hdr_.head_dim != 128 || (hdr_.dim % 512) != 0 ||
        (hdr_.mlp_dim % 512) != 0 || (hdr_.lora_rank != 0 && (hdr_.lora_rank % 32) != 0)) {
        last_error_ = "HTP backend requires D/MLP multiples of 512, head_dim=128, and R multiple of 32";
        unload();
        return false;
    }

    int arch = 0;
    std::string probe_err;
    if (!probeAvailable(&arch, &probe_err)) {
        last_error_ = probe_err;
        unload();
        return false;
    }
    arch_ver_ = arch;
    domain_ = CDSP_DOMAIN_ID;

    struct remote_rpc_control_unsigned_module u{};
    u.domain = domain_;
    u.enable = 1;
    int rc = g_rpc.sctrl(DSPRPC_CONTROL_UNSIGNED_MODULE, &u, sizeof(u));
    if (rc != AEE_SUCCESS) {
        last_error_ = "DSPRPC_CONTROL_UNSIGNED_MODULE failed rc=" + std::to_string(rc);
        unload();
        return false;
    }

    char uri[256];
    snprintf(uri, sizeof(uri),
             "file:///libqi21_htp_v%d.so?qi21_htp_skel_handle_invoke&_modver=1.0&_dom=cdsp",
             arch_ver_);
    remote_handle64 h = 0;
    rc = qi21_htp_open(uri, &h);
    if (rc != AEE_SUCCESS || h == 0) {
        last_error_ = "qi21_htp_open failed rc=" + std::to_string(rc);
        unload();
        return false;
    }
    handle_ = h;

    uint32_t av = 0, nt = 0, nhvx = 0;
    uint64 vtcm = 0;
    rc = qi21_htp_init(handle_, &av, &nt, &nhvx, &vtcm);
    if (rc != AEE_SUCCESS || nhvx == 0 || vtcm < 4u * 1024u * 1024u) {
        last_error_ = "qi21_htp_init unsupported/failed rc=" + std::to_string(rc) +
                      " hvx=" + std::to_string(nhvx) + " vtcm=" + std::to_string(vtcm);
        unload();
        return false;
    }
    arch_ver_ = static_cast<int>(av);
    n_threads_ = nt;
    n_hvx_ = nhvx;
    vtcm_bytes_ = vtcm;

    const size_t img_in_elems = static_cast<size_t>(hdr_.dim) * hdr_.in_ch;
    const size_t proj_out_elems = static_cast<size_t>(hdr_.in_ch) * hdr_.dim;
    img_in_w_.resize(img_in_elems);
    proj_out_w_.resize(proj_out_elems);
    if (!preadExact(fd_, img_in_w_.data(), img_in_elems * 2u,
                    static_cast<off_t>(hdr_.global_offset + hdr_.global_offsets[G_IMG_IN_W])) ||
        !preadExact(fd_, proj_out_w_.data(), proj_out_elems * 2u,
                    static_cast<off_t>(hdr_.global_offset + hdr_.global_offsets[G_PROJ_OUT_W]))) {
        last_error_ = "Failed to read global img_in/proj_out weights";
        unload();
        return false;
    }

    if (!allocRpcBuf(static_cast<size_t>(hdr_.dim) * 4u * sizeof(float), mod_buf_)) {
        unload();
        return false;
    }
    for (int s = 0; s < kSlots; ++s) {
        if (!allocRpcBuf(hdr_.layer_stride, slot_buf_[s])) {
            unload();
            return false;
        }
    }

    if (verbose) {
        printf("[HtpQi21Engine] Ready arch=v%d threads=%u hvx=%u vtcm=%.2fMB layer_stride=%.2fMB\n",
               arch_ver_, n_threads_, n_hvx_, vtcm_bytes_ / 1048576.0, hdr_.layer_stride / 1048576.0);
    }
    return true;
}

void HtpQi21Engine::unload() {
    ringEnd();
    mod_cache_.clear();
    img_in_w_.clear();
    img_in_w_.shrink_to_fit();
    proj_out_w_.clear();
    proj_out_w_.shrink_to_fit();
    releaseWorkBuffers();
    freeRpcBuf(mod_buf_);
    for (int s = 0; s < kSlots; ++s) freeRpcBuf(slot_buf_[s]);
    if (handle_ != 0) {
        qi21_htp_close(handle_);
        handle_ = 0;
    }
    if (fd_ >= 0) {
        close(fd_);
        fd_ = -1;
    }
}

bool HtpQi21Engine::computeTimestepMod(float sigma,
                                       std::vector<float>& scale1, std::vector<float>& gate1,
                                       std::vector<float>& scale2, std::vector<float>& gate2,
                                       std::vector<float>& scale_out) {
    uint32_t key = 0;
    memcpy(&key, &sigma, 4);
    auto it = mod_cache_.find(key);
    if (it != mod_cache_.end()) {
        scale1 = it->second[0];
        gate1 = it->second[1];
        scale2 = it->second[2];
        gate2 = it->second[3];
        scale_out = it->second[4];
        return true;
    }
    const int D = static_cast<int>(hdr_.dim);
    float emb[256];
    for (int i = 0; i < 128; ++i) {
        double freq = std::exp(-std::log(10000.0) * i / 128.0);
        double ang = (1000.0 * sigma) * freq;
        emb[i] = static_cast<float>(std::cos(ang));
        emb[128 + i] = static_cast<float>(std::sin(ang));
    }
    auto readGlobal = [&](GlobalIdx gi, size_t elems, std::vector<uint16_t>& out) -> bool {
        out.resize(elems);
        off_t off = static_cast<off_t>(hdr_.global_offset + hdr_.global_offsets[gi]);
        bool ok = preadExact(fd_, out.data(), elems * 2u, off);
#if defined(__linux__) || defined(__ANDROID__)
        posix_fadvise(fd_, off, static_cast<off_t>(elems * 2u), POSIX_FADV_DONTNEED);
#endif
        return ok;
    };
    std::vector<uint16_t> w;
    std::vector<float> h1(D), temb(D), silu_temb(D), mod(4 * D);
    if (!readGlobal(G_T_LIN1_W, static_cast<size_t>(D) * 256u, w)) return false;
    matvecFp16Cpu(emb, w.data(), h1.data(), D, 256);
    for (int i = 0; i < D; ++i) h1[i] = h1[i] / (1.0f + std::exp(-h1[i]));
    if (!readGlobal(G_T_LIN2_W, static_cast<size_t>(D) * D, w)) return false;
    matvecFp16Cpu(h1.data(), w.data(), temb.data(), D, D);
    for (int i = 0; i < D; ++i) silu_temb[i] = temb[i] / (1.0f + std::exp(-temb[i]));
    if (!readGlobal(G_MOD_W, static_cast<size_t>(4 * D) * D, w)) return false;
    matvecFp16Cpu(silu_temb.data(), w.data(), mod.data(), 4 * D, D);
    scale1.assign(mod.begin(), mod.begin() + D);
    gate1.assign(mod.begin() + D, mod.begin() + 2 * D);
    scale2.assign(mod.begin() + 2 * D, mod.begin() + 3 * D);
    gate2.assign(mod.begin() + 3 * D, mod.begin() + 4 * D);
    scale_out.resize(D);
    if (!readGlobal(G_NORM_OUT_W, static_cast<size_t>(D) * D, w)) return false;
    matvecFp16Cpu(silu_temb.data(), w.data(), scale_out.data(), D, D);
    mod_cache_[key] = {scale1, gate1, scale2, gate2, scale_out};
    return true;
}

bool HtpQi21Engine::embedText(const float* text_hidden, int L, std::vector<uint16_t>& txt_h_fp16) {
    const int D = static_cast<int>(hdr_.dim);
    const size_t norm_bytes = static_cast<size_t>(D) * sizeof(float);
    const size_t mat_elems = static_cast<size_t>(D) * D;
    std::vector<float> norm_w(D);
    std::vector<uint16_t> w1(mat_elems), w2(mat_elems);
    if (!preadExact(fd_, norm_w.data(), norm_bytes,
                    static_cast<off_t>(hdr_.global_offset + hdr_.global_offsets[G_TXT_NORM_W])) ||
        !preadExact(fd_, w1.data(), mat_elems * 2u,
                    static_cast<off_t>(hdr_.global_offset + hdr_.global_offsets[G_TXT_IN_W1])) ||
        !preadExact(fd_, w2.data(), mat_elems * 2u,
                    static_cast<off_t>(hdr_.global_offset + hdr_.global_offsets[G_TXT_IN_W2]))) {
        return false;
    }
#if defined(__linux__) || defined(__ANDROID__)
    posix_fadvise(fd_, static_cast<off_t>(hdr_.global_offset + hdr_.global_offsets[G_TXT_IN_W1]),
                  static_cast<off_t>(mat_elems * 4u), POSIX_FADV_DONTNEED);
#endif
    std::vector<uint16_t> t1(static_cast<size_t>(L) * D), t2(static_cast<size_t>(L) * D);
    parallelForRows(L, 4, [&](int m0, int m1) {
        for (int m = m0; m < m1; ++m) {
            const float* xp = text_hidden + static_cast<size_t>(m) * D;
            double sq = 0.0;
            for (int d = 0; d < D; ++d) {
                double v = xp[d];
                sq += v * v;
            }
            const float inv_rms = 1.0f / std::sqrt(static_cast<float>(sq / D) + 1e-6f);
            uint16_t* op = t1.data() + static_cast<size_t>(m) * D;
            for (int d = 0; d < D; ++d) {
                op[d] = fp32ToFp16(xp[d] * inv_rms * norm_w[d]);
            }
        }
    });
    matmulF16ToF16Cpu(t1.data(), w1.data(), t2.data(), L, D, D);
    constexpr float kGeluC = 0.7978845608f;
    parallelForRows(L, 4, [&](int m0, int m1) {
        for (int m = m0; m < m1; ++m) {
            uint16_t* row = t2.data() + static_cast<size_t>(m) * D;
            for (int d = 0; d < D; ++d) {
                float x = fp16ToFp32(row[d]);
                row[d] = fp32ToFp16(0.5f * x * (1.0f + std::tanh(kGeluC * (x + 0.044715f * x * x * x))));
            }
        }
    });
    txt_h_fp16.resize(static_cast<size_t>(L) * D);
    matmulF16ToF16Cpu(t2.data(), w2.data(), txt_h_fp16.data(), L, D, D);
    return true;
}

bool HtpQi21Engine::embedImage(const float* latents_fp32, int N, std::vector<uint16_t>& img_h_fp16) {
    const int D = static_cast<int>(hdr_.dim);
    const int C = static_cast<int>(hdr_.in_ch);
    img_h_fp16.resize(static_cast<size_t>(N) * D);
    parallelForRows(N, 4, [&](int m0, int m1) {
        for (int m = m0; m < m1; ++m) {
            const float* xp = latents_fp32 + static_cast<size_t>(m) * C;
            uint16_t* yp = img_h_fp16.data() + static_cast<size_t>(m) * D;
            for (int d = 0; d < D; ++d) {
                yp[d] = fp32ToFp16(dotF32F16(xp, img_in_w_.data() + static_cast<size_t>(d) * C, C));
            }
        }
    });
    return true;
}

void HtpQi21Engine::ringBegin(int total_layers) {
    ringEnd();
    r_total_ = total_layers;
    r_issued_ = 0;
    r_released_ = 0;
    r_stop_ = false;
    r_err_ = false;
    r_io_ms_ = 0.0;
    feeder_ = std::thread([this]() {
        while (true) {
            int next_idx = -1;
            {
                std::unique_lock<std::mutex> lk(r_mu_);
                r_cv_feeder_.wait(lk, [&]() {
                    return r_stop_ || (r_issued_ < r_total_ && (r_issued_ - r_released_) < kSlots);
                });
                if (r_stop_) break;
                next_idx = r_issued_;
            }
            const int slot = next_idx % kSlots;
            const int file_idx = next_idx % static_cast<int>(hdr_.num_layers);
            const off_t off = static_cast<off_t>(hdr_.layers_offset + static_cast<uint64_t>(file_idx) * hdr_.layer_stride);
            auto t0 = std::chrono::steady_clock::now();
#if defined(DMA_BUF_IOCTL_SYNC)
            dmaBufSync(slot_buf_[slot].fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
            bool ok = preadExact(fd_, slot_buf_[slot].ptr, hdr_.layer_stride, off);
#if defined(DMA_BUF_IOCTL_SYNC)
            dmaBufSync(slot_buf_[slot].fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
#endif
#if defined(__linux__) || defined(__ANDROID__)
            posix_fadvise(fd_, off, static_cast<off_t>(hdr_.layer_stride), POSIX_FADV_DONTNEED);
#endif
            double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            {
                std::lock_guard<std::mutex> lk(r_mu_);
                r_io_ms_ += ms;
                if (!ok) r_err_ = true;
                r_issued_++;
            }
            r_cv_main_.notify_all();
            if (!ok) break;
        }
    });
}

const HtpQi21Engine::RpcBuf* HtpQi21Engine::ringAcquire(int idx) {
    {
        std::unique_lock<std::mutex> lk(r_mu_);
        r_cv_main_.wait(lk, [&]() { return r_issued_ > idx || r_err_; });
        if (r_err_) return nullptr;
    }
    return &slot_buf_[idx % kSlots];
}

void HtpQi21Engine::ringRelease(int idx) {
    {
        std::lock_guard<std::mutex> lk(r_mu_);
        if (idx + 1 > r_released_) r_released_ = idx + 1;
    }
    r_cv_feeder_.notify_all();
}

void HtpQi21Engine::ringEnd() {
    {
        std::lock_guard<std::mutex> lk(r_mu_);
        r_stop_ = true;
    }
    r_cv_feeder_.notify_all();
    if (feeder_.joinable()) feeder_.join();
}

bool HtpQi21Engine::runPrefix(const uint16_t* txt_h_fp16, int P,
                              const float* rope_cos, const float* rope_sin,
                              std::vector<std::vector<uint16_t>>& prefix_k,
                              std::vector<std::vector<uint16_t>>& prefix_v,
                              StepTimings* timings, int override_layers,
                              int b0s, int b0e, int b1s, int b1e) {
    auto t0 = std::chrono::steady_clock::now();
    const int D = static_cast<int>(hdr_.dim);
    const int H = static_cast<int>(hdr_.heads);
    const int MLP = static_cast<int>(hdr_.mlp_dim);
    const int R = static_cast<int>(hdr_.lora_rank);
    const int nlayers = override_layers > 0 ? override_layers : static_cast<int>(hdr_.num_layers);
    if (P <= 0 || !ensureWorkBuffers(P, 0)) return false;

    std::vector<float> s1, g1, s2, g2, sout;
    if (!computeTimestepMod(0.0f, s1, g1, s2, g2, sout)) return false;

    const size_t pd_bytes = static_cast<size_t>(P) * D * 2u;
    const size_t M_pad = static_cast<size_t>((P + 31) & ~31);
    const size_t md_bytes = M_pad * D * 2u;
    const size_t lora_bytes = M_pad * R * 2u;
    const size_t kv_out_off = 6u * md_bytes + lora_bytes;
    const size_t act_used_bytes = kv_out_off + 2u * md_bytes;
    if (act_used_bytes > act_buf_.bytes) {
        if (!allocRpcBuf(act_used_bytes, act_buf_)) return false;
        act_max_M_ = static_cast<int>(M_pad);
    }
    const size_t rope_used_bytes = static_cast<size_t>(P) * 64u * 4u * 2u;
    const size_t mod_used_bytes = static_cast<size_t>(D) * 4u * sizeof(float);

#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
    memcpy(act_buf_.ptr, txt_h_fp16, pd_bytes);
#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
    dmaBufSync(rope_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
    memcpy(rope_buf_.ptr, rope_cos, rope_used_bytes / 2u);
    memcpy(rope_buf_.ptr + rope_used_bytes / 2u, rope_sin, rope_used_bytes / 2u);
#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(rope_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
    dmaBufSync(mod_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
    memcpy(mod_buf_.ptr + 0 * D * 4, s1.data(), D * 4);
    memcpy(mod_buf_.ptr + 1 * D * 4, g1.data(), D * 4);
    memcpy(mod_buf_.ptr + 2 * D * 4, s2.data(), D * 4);
    memcpy(mod_buf_.ptr + 3 * D * 4, g2.data(), D * 4);
#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(mod_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
#endif

    uint64 l_offs[L_COUNT];
    for (int i = 0; i < L_COUNT; ++i) l_offs[i] = hdr_.layer_offsets[i];
    const uint32 causal_cfg[5] = {
        1u,
        static_cast<uint32_t>(std::max(0, b0s)),
        static_cast<uint32_t>(std::max(0, b0e)),
        static_cast<uint32_t>(std::max(0, b1s)),
        static_cast<uint32_t>(std::max(0, b1e))
    };
    uint64 prof_us[kProfSlots]{};

    prefix_k.resize(static_cast<size_t>(nlayers));
    prefix_v.resize(static_cast<size_t>(nlayers));

    bool ok = true;
    ringBegin(nlayers);
    for (int i = 0; i < nlayers; ++i) {
        const RpcBuf* lb = ringAcquire(i);
        if (!lb) { ok = false; break; }
        uint32_t flags = kQi21FlagNeedKvOut;
        if (i == 0) flags |= kQi21FlagFirstLayer;
        if (i + 1 == nlayers) flags |= kQi21FlagSkipPostQkv;
        int rc = qi21_htp_run_layer(
            handle_,
            lb->fd, lb->bytes,
            act_buf_.fd, act_used_bytes,
            -1, 0,
            rope_buf_.fd, rope_used_bytes,
            mod_buf_.fd, mod_used_bytes,
            static_cast<uint32>(P), 0u, static_cast<uint32>(D),
            static_cast<uint32>(H), static_cast<uint32>(MLP), static_cast<uint32>(R),
            l_offs, L_COUNT, causal_cfg, 5, flags, prof_us, kProfSlots);
        ringRelease(i);
        if (rc != AEE_SUCCESS) {
            last_error_ = "HTP runPrefix failed at layer " + std::to_string(i) + " rc=" + std::to_string(rc);
            ok = false;
            break;
        }
        prefix_k[i].resize(static_cast<size_t>(P) * D);
        prefix_v[i].resize(static_cast<size_t>(P) * D);
#if defined(DMA_BUF_IOCTL_SYNC)
        dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ);
#endif
        memcpy(prefix_k[i].data(), act_buf_.ptr + kv_out_off, pd_bytes);
        memcpy(prefix_v[i].data(), act_buf_.ptr + kv_out_off + md_bytes, pd_bytes);
#if defined(DMA_BUF_IOCTL_SYNC)
        dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ);
#endif
    }
    ringEnd();

    if (timings) {
        timings->total_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        timings->io_ms = r_io_ms_;
        timings->gpu_ms = timings->total_ms;
        Qi21Engine::readMemoryMB(timings->cur_rss_mb, timings->peak_rss_mb);
    }
    return ok;
}

bool HtpQi21Engine::runStep(const float* latents_fp32, int N, float sigma,
                            const float* rope_cos, const float* rope_sin,
                            const std::vector<std::vector<uint16_t>>& prefix_k,
                            const std::vector<std::vector<uint16_t>>& prefix_v,
                            int P, std::vector<float>& velocity_fp32,
                            StepTimings* timings, int override_layers) {
    auto t0 = std::chrono::steady_clock::now();
    const int D = static_cast<int>(hdr_.dim);
    const int H = static_cast<int>(hdr_.heads);
    const int MLP = static_cast<int>(hdr_.mlp_dim);
    const int R = static_cast<int>(hdr_.lora_rank);
    const int C = static_cast<int>(hdr_.in_ch);
    const int nlayers = override_layers > 0 ? override_layers : static_cast<int>(hdr_.num_layers);
    if (N <= 0 || !ensureWorkBuffers(N, P)) return false;

    std::vector<float> s1, g1, s2, g2, sout;
    if (!computeTimestepMod(sigma, s1, g1, s2, g2, sout)) return false;

    std::vector<uint16_t> img_h;
    if (!embedImage(latents_fp32, N, img_h)) return false;

    const size_t nd_bytes = static_cast<size_t>(N) * D * 2u;
    const size_t M_pad = static_cast<size_t>((N + 31) & ~31);
    const size_t md_bytes = M_pad * D * 2u;
    const size_t act_used_bytes = 6u * md_bytes + M_pad * R * 2u;
    const size_t rope_used_bytes = static_cast<size_t>(N) * 64u * 4u * 2u;
    const size_t mod_used_bytes = static_cast<size_t>(D) * 4u * sizeof(float);
    const size_t kv_half_bytes = static_cast<size_t>(P) * D * 2u;
    const size_t kv_used_bytes = kv_half_bytes * 2u;

#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
    memcpy(act_buf_.ptr, img_h.data(), nd_bytes);
#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
    dmaBufSync(rope_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
    memcpy(rope_buf_.ptr, rope_cos, rope_used_bytes / 2u);
    memcpy(rope_buf_.ptr + rope_used_bytes / 2u, rope_sin, rope_used_bytes / 2u);
#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(rope_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
    dmaBufSync(mod_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
    memcpy(mod_buf_.ptr + 0 * D * 4, s1.data(), D * 4);
    memcpy(mod_buf_.ptr + 1 * D * 4, g1.data(), D * 4);
    memcpy(mod_buf_.ptr + 2 * D * 4, s2.data(), D * 4);
    memcpy(mod_buf_.ptr + 3 * D * 4, g2.data(), D * 4);
#if defined(DMA_BUF_IOCTL_SYNC)
    dmaBufSync(mod_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
#endif

    uint64 l_offs[L_COUNT];
    for (int i = 0; i < L_COUNT; ++i) l_offs[i] = hdr_.layer_offsets[i];
    const uint32 causal_cfg[5] = {0u, 0u, 0u, 0u, 0u};
    uint64 prof_us[kProfSlots]{};

    bool ok = true;
    ringBegin(nlayers);
    for (int i = 0; i < nlayers; ++i) {
        const RpcBuf* lb = ringAcquire(i);
        if (!lb) { ok = false; break; }
        if (P > 0) {
            const int kv_idx = i % static_cast<int>(prefix_k.size());
#if defined(DMA_BUF_IOCTL_SYNC)
            dmaBufSync(kv_past_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
#endif
            memcpy(kv_past_buf_.ptr, prefix_k[kv_idx].data(), kv_half_bytes);
            memcpy(kv_past_buf_.ptr + kv_half_bytes, prefix_v[kv_idx].data(), kv_half_bytes);
#if defined(DMA_BUF_IOCTL_SYNC)
            dmaBufSync(kv_past_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
#endif
        }
        const uint32_t flags = (i == 0) ? kQi21FlagFirstLayer : 0u;
        int rc = qi21_htp_run_layer(
            handle_,
            lb->fd, lb->bytes,
            act_buf_.fd, act_used_bytes,
            (P > 0) ? kv_past_buf_.fd : -1, (P > 0) ? kv_used_bytes : 0u,
            rope_buf_.fd, rope_used_bytes,
            mod_buf_.fd, mod_used_bytes,
            static_cast<uint32>(N), static_cast<uint32>(P), static_cast<uint32>(D),
            static_cast<uint32>(H), static_cast<uint32>(MLP), static_cast<uint32>(R),
            l_offs, L_COUNT, causal_cfg, 5, flags, prof_us, kProfSlots);
        ringRelease(i);
        if (rc != AEE_SUCCESS) {
            last_error_ = "HTP runStep failed at layer " + std::to_string(i) + " rc=" + std::to_string(rc);
            ok = false;
            break;
        }
    }
    ringEnd();

    if (ok) {
        std::vector<uint16_t> h_out(static_cast<size_t>(N) * D);
#if defined(DMA_BUF_IOCTL_SYNC)
        dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ);
#endif
        memcpy(h_out.data(), act_buf_.ptr, nd_bytes);
#if defined(DMA_BUF_IOCTL_SYNC)
        dmaBufSync(act_buf_.fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ);
#endif
        velocity_fp32.resize(static_cast<size_t>(N) * C);
        parallelForRows(N, 4, [&](int m0, int m1) {
            std::vector<uint16_t> xnorm(D);
            for (int m = m0; m < m1; ++m) {
                const uint16_t* hp = h_out.data() + static_cast<size_t>(m) * D;
                double sum = 0.0, sq = 0.0;
                for (int d = 0; d < D; ++d) {
                    double v = fp16ToFp32(hp[d]);
                    sum += v;
                    sq += v * v;
                }
                const double mean = sum / D;
                const double var = std::max(0.0, sq / D - mean * mean);
                const double inv = 1.0 / std::sqrt(var + 1e-6);
                for (int d = 0; d < D; ++d) {
                    xnorm[d] = fp32ToFp16(static_cast<float>((fp16ToFp32(hp[d]) - mean) * inv * (1.0 + sout[d])));
                }
                float* vp = velocity_fp32.data() + static_cast<size_t>(m) * C;
                for (int c = 0; c < C; ++c) {
                    vp[c] = dotF16F16(xnorm.data(), proj_out_w_.data() + static_cast<size_t>(c) * D, D);
                }
            }
        });
    }

    if (timings) {
        timings->total_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        timings->io_ms = r_io_ms_;
        timings->gpu_ms = timings->total_ms;
        Qi21Engine::readMemoryMB(timings->cur_rss_mb, timings->peak_rss_mb);
    }
    return ok;
}

bool HtpQi21Engine::denoise2Step(const float* noise_fp32, int N,
                                 const float* rope_cos_target, const float* rope_sin_target,
                                 const std::vector<std::vector<uint16_t>>& prefix_k,
                                 const std::vector<std::vector<uint16_t>>& prefix_v,
                                 int P, std::vector<float>& out_latents_fp32,
                                 std::function<void(int, double)> step_cb,
                                 int override_layers) {
    const float sigmas[3] = {1.0f, 0.5f, 0.0f};
    const int C = static_cast<int>(hdr_.in_ch);
    out_latents_fp32.assign(noise_fp32, noise_fp32 + static_cast<size_t>(N) * C);
    std::vector<float> vel;
    for (int s = 0; s < 2; ++s) {
        StepTimings tm;
        if (!runStep(out_latents_fp32.data(), N, sigmas[s], rope_cos_target, rope_sin_target,
                     prefix_k, prefix_v, P, vel, &tm, override_layers)) {
            return false;
        }
        const float dt = sigmas[s + 1] - sigmas[s];
        for (size_t i = 0; i < out_latents_fp32.size(); ++i) out_latents_fp32[i] += dt * vel[i];
        if (step_cb) step_cb(s, tm.total_ms);
    }
    return true;
}

}  // namespace qi21
