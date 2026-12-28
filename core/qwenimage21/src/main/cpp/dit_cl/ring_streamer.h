#pragma once

#include "cl_loader.h"
#include "qi21_format.h"

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace qi21 {

// 2-slot double-buffered layer streamer inspired by sfumato-ai/tela's Ring + RingFeeder.
// Reads each 4KB-aligned layer blob directly from disk into an OpenCL UMA host-accessible buffer
// via pread() and immediately evicts OS page cache via posix_fadvise(POSIX_FADV_DONTNEED) so
// host RAM stays strictly bounded to 2 layer slots (~264 MiB), independent of total model size.
class RingStreamer {
public:
    static constexpr int kSlots = 2;

    RingStreamer() = default;
    ~RingStreamer() { destroy(); }
    RingStreamer(const RingStreamer&) = delete;
    RingStreamer& operator=(const RingStreamer&) = delete;

    bool init(ClEnv* env, int fd, uint64_t layers_offset, uint64_t layer_stride, uint32_t file_layers);
    void destroy();

    // Begin a pass over `total_layers` (may exceed `file_layers` when benchmarking with wrap-around).
    void beginPass(int total_layers);
    // Wait until layer `idx` is loaded in its ring slot and return the OpenCL cl_mem buffer.
    cl_mem acquire(int idx);
    // Mark layer `idx` as done on the GPU so its slot can be refilled with layer `idx + kSlots`.
    void release(int idx);
    // Stop background feeder thread at end of pass.
    void endPass();

    double totalIoMs() const { return total_io_ms_; }

private:
    void feederLoop();
    bool loadLayerIntoSlot(int pass_idx, int slot);

    ClEnv* env_ = nullptr;
    int fd_ = -1;
    uint64_t layers_offset_ = 0;
    uint64_t layer_stride_ = 0;
    uint32_t file_layers_ = 0;

    cl_mem slot_buf_[kSlots] = {nullptr, nullptr};
    void* slot_host_[kSlots] = {nullptr, nullptr};
    bool slot_mapped_[kSlots] = {false, false};

    std::thread feeder_;
    std::mutex mu_;
    std::condition_variable cv_feeder_;
    std::condition_variable cv_main_;
    int total_layers_ = 0;
    int issued_ = 0;
    int released_ = 0;
    bool stop_ = false;
    bool io_error_ = false;
    double total_io_ms_ = 0.0;
};

}  // namespace qi21
