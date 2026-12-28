#pragma once

#include "cl_loader.h"
#include "qi21_format.h"
#include "ring_streamer.h"

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace qi21 {

struct StepTimings {
    double total_ms = 0.0;
    double io_ms = 0.0;
    double gpu_ms = 0.0;
    double peak_rss_mb = 0.0;
    double cur_rss_mb = 0.0;
};

// Standalone native C++17 + OpenCL Layer-by-Layer Streaming DiT Engine for Qwen-Image-2.1 DMD2 2-step.
class Qi21Engine {
public:
    Qi21Engine() = default;
    ~Qi21Engine() { unload(); }
    Qi21Engine(const Qi21Engine&) = delete;
    Qi21Engine& operator=(const Qi21Engine&) = delete;

    bool load(const std::string& qi21_path, bool verbose = true);
    void unload();

    const FileHeader& header() const { return hdr_; }

    // Stage 1: txt_in(text_hidden [L, 4096] fp32) -> txt_h [L, 4096] fp16
    bool embedText(const float* text_hidden, int L, std::vector<uint16_t>& txt_h_fp16);
    // Stage 1b (edit): img_in(cond_latents [N, 64] fp32) -> img_h [N, 4096] fp16
    bool embedImage(const float* latents_fp32, int N, std::vector<uint16_t>& img_h_fp16);

    // Stage 2: Prefix pass over P tokens (timestep=0, block-causal) -> prefix_kv[layer] = {K[P,4096], V[P,4096]} fp16.
    // [b0s, b0e) and [b1s, b1e) mark optional bidirectional reference-image blocks inside the prefix (0,0 for T2I).
    bool runPrefix(const uint16_t* txt_h_fp16, int P,
                   const float* rope_cos, const float* rope_sin,
                   std::vector<std::vector<uint16_t>>& prefix_k,
                   std::vector<std::vector<uint16_t>>& prefix_v,
                   StepTimings* timings = nullptr,
                   int override_layers = 0,
                   int b0s = 0, int b0e = 0, int b1s = 0, int b1e = 0);

    // Stage 3: Single denoising step over N image tokens at `sigma` against cached prefix K/V.
    // latents_fp32: [N, 64] -> velocity_fp32: [N, 64].
    bool runStep(const float* latents_fp32, int N, float sigma,
                 const float* rope_cos, const float* rope_sin,
                 const std::vector<std::vector<uint16_t>>& prefix_k,
                 const std::vector<std::vector<uint16_t>>& prefix_v,
                 int P,
                 std::vector<float>& velocity_fp32,
                 StepTimings* timings = nullptr,
                 int override_layers = 0);

    // Full 2-step DMD2 denoising loop: fixed sigmas = [1.0, 0.5, 0.0], true_cfg_scale = 1.0.
    bool denoise2Step(const float* noise_fp32, int N,
                      const float* rope_cos_target, const float* rope_sin_target,
                      const std::vector<std::vector<uint16_t>>& prefix_k,
                      const std::vector<std::vector<uint16_t>>& prefix_v,
                      int P,
                      std::vector<float>& out_latents_fp32,
                      std::function<void(int, double)> step_cb = nullptr,
                      int override_layers = 0);

    // Utility: QwenImage21Rope tables for T2I (text_len L, latent H x W)
    static void buildT2IRope(int L, int H, int W, std::vector<float>& cos_tab, std::vector<float>& sin_tab);
    static void readMemoryMB(double& cur_rss_mb, double& peak_rss_mb);

private:
    bool buildKernels();
    bool ensureWorkBuffers(int M);
    void releaseWorkBuffers();

    // Computes scale1, gate1, scale2, gate2, scale_out [4096] fp32 on CPU directly from file (0 GPU RAM).
    bool computeTimestepMod(float sigma,
                            std::vector<float>& scale1, std::vector<float>& gate1,
                            std::vector<float>& scale2, std::vector<float>& gate2,
                            std::vector<float>& scale_out);

    bool runQ4Linear(cl_mem X, cl_mem layer_blob, uint64_t q_off, uint64_t sm_off,
                     cl_mem Y, int M, int N, int K);
    bool runFp16Linear(cl_mem X, cl_mem w_blob, uint64_t w_off,
                       cl_mem Y, int M, int N, int K, bool add_to_y);
    bool runLoRABranch(cl_mem X, cl_mem layer_blob, uint64_t la_off, uint64_t lb_off,
                       cl_mem Y, int M, int N, int K);

    ClEnv env_;
    RingStreamer ring_;
    int fd_ = -1;
    FileHeader hdr_{};

    // Tiny resident global buffers (~1 MiB total)
    cl_mem buf_img_in_w_ = nullptr;
    cl_mem buf_proj_out_w_ = nullptr;

    // OpenCL program & kernels
    cl_program program_ = nullptr;
    cl_kernel k_gemm_q4_ = nullptr;
    cl_kernel k_gemm_q8_ = nullptr;
    cl_kernel k_gemm_fp16_ = nullptr;
    cl_kernel k_layernorm_mod_ = nullptr;
    cl_kernel k_rmsnorm_rope_ = nullptr;
    cl_kernel k_flash_attn_ = nullptr;
    cl_kernel k_residual_gate_ = nullptr;
    cl_kernel k_swiglu_ = nullptr;
    cl_kernel k_rmsnorm_f32_f16_ = nullptr;
    cl_kernel k_gelu_ = nullptr;

    // Reusable activation buffers sized for max_M_
    int max_M_ = 0;
    cl_mem buf_h_ = nullptr;
    cl_mem buf_xnorm_ = nullptr;
    cl_mem buf_q_ = nullptr;
    cl_mem buf_k_ = nullptr;
    cl_mem buf_v_ = nullptr;
    cl_mem buf_attn_ = nullptr;
    cl_mem buf_proj_ = nullptr;
    cl_mem buf_lora_tmp_ = nullptr;
    cl_mem buf_mlp_gu_ = nullptr;
    cl_mem buf_mlp_act_ = nullptr;
    cl_mem buf_scale1_ = nullptr;
    cl_mem buf_gate1_ = nullptr;
    cl_mem buf_scale2_ = nullptr;
    cl_mem buf_gate2_ = nullptr;
    cl_mem buf_scale_out_ = nullptr;
    cl_mem buf_dummy_kv_ = nullptr;
};

}  // namespace qi21
