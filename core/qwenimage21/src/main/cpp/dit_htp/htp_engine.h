#pragma once

#include "dit_engine.h"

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

// Standalone native C++17 + Direct Hexagon DSP (unsigned PD + HMX/HVX/VTCM)
// layer-by-layer streaming DiT engine for Qwen-Image-2.1 DMD2 2-step Q4 (.qi21 v1).
//
// Universal device admission: NEVER checks chipset/model/allowlists. Dynamically
// probes libcdsprpc.so, DSP ARCH_VER, unsigned PD support, matching checked-in
// skeleton libqi21_htp_vNN.so on ADSP_LIBRARY_PATH, and real runtime VTCM/HVX/HMX
// initialization. Returns false cleanly on unsupported runtimes so the caller
// falls back seamlessly to VkQi21Engine.
class HtpQi21Engine {
public:
    HtpQi21Engine() = default;
    ~HtpQi21Engine() { unload(); }
    HtpQi21Engine(const HtpQi21Engine&) = delete;
    HtpQi21Engine& operator=(const HtpQi21Engine&) = delete;

    // Fast dynamic capability probe (no allowlists). Optionally reports the
    // resolved Hexagon arch version (e.g. 79, 81) and a concise diagnostic reason.
    static bool probeAvailable(int* out_arch_ver = nullptr, std::string* out_reason = nullptr);

    bool load(const std::string& qi21_path, bool verbose = true);
    void unload();

    const FileHeader& header() const { return hdr_; }
    int archVersion() const { return arch_ver_; }
    const std::string& lastError() const { return last_error_; }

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
    struct RpcBuf {
        uint8_t* ptr = nullptr;
        int fd = -1;
        size_t bytes = 0;
        bool mapped = false;
    };

    bool allocRpcBuf(size_t bytes, RpcBuf& out);
    void freeRpcBuf(RpcBuf& buf);
    bool ensureWorkBuffers(int M, int P);
    void releaseWorkBuffers();

    bool computeTimestepMod(float sigma,
                            std::vector<float>& scale1, std::vector<float>& gate1,
                            std::vector<float>& scale2, std::vector<float>& gate2,
                            std::vector<float>& scale_out);

    void ringBegin(int total_layers);
    const RpcBuf* ringAcquire(int idx);
    void ringRelease(int idx);
    void ringEnd();

    int fd_ = -1;
    FileHeader hdr_{};
    uint64_t handle_ = 0;
    int domain_ = 3;
    int arch_ver_ = 0;
    uint32_t n_threads_ = 0;
    uint32_t n_hvx_ = 0;
    uint64_t vtcm_bytes_ = 0;
    std::string last_error_;

    std::vector<uint16_t> img_in_w_;
    std::vector<uint16_t> proj_out_w_;
    std::unordered_map<uint32_t, std::array<std::vector<float>, 5>> mod_cache_;

    static constexpr int kSlots = 2;
    RpcBuf slot_buf_[kSlots]{};
    std::thread feeder_;
    std::mutex r_mu_;
    std::condition_variable r_cv_feeder_, r_cv_main_;
    int r_total_ = 0, r_issued_ = 0, r_released_ = 0;
    bool r_stop_ = false, r_err_ = false;
    double r_io_ms_ = 0.0;

    int act_max_M_ = 0;
    size_t kv_past_cap_ = 0;
    int rope_max_M_ = 0;
    RpcBuf act_buf_{};
    RpcBuf kv_past_buf_{};
    RpcBuf rope_buf_{};
    RpcBuf mod_buf_{};
};

}  // namespace qi21
