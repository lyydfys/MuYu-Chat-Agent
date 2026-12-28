#pragma once

#include "dit_engine.h"
#include "vk_loader.h"

#include <array>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace qi21 {

// Standalone native C++17 + Vulkan Compute Layer-by-Layer Streaming DiT Engine.
// Reads the EXACT same .qi21 (v1 Q4 and v2 Q8) files as Qi21Engine with zero conversion.
class VkQi21Engine {
public:
    VkQi21Engine() = default;
    ~VkQi21Engine() { unload(); }
    VkQi21Engine(const VkQi21Engine&) = delete;
    VkQi21Engine& operator=(const VkQi21Engine&) = delete;

    bool load(const std::string& qi21_path, bool verbose = true);
    void unload();

    const FileHeader& header() const { return hdr_; }

    bool embedText(const float* text_hidden, int L, std::vector<uint16_t>& txt_h_fp16);
    bool embedImage(const float* latents_fp32, int N, std::vector<uint16_t>& img_h_fp16);

    bool runPrefix(const uint16_t* txt_h_fp16, int P,
                   const float* rope_cos, const float* rope_sin,
                   std::vector<std::vector<uint16_t>>& prefix_k,
                   std::vector<std::vector<uint16_t>>& prefix_v,
                   StepTimings* timings = nullptr,
                   int override_layers = 0,
                   int b0s = 0, int b0e = 0, int b1s = 0, int b1e = 0);

    bool runStep(const float* latents_fp32, int N, float sigma,
                 const float* rope_cos, const float* rope_sin,
                 const std::vector<std::vector<uint16_t>>& prefix_k,
                 const std::vector<std::vector<uint16_t>>& prefix_v,
                 int P,
                 std::vector<float>& velocity_fp32,
                 StepTimings* timings = nullptr,
                 int override_layers = 0);

    bool denoise2Step(const float* noise_fp32, int N,
                      const float* rope_cos_target, const float* rope_sin_target,
                      const std::vector<std::vector<uint16_t>>& prefix_k,
                      const std::vector<std::vector<uint16_t>>& prefix_v,
                      int P,
                      std::vector<float>& out_latents_fp32,
                      std::function<void(int, double)> step_cb = nullptr,
                      int override_layers = 0);

private:
    bool buildPipelines();
    bool ensureWorkBuffers(int M);
    void releaseWorkBuffers();

    bool computeTimestepMod(float sigma,
                            std::vector<float>& scale1, std::vector<float>& gate1,
                            std::vector<float>& scale2, std::vector<float>& gate2,
                            std::vector<float>& scale_out);

    // Command recording helpers (call inside beginCmd() .. submitAndWait())
    void cmdQLinear(const VkBufferObj& X, const VkBufferObj& blob, uint64_t q_off, uint64_t sm_off,
                    const VkBufferObj& Y, int M, int N, int K);
    void cmdQuantX(const VkBufferObj& X, int M, int K);
    void cmdLnModQuant(const VkBufferObj& H, const VkBufferObj& scale, const VkBufferObj& Out,
                       int M, int D, bool write_out);
    void cmdSwiGLUQuant(const VkBufferObj& GU, int M, int MLP);
    void cmdW4A8Linear(const VkBufferObj& blob, uint64_t q_off, uint64_t sm_off,
                       const VkBufferObj& Y, int M, int N, int K);
    void cmdFp16Linear(const VkBufferObj& X, const VkBufferObj& W, uint64_t w_off,
                       const VkBufferObj& Y, int M, int N, int K, bool add_to_y);
    void cmdLoRABranch(const VkBufferObj& X, const VkBufferObj& blob, uint64_t la_off, uint64_t lb_off,
                       const VkBufferObj& Y, int M, int N, int K);
    void cmdLayerNormMod(const VkBufferObj& H, const VkBufferObj& scale, const VkBufferObj& Out, int M, int D);
    void cmdRmsNormRope(const VkBufferObj& X, const VkBufferObj& blob, uint64_t w_off,
                        const VkBufferObj& cos_b, const VkBufferObj& sin_b, int N, int H);
    void cmdFlashAttn(const VkBufferObj& Q, const VkBufferObj& Kp, const VkBufferObj& Vp,
                      const VkBufferObj& Kc, const VkBufferObj& Vc, const VkBufferObj& Out,
                      int N, int P, int H, int causal, int b0s, int b0e, int b1s, int b1e);
    bool runIdpAttention(const VkBufferObj& Kp, const VkBufferObj& Vp, int N, int P, int H);
    bool ensureAttnBuffers(int N, int P, int H);
    void releaseAttnBuffers();
    void cmdResidualGate(const VkBufferObj& H, const VkBufferObj& X, const VkBufferObj& gate, int M, int D);
    void cmdSwiGLU(const VkBufferObj& GU, const VkBufferObj& Out, int M, int MLP);

    // 2-slot host-staging async pread ring (zero-copy direct GPU buffer on UMA cached devices)
    void ringBegin(int total_layers);
    const VkBufferObj* ringAcquire(int idx);
    void ringRelease(int idx);
    void ringEnd();

    VkEnv vk_;
    int fd_ = -1;
    FileHeader hdr_{};
    bool use_idp_ = false;
    bool use_uma_zero_copy_ = false;

    VkPipe p_gemm_q4_{}, p_gemm_q8_{}, p_gemm_fp16_{}, p_ln_mod_{}, p_rms_rope_{};
    VkPipe p_flash_attn_{}, p_res_gate_{}, p_swiglu_{}, p_rms_f32_f16_{}, p_gelu_{};
    VkPipe p_quant_x_i8_{}, p_ln_mod_quant_i8_{}, p_swiglu_quant_i8_{}, p_w4a8_8x4_{};
    VkPipe p_pack_qk_i8_{}, p_pack_v_i8_{}, p_qk_i8_{}, p_softmax_i8_{}, p_pv_i8_{};

    VkBufferObj buf_img_in_w_{}, buf_proj_out_w_{};
    VkBufferObj buf_scale1_{}, buf_gate1_{}, buf_scale2_{}, buf_gate2_{}, buf_scale_out_{}, buf_dummy_kv_{};
    VkBufferObj buf_layer_dev_{};

    // 2-slot ring (staging on discrete GPUs; direct DEV|HV|HC|HCACHED GPU buffers on UMA!)
    static constexpr int kSlots = 2;
    VkBufferObj slot_stg_[kSlots]{};
    std::thread feeder_;
    std::mutex r_mu_;
    std::condition_variable r_cv_feeder_, r_cv_main_;
    int r_total_ = 0, r_issued_ = 0, r_released_ = 0;
    bool r_stop_ = false, r_err_ = false;
    double r_io_ms_ = 0.0;

    // Cached fixed-sigma modulation vectors (eliminates 582 MiB CPU reads/matvecs per image)
    std::unordered_map<uint32_t, std::array<std::vector<float>, 5>> mod_cache_;

    int max_M_ = 0;
    VkBufferObj buf_h_{}, buf_xnorm_{}, buf_q_{}, buf_k_{}, buf_v_{};
    VkBufferObj buf_attn_{}, buf_proj_{}, buf_lora_tmp_{}, buf_mlp_gu_{}, buf_mlp_act_{};
    VkBufferObj buf_xq_{}, buf_xs_{};

    // Reusable head-batched INT8 attention scratch buffers
    int attn_max_N_ = 0, attn_max_Kpad_ = 0, attn_H_ = 0, attn_h_batch_ = 0, attn_max_qblk_ = 0;
    VkBufferObj buf_qi_{}, buf_ki_{}, buf_vi_{}, buf_qs_{}, buf_ks_{}, buf_vs_{};
    VkBufferObj buf_s_{}, buf_pi_{}, buf_ps_{};
};

}  // namespace qi21
