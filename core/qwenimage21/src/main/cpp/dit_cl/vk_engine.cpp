#include "vk_engine.h"
#include "vk_opt_shaders_spv.h"
#include "vk_shaders_spv.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <unistd.h>

namespace qi21 {

namespace {

inline float fp16ToFp32(uint16_t h) {
    uint32_t s = (uint32_t)(h >> 15) << 31;
    uint32_t e = (h >> 10) & 0x1F;
    uint32_t m = h & 0x3FF;
    uint32_t f;
    if (e == 0) {
        if (m == 0) f = s;
        else { e = 1; while ((m & 0x400) == 0) { m <<= 1; e--; } m &= 0x3FF; f = s | ((e + 112) << 23) | (m << 13); }
    } else if (e == 31) {
        f = s | 0x7F800000 | (m << 13);
    } else {
        f = s | ((e + 112) << 23) | (m << 13);
    }
    float out; memcpy(&out, &f, 4); return out;
}

inline uint16_t fp32ToFp16(float x) {
    uint32_t f; memcpy(&f, &x, 4);
    uint32_t s = (f >> 16) & 0x8000;
    int32_t e = (int32_t)((f >> 23) & 0xFF) - 127 + 15;
    uint32_t m = f & 0x7FFFFF;
    if (e <= 0) {
        if (e < -10) return (uint16_t)s;
        m = (m | 0x800000) >> (1 - e);
        return (uint16_t)(s | ((m + 0x1000) >> 13));
    } else if (e >= 31) return (uint16_t)(s | 0x7C00);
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
        for (int k = 0; k < K; ++k) acc += x[k] * fp16ToFp32(wp[k]);
        y[n] = acc;
    }
#endif
}

uint32_t ceilDivU32(uint32_t a, uint32_t b) { return (a + b - 1) / b; }

constexpr VkBufferUsageFlags kStorageRW =
    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
constexpr VkMemoryPropertyFlags kDevLocal = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
constexpr VkMemoryPropertyFlags kHostCoherent =
    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
constexpr VkMemoryPropertyFlags kUmaCached =
    VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
    VK_MEMORY_PROPERTY_HOST_COHERENT_BIT | VK_MEMORY_PROPERTY_HOST_CACHED_BIT;

}  // namespace

bool VkQi21Engine::buildPipelines() {
    using namespace qi21_vk;
    bool base_ok =
        vk_.createPipe(kSpv_gemm_q4, kSpv_gemm_q4_size, 4, 20, p_gemm_q4_) &&
        vk_.createPipe(kSpv_gemm_q8, kSpv_gemm_q8_size, 4, 20, p_gemm_q8_) &&
        vk_.createPipe(kSpv_gemm_fp16, kSpv_gemm_fp16_size, 3, 20, p_gemm_fp16_) &&
        vk_.createPipe(kSpv_layernorm_mod, kSpv_layernorm_mod_size, 3, 8, p_ln_mod_) &&
        vk_.createPipe(kSpv_rmsnorm_rope, kSpv_rmsnorm_rope_size, 4, 12, p_rms_rope_) &&
        vk_.createPipe(kSpv_flash_attn, kSpv_flash_attn_size, 6, 32, p_flash_attn_) &&
        vk_.createPipe(kSpv_residual_gate, kSpv_residual_gate_size, 3, 8, p_res_gate_) &&
        vk_.createPipe(kSpv_swiglu, kSpv_swiglu_size, 2, 8, p_swiglu_) &&
        vk_.createPipe(kSpv_rmsnorm_f32_f16, kSpv_rmsnorm_f32_f16_size, 3, 12, p_rms_f32_f16_) &&
        vk_.createPipe(kSpv_gelu, kSpv_gelu_size, 1, 4, p_gelu_);
    if (!base_ok) return false;

    const char* env_disable_idp = getenv("QI21_DISABLE_IDP");
    const bool want_idp = vk_.has_idp && !(env_disable_idp && env_disable_idp[0] == '1');
    use_idp_ = false;
    if (want_idp) {
        using namespace qi21_vk_opt;
        bool opt_ok =
            vk_.createPipe(kSpv_quant_x_i8, kSpv_quant_x_i8_size, 3, 8, p_quant_x_i8_) &&
            vk_.createPipe(kSpv_ln_mod_quant_i8, kSpv_ln_mod_quant_i8_size, 5, 12, p_ln_mod_quant_i8_) &&
            vk_.createPipe(kSpv_swiglu_quant_i8, kSpv_swiglu_quant_i8_size, 3, 8, p_swiglu_quant_i8_) &&
            vk_.createPipe(kSpv_w4a8_8x4, kSpv_w4a8_8x4_size, 5, 20, p_w4a8_8x4_) &&
            vk_.createPipe(kSpv_pack_qk_i8, kSpv_pack_qk_i8_size, 4, 20, p_pack_qk_i8_) &&
            vk_.createPipe(kSpv_pack_v_i8, kSpv_pack_v_i8_size, 4, 16, p_pack_v_i8_) &&
            vk_.createPipe(kSpv_qk_i8_hn, kSpv_qk_i8_hn_size, 5, 28, p_qk_i8_) &&
            vk_.createPipe(kSpv_softmax_to_i8, kSpv_softmax_to_i8_size, 3, 16, p_softmax_i8_) &&
            vk_.createPipe(kSpv_pv_i8_hn, kSpv_pv_i8_hn_size, 5, 28, p_pv_i8_);
        if (opt_ok) {
            use_idp_ = true;
        } else {
            vk_.destroyPipe(p_quant_x_i8_); vk_.destroyPipe(p_ln_mod_quant_i8_);
            vk_.destroyPipe(p_swiglu_quant_i8_); vk_.destroyPipe(p_w4a8_8x4_);
            vk_.destroyPipe(p_pack_qk_i8_); vk_.destroyPipe(p_pack_v_i8_);
            vk_.destroyPipe(p_qk_i8_); vk_.destroyPipe(p_softmax_i8_); vk_.destroyPipe(p_pv_i8_);
        }
    }
    return true;
}

bool VkQi21Engine::load(const std::string& qi21_path, bool verbose) {
    unload();
    fd_ = open(qi21_path.c_str(), O_RDONLY);
    if (fd_ < 0) return false;
    if (!preadExact(fd_, &hdr_, sizeof(hdr_), 0)) { unload(); return false; }
    if (memcmp(hdr_.magic, "QI21CL01", 8) != 0 ||
        (hdr_.version != kFormatVersion && hdr_.version != kFormatVersionQ8)) {
        unload();
        return false;
    }
    if (!vk_.init(verbose)) { unload(); return false; }
    if (!buildPipelines()) { unload(); return false; }

    size_t img_in_bytes = (size_t)hdr_.dim * hdr_.in_ch * 2;
    size_t proj_out_bytes = (size_t)hdr_.in_ch * hdr_.dim * 2;
    std::vector<uint8_t> tmp(std::max(img_in_bytes, proj_out_bytes));

    if (!preadExact(fd_, tmp.data(), img_in_bytes, (off_t)(hdr_.global_offset + hdr_.global_offsets[G_IMG_IN_W])) ||
        !vk_.createBuffer(img_in_bytes, kStorageRW, kDevLocal, buf_img_in_w_) ||
        !vk_.uploadBuffer(buf_img_in_w_, tmp.data(), img_in_bytes)) {
        unload(); return false;
    }
    if (!preadExact(fd_, tmp.data(), proj_out_bytes, (off_t)(hdr_.global_offset + hdr_.global_offsets[G_PROJ_OUT_W])) ||
        !vk_.createBuffer(proj_out_bytes, kStorageRW, kDevLocal, buf_proj_out_w_) ||
        !vk_.uploadBuffer(buf_proj_out_w_, tmp.data(), proj_out_bytes)) {
        unload(); return false;
    }

    size_t mod_bytes = (size_t)hdr_.dim * sizeof(float);
    uint64_t zero = 0;
    if (!vk_.createBuffer(mod_bytes, kStorageRW, kDevLocal, buf_scale1_) ||
        !vk_.createBuffer(mod_bytes, kStorageRW, kDevLocal, buf_gate1_) ||
        !vk_.createBuffer(mod_bytes, kStorageRW, kDevLocal, buf_scale2_) ||
        !vk_.createBuffer(mod_bytes, kStorageRW, kDevLocal, buf_gate2_) ||
        !vk_.createBuffer(mod_bytes, kStorageRW, kDevLocal, buf_scale_out_) ||
        !vk_.createBuffer(16, kStorageRW, kDevLocal, buf_dummy_kv_) ||
        !vk_.uploadBuffer(buf_dummy_kv_, &zero, 8)) {
        unload(); return false;
    }

    // On UMA cached devices (DEV|HV|HC|HCACHED), pread straight into the 2 GPU-visible slots
    // with zero vkCmdCopyBuffer and zero per-layer copy stall (~8.25 GiB saved per 2-step image).
    const char* env_no_uma = getenv("QI21_DISABLE_UMA");
    use_uma_zero_copy_ = vk_.has_uma_cached && !(env_no_uma && env_no_uma[0] == '1');
    if (use_uma_zero_copy_) {
        for (int s = 0; s < kSlots; ++s) {
            if (!vk_.createBuffer(hdr_.layer_stride, kStorageRW, kUmaCached, slot_stg_[s])) {
                for (int j = 0; j < s; ++j) vk_.destroyBuffer(slot_stg_[j]);
                use_uma_zero_copy_ = false;
                break;
            }
        }
    }
    if (!use_uma_zero_copy_) {
        if (!vk_.createBuffer(hdr_.layer_stride, kStorageRW, kDevLocal, buf_layer_dev_)) {
            unload(); return false;
        }
        for (int s = 0; s < kSlots; ++s) {
            if (!vk_.createBuffer(hdr_.layer_stride, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, kHostCoherent, slot_stg_[s])) {
                unload(); return false;
            }
        }
    }
    if (verbose) {
        printf("[VkQi21Engine] Fast paths: idp_w4a8_attn=%d uma_zero_copy=%d\n",
               use_idp_ ? 1 : 0, use_uma_zero_copy_ ? 1 : 0);
    }
    return true;
}

void VkQi21Engine::releaseAttnBuffers() {
    vk_.destroyBuffer(buf_qi_); vk_.destroyBuffer(buf_ki_); vk_.destroyBuffer(buf_vi_);
    vk_.destroyBuffer(buf_qs_); vk_.destroyBuffer(buf_ks_); vk_.destroyBuffer(buf_vs_);
    vk_.destroyBuffer(buf_s_); vk_.destroyBuffer(buf_pi_); vk_.destroyBuffer(buf_ps_);
    attn_max_N_ = 0; attn_max_Kpad_ = 0; attn_H_ = 0; attn_h_batch_ = 0; attn_max_qblk_ = 0;
}

bool VkQi21Engine::ensureAttnBuffers(int N, int P, int H) {
    // Round K_pad up to multiple of 32 so pv_i8_hn ivec4 2-chunk loops are always aligned & tail-free.
    const int K_pad = ((P + N + 31) / 32) * 32;
    const int h_batch = (N >= 2048) ? 4 : 8;
    // Cap S+P scratch to ~50 MiB (q_blk=1024 at 1024x1024 with hb=4 -> 48.8 MiB vs 195 MiB!).
    int q_blk = N;
    const int64_t bytes_per_row = (int64_t)h_batch * K_pad * 3;
    const int64_t kCapBytes = 50LL * 1024 * 1024;
    if (bytes_per_row * N > kCapBytes) {
        int fit = (int)(kCapBytes / std::max<int64_t>(1, bytes_per_row));
        fit = std::max(64, (fit / 64) * 64);
        q_blk = std::min(N, fit);
    }
    if (N <= attn_max_N_ && K_pad <= attn_max_Kpad_ && H == attn_H_ &&
        h_batch <= attn_h_batch_ && q_blk <= attn_max_qblk_) return true;
    releaseAttnBuffers();
    bool ok =
        vk_.createBuffer((size_t)H * N * 128, kStorageRW, kDevLocal, buf_qi_) &&
        vk_.createBuffer((size_t)H * K_pad * 128, kStorageRW, kDevLocal, buf_ki_) &&
        vk_.createBuffer((size_t)H * 128 * K_pad, kStorageRW, kDevLocal, buf_vi_) &&
        vk_.createBuffer((size_t)H * N * sizeof(float), kStorageRW, kDevLocal, buf_qs_) &&
        vk_.createBuffer((size_t)H * K_pad * sizeof(float), kStorageRW, kDevLocal, buf_ks_) &&
        vk_.createBuffer((size_t)H * 128 * sizeof(float), kStorageRW, kDevLocal, buf_vs_) &&
        vk_.createBuffer((size_t)h_batch * q_blk * K_pad * 2, kStorageRW, kDevLocal, buf_s_) &&
        vk_.createBuffer((size_t)h_batch * q_blk * K_pad, kStorageRW, kDevLocal, buf_pi_) &&
        vk_.createBuffer((size_t)h_batch * q_blk * sizeof(float), kStorageRW, kDevLocal, buf_ps_);
    if (!ok) { releaseAttnBuffers(); return false; }
    attn_max_N_ = N; attn_max_Kpad_ = K_pad; attn_H_ = H; attn_h_batch_ = h_batch; attn_max_qblk_ = q_blk;
    return true;
}

void VkQi21Engine::releaseWorkBuffers() {
    vk_.destroyBuffer(buf_h_); vk_.destroyBuffer(buf_xnorm_);
    vk_.destroyBuffer(buf_q_); vk_.destroyBuffer(buf_k_); vk_.destroyBuffer(buf_v_);
    vk_.destroyBuffer(buf_attn_); vk_.destroyBuffer(buf_proj_);
    vk_.destroyBuffer(buf_lora_tmp_); vk_.destroyBuffer(buf_mlp_gu_); vk_.destroyBuffer(buf_mlp_act_);
    vk_.destroyBuffer(buf_xq_); vk_.destroyBuffer(buf_xs_);
    releaseAttnBuffers();
    max_M_ = 0;
}

bool VkQi21Engine::ensureWorkBuffers(int M) {
    if (M <= max_M_) return true;
    releaseWorkBuffers();
    size_t md = (size_t)M * hdr_.dim * 2;
    bool ok = vk_.createBuffer(md, kStorageRW, kDevLocal, buf_h_) &&
              vk_.createBuffer(md, kStorageRW, kDevLocal, buf_xnorm_) &&
              vk_.createBuffer(md, kStorageRW, kDevLocal, buf_q_) &&
              vk_.createBuffer(md, kStorageRW, kDevLocal, buf_k_) &&
              vk_.createBuffer(md, kStorageRW, kDevLocal, buf_v_) &&
              vk_.createBuffer(md, kStorageRW, kDevLocal, buf_attn_) &&
              vk_.createBuffer(md, kStorageRW, kDevLocal, buf_proj_) &&
              vk_.createBuffer((size_t)M * std::max<uint32_t>(1, hdr_.lora_rank) * 2, kStorageRW, kDevLocal, buf_lora_tmp_) &&
              vk_.createBuffer((size_t)M * hdr_.mlp_dim * 4, kStorageRW, kDevLocal, buf_mlp_gu_) &&
              vk_.createBuffer((size_t)M * hdr_.mlp_dim * 2, kStorageRW, kDevLocal, buf_mlp_act_);
    if (ok && use_idp_) {
        const size_t max_k = std::max<size_t>(hdr_.dim, hdr_.mlp_dim);
        ok = vk_.createBuffer((size_t)M * max_k, kStorageRW, kDevLocal, buf_xq_) &&
             vk_.createBuffer((size_t)M * (max_k / 32) * 4, kStorageRW, kDevLocal, buf_xs_);
    }
    if (!ok) { releaseWorkBuffers(); return false; }
    max_M_ = M;
    return true;
}

void VkQi21Engine::unload() {
    ringEnd();
    mod_cache_.clear();
    use_idp_ = false;
    use_uma_zero_copy_ = false;
    if (vk_.device) {
        releaseWorkBuffers();
        vk_.destroyBuffer(buf_layer_dev_);
        for (int s = 0; s < kSlots; ++s) vk_.destroyBuffer(slot_stg_[s]);
        vk_.destroyBuffer(buf_img_in_w_); vk_.destroyBuffer(buf_proj_out_w_);
        vk_.destroyBuffer(buf_scale1_); vk_.destroyBuffer(buf_gate1_);
        vk_.destroyBuffer(buf_scale2_); vk_.destroyBuffer(buf_gate2_);
        vk_.destroyBuffer(buf_scale_out_); vk_.destroyBuffer(buf_dummy_kv_);
        vk_.destroyPipe(p_gemm_q4_); vk_.destroyPipe(p_gemm_q8_); vk_.destroyPipe(p_gemm_fp16_);
        vk_.destroyPipe(p_ln_mod_); vk_.destroyPipe(p_rms_rope_); vk_.destroyPipe(p_flash_attn_);
        vk_.destroyPipe(p_res_gate_); vk_.destroyPipe(p_swiglu_);
        vk_.destroyPipe(p_rms_f32_f16_); vk_.destroyPipe(p_gelu_);
        vk_.destroyPipe(p_quant_x_i8_); vk_.destroyPipe(p_ln_mod_quant_i8_);
        vk_.destroyPipe(p_swiglu_quant_i8_); vk_.destroyPipe(p_w4a8_8x4_);
        vk_.destroyPipe(p_pack_qk_i8_); vk_.destroyPipe(p_pack_v_i8_);
        vk_.destroyPipe(p_qk_i8_); vk_.destroyPipe(p_softmax_i8_); vk_.destroyPipe(p_pv_i8_);
    }
    vk_.destroy();
    if (fd_ >= 0) { close(fd_); fd_ = -1; }
}

bool VkQi21Engine::computeTimestepMod(float sigma,
                                      std::vector<float>& scale1, std::vector<float>& gate1,
                                      std::vector<float>& scale2, std::vector<float>& gate2,
                                      std::vector<float>& scale_out) {
    uint32_t key = 0;
    memcpy(&key, &sigma, 4);
    auto it = mod_cache_.find(key);
    if (it != mod_cache_.end()) {
        scale1 = it->second[0]; gate1 = it->second[1];
        scale2 = it->second[2]; gate2 = it->second[3];
        scale_out = it->second[4];
        return true;
    }
    const int D = (int)hdr_.dim;
    float emb[256];
    for (int i = 0; i < 128; ++i) {
        double freq = std::exp(-std::log(10000.0) * i / 128.0);
        double ang = (1000.0 * sigma) * freq;
        emb[i]       = (float)std::cos(ang);
        emb[128 + i] = (float)std::sin(ang);
    }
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
    mod_cache_[key] = {scale1, gate1, scale2, gate2, scale_out};
    return true;
}

void VkQi21Engine::ringBegin(int total_layers) {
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
            int slot = next_idx % kSlots;
            int file_idx = next_idx % (int)hdr_.num_layers;
            off_t off = (off_t)(hdr_.layers_offset + (uint64_t)file_idx * hdr_.layer_stride);
            auto t0 = std::chrono::steady_clock::now();
            bool ok = preadExact(fd_, slot_stg_[slot].mapped, hdr_.layer_stride, off);
#if defined(__linux__) || defined(__ANDROID__)
            posix_fadvise(fd_, off, (off_t)hdr_.layer_stride, POSIX_FADV_DONTNEED);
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

const VkBufferObj* VkQi21Engine::ringAcquire(int idx) {
    {
        std::unique_lock<std::mutex> lk(r_mu_);
        r_cv_main_.wait(lk, [&]() { return r_issued_ > idx || r_err_; });
        if (r_err_) return nullptr;
    }
    int slot = idx % kSlots;
    if (use_uma_zero_copy_) {
        // Zero-copy: GPU reads straight from slot_stg_[slot] (DEV|HV|HC|HCACHED)!
        // Caller must call ringRelease(idx) AFTER GPU work completes.
        return &slot_stg_[slot];
    }
    if (!vk_.beginCmd()) return nullptr;
    VkBufferCopy reg{0, 0, hdr_.layer_stride};
    vk_.api.vkCmdCopyBuffer(vk_.cmd, slot_stg_[slot].buffer, buf_layer_dev_.buffer, 1, &reg);
    if (!vk_.submitAndWait()) return nullptr;
    ringRelease(idx);
    return &buf_layer_dev_;
}

void VkQi21Engine::ringRelease(int idx) {
    {
        std::lock_guard<std::mutex> lk(r_mu_);
        if (idx + 1 > r_released_) r_released_ = idx + 1;
    }
    r_cv_feeder_.notify_all();
}

void VkQi21Engine::ringEnd() {
    {
        std::lock_guard<std::mutex> lk(r_mu_);
        r_stop_ = true;
    }
    r_cv_feeder_.notify_all();
    if (feeder_.joinable()) feeder_.join();
}

void VkQi21Engine::cmdQLinear(const VkBufferObj& X, const VkBufferObj& blob, uint64_t q_off, uint64_t sm_off,
                              const VkBufferObj& Y, int M, int N, int K) {
    const VkPipe& p = (hdr_.version == kFormatVersionQ8) ? p_gemm_q8_ : p_gemm_q4_;
    VkBuffer bufs[4] = {X.buffer, blob.buffer, blob.buffer, Y.buffer};
    VkDeviceSize szs[4] = {X.size, blob.size, blob.size, Y.size};
    VkDescriptorSet ds = vk_.bindBuffers(p, bufs, szs);
    struct PC { int M, N, K; uint32_t q_off, sm_off; } pc{M, N, K, (uint32_t)(q_off >> 4), (uint32_t)(sm_off >> 2)};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32(ceilDivU32((uint32_t)N, 4), 16), ceilDivU32(ceilDivU32((uint32_t)M, 4), 4), 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdFp16Linear(const VkBufferObj& X, const VkBufferObj& W, uint64_t w_off,
                                 const VkBufferObj& Y, int M, int N, int K, bool add_to_y) {
    VkBuffer bufs[3] = {X.buffer, W.buffer, Y.buffer};
    VkDeviceSize szs[3] = {X.size, W.size, Y.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_gemm_fp16_, bufs, szs);
    struct PC { int M, N, K; uint32_t w_off_h4; int add; } pc{M, N, K, (uint32_t)(w_off >> 3), add_to_y ? 1 : 0};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_gemm_fp16_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_gemm_fp16_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_gemm_fp16_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32(ceilDivU32((uint32_t)N, 4), 16), ceilDivU32(ceilDivU32((uint32_t)M, 4), 4), 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdLoRABranch(const VkBufferObj& X, const VkBufferObj& blob, uint64_t la_off, uint64_t lb_off,
                                 const VkBufferObj& Y, int M, int N, int K) {
    if (hdr_.lora_rank == 0) return;
    cmdFp16Linear(X, blob, la_off, buf_lora_tmp_, M, (int)hdr_.lora_rank, K, false);
    cmdFp16Linear(buf_lora_tmp_, blob, lb_off, Y, M, N, (int)hdr_.lora_rank, true);
}

void VkQi21Engine::cmdLayerNormMod(const VkBufferObj& H, const VkBufferObj& scale, const VkBufferObj& Out, int M, int D) {
    VkBuffer bufs[3] = {H.buffer, scale.buffer, Out.buffer};
    VkDeviceSize szs[3] = {H.size, scale.size, Out.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_ln_mod_, bufs, szs);
    struct PC { int M, D; } pc{M, D};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_ln_mod_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_ln_mod_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_ln_mod_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, (uint32_t)M, 1, 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdRmsNormRope(const VkBufferObj& X, const VkBufferObj& blob, uint64_t w_off,
                                  const VkBufferObj& cos_b, const VkBufferObj& sin_b, int N, int H) {
    VkBuffer bufs[4] = {X.buffer, blob.buffer, cos_b.buffer, sin_b.buffer};
    VkDeviceSize szs[4] = {X.size, blob.size, cos_b.size, sin_b.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_rms_rope_, bufs, szs);
    struct PC { int N, H; uint32_t w_off_f32; } pc{N, H, (uint32_t)(w_off >> 2)};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_rms_rope_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_rms_rope_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_rms_rope_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, (uint32_t)(N * H), 1, 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdQuantX(const VkBufferObj& X, int M, int K) {
    VkBuffer bufs[3] = {X.buffer, buf_xq_.buffer, buf_xs_.buffer};
    VkDeviceSize szs[3] = {X.size, buf_xq_.size, buf_xs_.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_quant_x_i8_, bufs, szs);
    struct QPC { int M, K; } pc{M, K};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_quant_x_i8_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_quant_x_i8_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_quant_x_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32((uint32_t)(K >> 5), 64), (uint32_t)M, 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdLnModQuant(const VkBufferObj& H, const VkBufferObj& scale, const VkBufferObj& Out,
                                 int M, int D, bool write_out) {
    VkBuffer bufs[5] = {H.buffer, scale.buffer, Out.buffer, buf_xq_.buffer, buf_xs_.buffer};
    VkDeviceSize szs[5] = {H.size, scale.size, Out.size, buf_xq_.size, buf_xs_.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_ln_mod_quant_i8_, bufs, szs);
    struct PC { int M, D, write_out; } pc{M, D, write_out ? 1 : 0};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_ln_mod_quant_i8_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_ln_mod_quant_i8_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_ln_mod_quant_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, (uint32_t)M, 1, 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdSwiGLUQuant(const VkBufferObj& GU, int M, int MLP) {
    VkBuffer bufs[3] = {GU.buffer, buf_xq_.buffer, buf_xs_.buffer};
    VkDeviceSize szs[3] = {GU.size, buf_xq_.size, buf_xs_.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_swiglu_quant_i8_, bufs, szs);
    struct PC { int M, MLP; } pc{M, MLP};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_swiglu_quant_i8_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_swiglu_quant_i8_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_swiglu_quant_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32((uint32_t)(MLP >> 5), 64), (uint32_t)M, 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdW4A8Linear(const VkBufferObj& blob, uint64_t q_off, uint64_t sm_off,
                                 const VkBufferObj& Y, int M, int N, int K) {
    VkBuffer bufs[5] = {buf_xq_.buffer, buf_xs_.buffer, blob.buffer, blob.buffer, Y.buffer};
    VkDeviceSize szs[5] = {buf_xq_.size, buf_xs_.size, blob.size, blob.size, Y.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_w4a8_8x4_, bufs, szs);
    struct PC { int M, N, K; uint32_t q_off, sm_off; } pc{M, N, K, (uint32_t)(q_off >> 4), (uint32_t)(sm_off >> 4)};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_w4a8_8x4_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_w4a8_8x4_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_w4a8_8x4_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32(ceilDivU32((uint32_t)N, 4), 32), ceilDivU32(ceilDivU32((uint32_t)M, 8), 2), 1);
    vk_.barrierCompute();
}

bool VkQi21Engine::runIdpAttention(const VkBufferObj& Kp, const VkBufferObj& Vp, int N, int P, int H) {
    if (!ensureAttnBuffers(N, P, H)) return false;
    const int K_len = P + N;
    const int K_pad = ((K_len + 31) / 32) * 32;
    const int h_batch = attn_h_batch_;
    const int q_blk = std::min(N, attn_max_qblk_);

    // Ensure preceding RoPE/QKV writes to buf_q_/buf_k_/buf_v_ are visible to pack shaders.
    vk_.barrierCompute();

    // 1. Pack & quantize Q[N,H,128], [Kp;Kc], [Vp;Vc] into contiguous head-major INT8 buffers
    {
        VkBuffer bufs[4] = {buf_dummy_kv_.buffer, buf_q_.buffer, buf_qi_.buffer, buf_qs_.buffer};
        VkDeviceSize szs[4] = {buf_dummy_kv_.size, buf_q_.size, buf_qi_.size, buf_qs_.size};
        VkDescriptorSet ds = vk_.bindBuffers(p_pack_qk_i8_, bufs, szs);
        struct PC { int P, N, K_pad, H, mode; } pc{P, N, K_pad, H, 0};
        vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pack_qk_i8_.pipeline);
        vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pack_qk_i8_.layout, 0, 1, &ds, 0, nullptr);
        vk_.api.vkCmdPushConstants(vk_.cmd, p_pack_qk_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
        vk_.api.vkCmdDispatch(vk_.cmd, (uint32_t)N, (uint32_t)H, 1);
    }
    {
        VkBuffer bufs[4] = {Kp.buffer, buf_k_.buffer, buf_ki_.buffer, buf_ks_.buffer};
        VkDeviceSize szs[4] = {Kp.size, buf_k_.size, buf_ki_.size, buf_ks_.size};
        VkDescriptorSet ds = vk_.bindBuffers(p_pack_qk_i8_, bufs, szs);
        struct PC { int P, N, K_pad, H, mode; } pc{P, N, K_pad, H, 1};
        vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pack_qk_i8_.pipeline);
        vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pack_qk_i8_.layout, 0, 1, &ds, 0, nullptr);
        vk_.api.vkCmdPushConstants(vk_.cmd, p_pack_qk_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
        vk_.api.vkCmdDispatch(vk_.cmd, (uint32_t)K_pad, (uint32_t)H, 1);
    }
    {
        VkBuffer bufs[4] = {Vp.buffer, buf_v_.buffer, buf_vi_.buffer, buf_vs_.buffer};
        VkDeviceSize szs[4] = {Vp.size, buf_v_.size, buf_vi_.size, buf_vs_.size};
        VkDescriptorSet ds = vk_.bindBuffers(p_pack_v_i8_, bufs, szs);
        struct PC { int P, N, K_pad, H; } pc{P, N, K_pad, H};
        vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pack_v_i8_.pipeline);
        vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pack_v_i8_.layout, 0, 1, &ds, 0, nullptr);
        vk_.api.vkCmdPushConstants(vk_.cmd, p_pack_v_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
        vk_.api.vkCmdDispatch(vk_.cmd, 4u, (uint32_t)H, 1);
    }
    vk_.barrierCompute();

    // 2. Head-batched & q-tiled QK^T (OpSDotAccSat) -> 1-load Softmax INT8 -> PV (OpSDotAccSat) -> buf_attn_
    // Batch head groups per submit to cut CPU<->GPU sync stalls while staying well below GPU TDR.
    const int batches_per_submit = (N <= 2304) ? 8 : 4;
    int batch_cnt = 0;
    for (int h_base = 0; h_base < H; h_base += h_batch) {
        const int hb = std::min(h_batch, H - h_base);
        const bool is_last_h = (h_base + h_batch >= H);
        if (batch_cnt > 0 && (batch_cnt % batches_per_submit) == 0) {
            if (!vk_.submitAndWait()) return false;
            vk_.api.vkResetDescriptorPool(vk_.device, vk_.desc_pool, 0);
            if (!vk_.beginCmd()) return false;
        }
        for (int q_base = 0; q_base < N; q_base += q_blk) {
            const int qr = std::min(q_blk, N - q_base);
            const bool is_last_q = (q_base + q_blk >= N);
            {
                VkBuffer bufs[5] = {buf_qi_.buffer, buf_ki_.buffer, buf_qs_.buffer, buf_ks_.buffer, buf_s_.buffer};
                VkDeviceSize szs[5] = {buf_qi_.size, buf_ki_.size, buf_qs_.size, buf_ks_.size, buf_s_.size};
                VkDescriptorSet ds = vk_.bindBuffers(p_qk_i8_, bufs, szs);
                struct PC { int N, K_pad, h_base, H_batch; float scale; int q_base, q_rows; }
                    pc{N, K_pad, h_base, hb, 0.08838834764831845f, q_base, qr};
                vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_qk_i8_.pipeline);
                vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_qk_i8_.layout, 0, 1, &ds, 0, nullptr);
                vk_.api.vkCmdPushConstants(vk_.cmd, p_qk_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
                vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32((uint32_t)K_pad, 64), ceilDivU32((uint32_t)qr, 32), (uint32_t)hb);
                vk_.barrierCompute();
            }
            {
                VkBuffer bufs[3] = {buf_s_.buffer, buf_pi_.buffer, buf_ps_.buffer};
                VkDeviceSize szs[3] = {buf_s_.size, buf_pi_.size, buf_ps_.size};
                VkDescriptorSet ds = vk_.bindBuffers(p_softmax_i8_, bufs, szs);
                struct PC { int q_rows, K_len, K_pad, H_batch; } pc{qr, K_len, K_pad, hb};
                vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_softmax_i8_.pipeline);
                vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_softmax_i8_.layout, 0, 1, &ds, 0, nullptr);
                vk_.api.vkCmdPushConstants(vk_.cmd, p_softmax_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
                vk_.api.vkCmdDispatch(vk_.cmd, (uint32_t)qr, (uint32_t)hb, 1);
                vk_.barrierCompute();
            }
            {
                VkBuffer bufs[5] = {buf_pi_.buffer, buf_vi_.buffer, buf_ps_.buffer, buf_vs_.buffer, buf_attn_.buffer};
                VkDeviceSize szs[5] = {buf_pi_.size, buf_vi_.size, buf_ps_.size, buf_vs_.size, buf_attn_.size};
                VkDescriptorSet ds = vk_.bindBuffers(p_pv_i8_, bufs, szs);
                struct PC { int N, K_pad, H, h_base, H_batch, q_base, q_rows; }
                    pc{N, K_pad, H, h_base, hb, q_base, qr};
                vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pv_i8_.pipeline);
                vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_pv_i8_.layout, 0, 1, &ds, 0, nullptr);
                vk_.api.vkCmdPushConstants(vk_.cmd, p_pv_i8_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
                vk_.api.vkCmdDispatch(vk_.cmd, 1u, ceilDivU32((uint32_t)qr, 16), (uint32_t)hb);
                if (!(is_last_h && is_last_q)) vk_.barrierCompute();
            }
        }
        ++batch_cnt;
    }
    vk_.barrierCompute();
    return true;
}

void VkQi21Engine::cmdFlashAttn(const VkBufferObj& Q, const VkBufferObj& Kp, const VkBufferObj& Vp,
                                const VkBufferObj& Kc, const VkBufferObj& Vc, const VkBufferObj& Out,
                                int N, int P, int H, int causal, int b0s, int b0e, int b1s, int b1e) {
    VkBuffer bufs[6] = {Q.buffer, Kp.buffer, Vp.buffer, Kc.buffer, Vc.buffer, Out.buffer};
    VkDeviceSize szs[6] = {Q.size, Kp.size, Vp.size, Kc.size, Vc.size, Out.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_flash_attn_, bufs, szs);
    struct PC { int N, P, H, causal, b0s, b0e, b1s, b1e; } pc{N, P, H, causal, b0s, b0e, b1s, b1e};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_flash_attn_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_flash_attn_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_flash_attn_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32((uint32_t)N, 4) * (uint32_t)H, 1, 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdResidualGate(const VkBufferObj& H, const VkBufferObj& X, const VkBufferObj& gate, int M, int D) {
    VkBuffer bufs[3] = {H.buffer, X.buffer, gate.buffer};
    VkDeviceSize szs[3] = {H.size, X.size, gate.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_res_gate_, bufs, szs);
    struct PC { int M, D; } pc{M, D};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_res_gate_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_res_gate_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_res_gate_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32((uint32_t)D, 16), ceilDivU32((uint32_t)M, 4), 1);
    vk_.barrierCompute();
}

void VkQi21Engine::cmdSwiGLU(const VkBufferObj& GU, const VkBufferObj& Out, int M, int MLP) {
    VkBuffer bufs[2] = {GU.buffer, Out.buffer};
    VkDeviceSize szs[2] = {GU.size, Out.size};
    VkDescriptorSet ds = vk_.bindBuffers(p_swiglu_, bufs, szs);
    struct PC { int M, MLP; } pc{M, MLP};
    vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_swiglu_.pipeline);
    vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_swiglu_.layout, 0, 1, &ds, 0, nullptr);
    vk_.api.vkCmdPushConstants(vk_.cmd, p_swiglu_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32((uint32_t)MLP, 16), ceilDivU32((uint32_t)M, 4), 1);
    vk_.barrierCompute();
}

bool VkQi21Engine::embedText(const float* text_hidden, int L, std::vector<uint16_t>& txt_h_fp16) {
    const int D = (int)hdr_.dim;
    size_t g_txt_bytes = (size_t)hdr_.global_offsets[G_TXT_IN_W2] + (size_t)D * D * 2;
    std::vector<uint8_t> gtmp(g_txt_bytes);
    if (!preadExact(fd_, gtmp.data(), g_txt_bytes, (off_t)hdr_.global_offset)) return false;
#if defined(__linux__) || defined(__ANDROID__)
    posix_fadvise(fd_, (off_t)hdr_.global_offset, (off_t)g_txt_bytes, POSIX_FADV_DONTNEED);
#endif

    VkBufferObj b_gw{}, b_in{}, b_t1{}, b_t2{};
    bool ok = vk_.createBuffer(g_txt_bytes, kStorageRW, kDevLocal, b_gw) &&
              vk_.createBuffer((size_t)L * D * 4, kStorageRW, kDevLocal, b_in) &&
              vk_.createBuffer((size_t)L * D * 2, kStorageRW, kDevLocal, b_t1) &&
              vk_.createBuffer((size_t)L * D * 2, kStorageRW, kDevLocal, b_t2) &&
              vk_.uploadBuffer(b_gw, gtmp.data(), g_txt_bytes) &&
              vk_.uploadBuffer(b_in, text_hidden, (size_t)L * D * 4);
    if (ok) {
        vk_.api.vkResetDescriptorPool(vk_.device, vk_.desc_pool, 0);
        vk_.beginCmd();
        // 1. RMSNorm f32 -> f16
        {
            VkBuffer bufs[3] = {b_in.buffer, b_gw.buffer, b_t1.buffer};
            VkDeviceSize szs[3] = {b_in.size, b_gw.size, b_t1.size};
            VkDescriptorSet ds = vk_.bindBuffers(p_rms_f32_f16_, bufs, szs);
            struct PC { int M, D; uint32_t w_off_f32; } pc{L, D, (uint32_t)(hdr_.global_offsets[G_TXT_NORM_W] >> 2)};
            vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_rms_f32_f16_.pipeline);
            vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_rms_f32_f16_.layout, 0, 1, &ds, 0, nullptr);
            vk_.api.vkCmdPushConstants(vk_.cmd, p_rms_f32_f16_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
            vk_.api.vkCmdDispatch(vk_.cmd, (uint32_t)L, 1, 1);
            vk_.barrierCompute();
        }
        // 2. W1 -> GELU -> W2
        cmdFp16Linear(b_t1, b_gw, hdr_.global_offsets[G_TXT_IN_W1], b_t2, L, D, D, false);
        {
            VkBuffer bufs[1] = {b_t2.buffer};
            VkDeviceSize szs[1] = {b_t2.size};
            VkDescriptorSet ds = vk_.bindBuffers(p_gelu_, bufs, szs);
            int total = L * D;
            vk_.api.vkCmdBindPipeline(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_gelu_.pipeline);
            vk_.api.vkCmdBindDescriptorSets(vk_.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p_gelu_.layout, 0, 1, &ds, 0, nullptr);
            vk_.api.vkCmdPushConstants(vk_.cmd, p_gelu_.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(total), &total);
            vk_.api.vkCmdDispatch(vk_.cmd, ceilDivU32((uint32_t)total, 128), 1, 1);
            vk_.barrierCompute();
        }
        cmdFp16Linear(b_t2, b_gw, hdr_.global_offsets[G_TXT_IN_W2], b_t1, L, D, D, false);
        ok = vk_.submitAndWait();
        if (ok) {
            txt_h_fp16.resize((size_t)L * D);
            ok = vk_.downloadBuffer(b_t1, txt_h_fp16.data(), (size_t)L * D * 2);
        }
    }
    vk_.destroyBuffer(b_t2); vk_.destroyBuffer(b_t1); vk_.destroyBuffer(b_in); vk_.destroyBuffer(b_gw);
    return ok;
}

bool VkQi21Engine::embedImage(const float* latents_fp32, int N, std::vector<uint16_t>& img_h_fp16) {
    const int D = (int)hdr_.dim, C = (int)hdr_.in_ch;
    std::vector<uint16_t> lat_f16((size_t)N * C);
    for (size_t i = 0; i < lat_f16.size(); ++i) lat_f16[i] = fp32ToFp16(latents_fp32[i]);
    VkBufferObj b_in{}, b_out{};
    bool ok = vk_.createBuffer(lat_f16.size() * 2, kStorageRW, kDevLocal, b_in) &&
              vk_.createBuffer((size_t)N * D * 2, kStorageRW, kDevLocal, b_out) &&
              vk_.uploadBuffer(b_in, lat_f16.data(), lat_f16.size() * 2);
    if (ok) {
        vk_.api.vkResetDescriptorPool(vk_.device, vk_.desc_pool, 0);
        vk_.beginCmd();
        cmdFp16Linear(b_in, buf_img_in_w_, 0, b_out, N, D, C, false);
        ok = vk_.submitAndWait();
        if (ok) {
            img_h_fp16.resize((size_t)N * D);
            ok = vk_.downloadBuffer(b_out, img_h_fp16.data(), (size_t)N * D * 2);
        }
    }
    vk_.destroyBuffer(b_out); vk_.destroyBuffer(b_in);
    return ok;
}

bool VkQi21Engine::runPrefix(const uint16_t* txt_h_fp16, int P,
                             const float* rope_cos, const float* rope_sin,
                             std::vector<std::vector<uint16_t>>& prefix_k,
                             std::vector<std::vector<uint16_t>>& prefix_v,
                             StepTimings* timings, int override_layers,
                             int b0s, int b0e, int b1s, int b1e) {
    auto t0 = std::chrono::steady_clock::now();
    const int D = (int)hdr_.dim, H = (int)hdr_.heads, MLP = (int)hdr_.mlp_dim;
    const int nlayers = override_layers > 0 ? override_layers : (int)hdr_.num_layers;
    if (!ensureWorkBuffers(P)) return false;

    std::vector<float> s1, g1, s2, g2, sout;
    if (!computeTimestepMod(0.0f, s1, g1, s2, g2, sout)) return false;

    VkBufferObj b_cos{}, b_sin{};
    bool ok = vk_.uploadBuffer(buf_h_, txt_h_fp16, (size_t)P * D * 2) &&
              vk_.uploadBuffer(buf_scale1_, s1.data(), (size_t)D * 4) &&
              vk_.uploadBuffer(buf_gate1_, g1.data(), (size_t)D * 4) &&
              vk_.uploadBuffer(buf_scale2_, s2.data(), (size_t)D * 4) &&
              vk_.uploadBuffer(buf_gate2_, g2.data(), (size_t)D * 4) &&
              vk_.createBuffer((size_t)P * 64 * 4, kStorageRW, kDevLocal, b_cos) &&
              vk_.createBuffer((size_t)P * 64 * 4, kStorageRW, kDevLocal, b_sin) &&
              vk_.uploadBuffer(b_cos, rope_cos, (size_t)P * 64 * 4) &&
              vk_.uploadBuffer(b_sin, rope_sin, (size_t)P * 64 * 4);
    if (!ok) { vk_.destroyBuffer(b_cos); vk_.destroyBuffer(b_sin); return false; }

    prefix_k.resize(nlayers);
    prefix_v.resize(nlayers);

    ringBegin(nlayers);
    for (int i = 0; i < nlayers; ++i) {
        const VkBufferObj* layer_buf = ringAcquire(i);
        if (!layer_buf) { ok = false; break; }
        vk_.api.vkResetDescriptorPool(vk_.device, vk_.desc_pool, 0);
        vk_.beginCmd();

        cmdLayerNormMod(buf_h_, buf_scale1_, buf_xnorm_, P, D);
        cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_Q_Q], hdr_.layer_offsets[L_TO_Q_SM], buf_q_, P, D, D);
        cmdLoRABranch(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_Q_LA], hdr_.layer_offsets[L_TO_Q_LB], buf_q_, P, D, D);
        cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_K_Q], hdr_.layer_offsets[L_TO_K_SM], buf_k_, P, D, D);
        cmdLoRABranch(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_K_LA], hdr_.layer_offsets[L_TO_K_LB], buf_k_, P, D, D);
        cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_V_Q], hdr_.layer_offsets[L_TO_V_SM], buf_v_, P, D, D);
        cmdLoRABranch(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_V_LA], hdr_.layer_offsets[L_TO_V_LB], buf_v_, P, D, D);
        cmdRmsNormRope(buf_q_, *layer_buf, hdr_.layer_offsets[L_NORM_Q], b_cos, b_sin, P, H);
        cmdRmsNormRope(buf_k_, *layer_buf, hdr_.layer_offsets[L_NORM_K], b_cos, b_sin, P, H);

        if (i + 1 < nlayers) {
            cmdFlashAttn(buf_q_, buf_dummy_kv_, buf_dummy_kv_, buf_k_, buf_v_, buf_attn_, P, 0, H, 1, b0s, b0e, b1s, b1e);
            cmdQLinear(buf_attn_, *layer_buf, hdr_.layer_offsets[L_TO_OUT_Q], hdr_.layer_offsets[L_TO_OUT_SM], buf_proj_, P, D, D);
            cmdLoRABranch(buf_attn_, *layer_buf, hdr_.layer_offsets[L_TO_OUT_LA], hdr_.layer_offsets[L_TO_OUT_LB], buf_proj_, P, D, D);
            cmdResidualGate(buf_h_, buf_proj_, buf_gate1_, P, D);
            cmdLayerNormMod(buf_h_, buf_scale2_, buf_xnorm_, P, D);
            cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_GATE_UP_Q], hdr_.layer_offsets[L_GATE_UP_SM], buf_mlp_gu_, P, MLP * 2, D);
            cmdSwiGLU(buf_mlp_gu_, buf_mlp_act_, P, MLP);
            cmdQLinear(buf_mlp_act_, *layer_buf, hdr_.layer_offsets[L_MLP_OUT_Q], hdr_.layer_offsets[L_MLP_OUT_SM], buf_proj_, P, D, MLP);
            cmdResidualGate(buf_h_, buf_proj_, buf_gate2_, P, D);
        }
        bool sub_ok = vk_.submitAndWait();
        if (use_uma_zero_copy_) ringRelease(i);
        if (!sub_ok) { ok = false; break; }

        prefix_k[i].resize((size_t)P * D);
        prefix_v[i].resize((size_t)P * D);
        if (!vk_.downloadBuffer(buf_k_, prefix_k[i].data(), (size_t)P * D * 2) ||
            !vk_.downloadBuffer(buf_v_, prefix_v[i].data(), (size_t)P * D * 2)) {
            ok = false; break;
        }
    }
    ringEnd();
    vk_.destroyBuffer(b_cos); vk_.destroyBuffer(b_sin);
    if (timings) {
        timings->total_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        timings->io_ms = r_io_ms_;
        timings->gpu_ms = timings->total_ms;
        Qi21Engine::readMemoryMB(timings->cur_rss_mb, timings->peak_rss_mb);
    }
    return ok;
}

bool VkQi21Engine::runStep(const float* latents_fp32, int N, float sigma,
                           const float* rope_cos, const float* rope_sin,
                           const std::vector<std::vector<uint16_t>>& prefix_k,
                           const std::vector<std::vector<uint16_t>>& prefix_v,
                           int P, std::vector<float>& velocity_fp32,
                           StepTimings* timings, int override_layers) {
    auto t0 = std::chrono::steady_clock::now();
    const int D = (int)hdr_.dim, H = (int)hdr_.heads, MLP = (int)hdr_.mlp_dim, C = (int)hdr_.in_ch;
    const int nlayers = override_layers > 0 ? override_layers : (int)hdr_.num_layers;
    if (!ensureWorkBuffers(N)) return false;

    std::vector<float> s1, g1, s2, g2, sout;
    if (!computeTimestepMod(sigma, s1, g1, s2, g2, sout)) return false;

    std::vector<uint16_t> lat_f16((size_t)N * C);
    for (size_t i = 0; i < lat_f16.size(); ++i) lat_f16[i] = fp32ToFp16(latents_fp32[i]);

    VkBufferObj b_lat{}, b_cos{}, b_sin{}, b_pk{}, b_pv{};
    bool ok = vk_.createBuffer(lat_f16.size() * 2, kStorageRW, kDevLocal, b_lat) &&
              vk_.createBuffer((size_t)N * 64 * 4, kStorageRW, kDevLocal, b_cos) &&
              vk_.createBuffer((size_t)N * 64 * 4, kStorageRW, kDevLocal, b_sin) &&
              vk_.createBuffer(std::max<size_t>(16, (size_t)P * D * 2), kStorageRW, kDevLocal, b_pk) &&
              vk_.createBuffer(std::max<size_t>(16, (size_t)P * D * 2), kStorageRW, kDevLocal, b_pv) &&
              vk_.uploadBuffer(b_lat, lat_f16.data(), lat_f16.size() * 2) &&
              vk_.uploadBuffer(b_cos, rope_cos, (size_t)N * 64 * 4) &&
              vk_.uploadBuffer(b_sin, rope_sin, (size_t)N * 64 * 4) &&
              vk_.uploadBuffer(buf_scale1_, s1.data(), (size_t)D * 4) &&
              vk_.uploadBuffer(buf_gate1_, g1.data(), (size_t)D * 4) &&
              vk_.uploadBuffer(buf_scale2_, s2.data(), (size_t)D * 4) &&
              vk_.uploadBuffer(buf_gate2_, g2.data(), (size_t)D * 4) &&
              vk_.uploadBuffer(buf_scale_out_, sout.data(), (size_t)D * 4);

    if (ok) {
        vk_.api.vkResetDescriptorPool(vk_.device, vk_.desc_pool, 0);
        vk_.beginCmd();
        cmdFp16Linear(b_lat, buf_img_in_w_, 0, buf_h_, N, D, C, false);
        ok = vk_.submitAndWait();
    }

    // Pre-stage all prefix K/V layers once before the 32-layer loop (eliminates 64 sync stalls/step!)
    std::vector<VkBufferObj> b_pk_all(nlayers), b_pv_all(nlayers);
    if (ok && P > 0) {
        const size_t kv_bytes = (size_t)P * D * 2;
        const VkMemoryPropertyFlags kv_mem = use_uma_zero_copy_ ? kUmaCached : kDevLocal;
        for (int i = 0; i < nlayers; ++i) {
            int kv_idx = i % (int)prefix_k.size();
            if (!vk_.createBuffer(kv_bytes, kStorageRW, kv_mem, b_pk_all[i]) ||
                !vk_.createBuffer(kv_bytes, kStorageRW, kv_mem, b_pv_all[i]) ||
                !vk_.uploadBuffer(b_pk_all[i], prefix_k[kv_idx].data(), kv_bytes) ||
                !vk_.uploadBuffer(b_pv_all[i], prefix_v[kv_idx].data(), kv_bytes)) {
                ok = false; break;
            }
        }
    }

    const bool fast_w4a8 = use_idp_ && (hdr_.version == kFormatVersion) && (N >= 8);
    const bool fast_attn = use_idp_ && (N >= 64) && (P + N <= 16384);

    if (ok) {
        ringBegin(nlayers);
        for (int i = 0; i < nlayers; ++i) {
            const VkBufferObj* layer_buf = ringAcquire(i);
            if (!layer_buf) { ok = false; break; }
            const VkBufferObj& pk_cur = (P > 0) ? b_pk_all[i] : b_pk;
            const VkBufferObj& pv_cur = (P > 0) ? b_pv_all[i] : b_pv;

            vk_.api.vkResetDescriptorPool(vk_.device, vk_.desc_pool, 0);
            vk_.beginCmd();
            if (fast_w4a8) {
                // Fused LayerNorm + AdaLN + single INT8 quant pass reused across Q, K, V projections!
                cmdLnModQuant(buf_h_, buf_scale1_, buf_xnorm_, N, D, hdr_.lora_rank > 0);
                cmdW4A8Linear(*layer_buf, hdr_.layer_offsets[L_TO_Q_Q], hdr_.layer_offsets[L_TO_Q_SM], buf_q_, N, D, D);
                cmdW4A8Linear(*layer_buf, hdr_.layer_offsets[L_TO_K_Q], hdr_.layer_offsets[L_TO_K_SM], buf_k_, N, D, D);
                cmdW4A8Linear(*layer_buf, hdr_.layer_offsets[L_TO_V_Q], hdr_.layer_offsets[L_TO_V_SM], buf_v_, N, D, D);
            } else {
                cmdLayerNormMod(buf_h_, buf_scale1_, buf_xnorm_, N, D);
                cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_Q_Q], hdr_.layer_offsets[L_TO_Q_SM], buf_q_, N, D, D);
                cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_K_Q], hdr_.layer_offsets[L_TO_K_SM], buf_k_, N, D, D);
                cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_V_Q], hdr_.layer_offsets[L_TO_V_SM], buf_v_, N, D, D);
            }
            cmdLoRABranch(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_Q_LA], hdr_.layer_offsets[L_TO_Q_LB], buf_q_, N, D, D);
            cmdLoRABranch(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_K_LA], hdr_.layer_offsets[L_TO_K_LB], buf_k_, N, D, D);
            cmdLoRABranch(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_TO_V_LA], hdr_.layer_offsets[L_TO_V_LB], buf_v_, N, D, D);
            cmdRmsNormRope(buf_q_, *layer_buf, hdr_.layer_offsets[L_NORM_Q], b_cos, b_sin, N, H);
            cmdRmsNormRope(buf_k_, *layer_buf, hdr_.layer_offsets[L_NORM_K], b_cos, b_sin, N, H);

            bool attn_ok = true;
            if (fast_attn) {
                // Batches head groups internally (1 submit/layer at <=768^2, 2 submits/layer at 1024^2).
                attn_ok = runIdpAttention(pk_cur, pv_cur, N, P, H);
            } else {
                cmdFlashAttn(buf_q_, pk_cur, pv_cur, buf_k_, buf_v_, buf_attn_, N, P, H, 0, 0, 0, 0, 0);
            }
            if (!attn_ok) {
                if (use_uma_zero_copy_) ringRelease(i);
                ok = false; break;
            }

            if (fast_w4a8) {
                cmdQuantX(buf_attn_, N, D);
                cmdW4A8Linear(*layer_buf, hdr_.layer_offsets[L_TO_OUT_Q], hdr_.layer_offsets[L_TO_OUT_SM], buf_proj_, N, D, D);
            } else {
                cmdQLinear(buf_attn_, *layer_buf, hdr_.layer_offsets[L_TO_OUT_Q], hdr_.layer_offsets[L_TO_OUT_SM], buf_proj_, N, D, D);
            }
            cmdLoRABranch(buf_attn_, *layer_buf, hdr_.layer_offsets[L_TO_OUT_LA], hdr_.layer_offsets[L_TO_OUT_LB], buf_proj_, N, D, D);
            cmdResidualGate(buf_h_, buf_proj_, buf_gate1_, N, D);
            if (fast_w4a8) {
                // Fused LN2 + quant (no LoRA on MLP gate_up -> skip writing buf_xnorm_ completely!)
                cmdLnModQuant(buf_h_, buf_scale2_, buf_xnorm_, N, D, false);
                cmdW4A8Linear(*layer_buf, hdr_.layer_offsets[L_GATE_UP_Q], hdr_.layer_offsets[L_GATE_UP_SM], buf_mlp_gu_, N, MLP * 2, D);
                // Fused SwiGLU + quant (skips writing/reading buf_mlp_act_ — 12.9 GB/img saved at 1024^2!)
                cmdSwiGLUQuant(buf_mlp_gu_, N, MLP);
                cmdW4A8Linear(*layer_buf, hdr_.layer_offsets[L_MLP_OUT_Q], hdr_.layer_offsets[L_MLP_OUT_SM], buf_proj_, N, D, MLP);
            } else {
                cmdLayerNormMod(buf_h_, buf_scale2_, buf_xnorm_, N, D);
                cmdQLinear(buf_xnorm_, *layer_buf, hdr_.layer_offsets[L_GATE_UP_Q], hdr_.layer_offsets[L_GATE_UP_SM], buf_mlp_gu_, N, MLP * 2, D);
                cmdSwiGLU(buf_mlp_gu_, buf_mlp_act_, N, MLP);
                cmdQLinear(buf_mlp_act_, *layer_buf, hdr_.layer_offsets[L_MLP_OUT_Q], hdr_.layer_offsets[L_MLP_OUT_SM], buf_proj_, N, D, MLP);
            }
            cmdResidualGate(buf_h_, buf_proj_, buf_gate2_, N, D);
            bool sub_ok = vk_.submitAndWait();
            if (use_uma_zero_copy_) ringRelease(i);
            if (!sub_ok) { ok = false; break; }
        }
        ringEnd();
    }
    for (auto& b : b_pk_all) vk_.destroyBuffer(b);
    for (auto& b : b_pv_all) vk_.destroyBuffer(b);

    if (ok) {
        vk_.api.vkResetDescriptorPool(vk_.device, vk_.desc_pool, 0);
        vk_.beginCmd();
        cmdLayerNormMod(buf_h_, buf_scale_out_, buf_xnorm_, N, D);
        cmdFp16Linear(buf_xnorm_, buf_proj_out_w_, 0, b_lat, N, C, D, false);
        ok = vk_.submitAndWait();
        if (ok) {
            ok = vk_.downloadBuffer(b_lat, lat_f16.data(), lat_f16.size() * 2);
            if (ok) {
                velocity_fp32.resize(lat_f16.size());
                for (size_t i = 0; i < lat_f16.size(); ++i) velocity_fp32[i] = fp16ToFp32(lat_f16[i]);
            }
        }
    }

    vk_.destroyBuffer(b_pv); vk_.destroyBuffer(b_pk);
    vk_.destroyBuffer(b_sin); vk_.destroyBuffer(b_cos); vk_.destroyBuffer(b_lat);
    if (timings) {
        timings->total_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        timings->io_ms = r_io_ms_;
        timings->gpu_ms = timings->total_ms;
        Qi21Engine::readMemoryMB(timings->cur_rss_mb, timings->peak_rss_mb);
    }
    return ok;
}

bool VkQi21Engine::denoise2Step(const float* noise_fp32, int N,
                                const float* rope_cos_target, const float* rope_sin_target,
                                const std::vector<std::vector<uint16_t>>& prefix_k,
                                const std::vector<std::vector<uint16_t>>& prefix_v,
                                int P, std::vector<float>& out_latents_fp32,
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
        for (size_t i = 0; i < out_latents_fp32.size(); ++i) out_latents_fp32[i] += dt * vel[i];
        if (step_cb) step_cb(s, tm.total_ms);
    }
    return true;
}

}  // namespace qi21
