#include "ring_streamer.h"

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <unistd.h>

namespace qi21 {

static bool preadAll(int fd, void* dst, size_t bytes, off_t offset) {
    uint8_t* p = static_cast<uint8_t*>(dst);
    size_t done = 0;
    while (done < bytes) {
        ssize_t n = pread(fd, p + done, bytes - done, offset + static_cast<off_t>(done));
        if (n <= 0) return false;
        done += static_cast<size_t>(n);
    }
    return true;
}

bool RingStreamer::init(ClEnv* env, int fd, uint64_t layers_offset, uint64_t layer_stride, uint32_t file_layers) {
    env_ = env;
    fd_ = fd;
    layers_offset_ = layers_offset;
    layer_stride_ = layer_stride;
    file_layers_ = file_layers;

    cl_int err = CL_SUCCESS;
    for (int s = 0; s < kSlots; ++s) {
        // Device-optimal GPU buffer (47% faster on Adreno 740 than CL_MEM_ALLOC_HOST_PTR!)
        slot_buf_[s] = env_->api.clCreateBuffer(
            env_->context, CL_MEM_READ_ONLY, static_cast<size_t>(layer_stride_), nullptr, &err);
        if (err != CL_SUCCESS || !slot_buf_[s]) {
            fprintf(stderr, "[RingStreamer] clCreateBuffer slot %d (%.1f MiB) failed: %d\n",
                    s, layer_stride_ / 1048576.0, err);
            destroy();
            return false;
        }
        void* p = nullptr;
        if (posix_memalign(&p, 4096, static_cast<size_t>(layer_stride_)) != 0 || !p) {
            fprintf(stderr, "[RingStreamer] posix_memalign slot %d failed\n", s);
            destroy();
            return false;
        }
        slot_host_[s] = p;
        slot_mapped_[s] = true;
    }
    return true;
}

void RingStreamer::destroy() {
    endPass();
    if (env_) {
        for (int s = 0; s < kSlots; ++s) {
            if (slot_buf_[s]) {
                env_->api.clReleaseMemObject(slot_buf_[s]);
                slot_buf_[s] = nullptr;
            }
            if (slot_host_[s]) {
                free(slot_host_[s]);
                slot_host_[s] = nullptr;
            }
            slot_mapped_[s] = false;
        }
    }
}

bool RingStreamer::loadLayerIntoSlot(int pass_idx, int slot) {
    auto t0 = std::chrono::steady_clock::now();
    uint32_t file_idx = static_cast<uint32_t>(pass_idx) % file_layers_;
    off_t off = static_cast<off_t>(layers_offset_ + static_cast<uint64_t>(file_idx) * layer_stride_);

    bool ok = preadAll(fd_, slot_host_[slot], static_cast<size_t>(layer_stride_), off);

#if defined(__linux__) || defined(__ANDROID__)
    posix_fadvise(fd_, off, static_cast<off_t>(layer_stride_), POSIX_FADV_DONTNEED);
#endif

    auto t1 = std::chrono::steady_clock::now();
    total_io_ms_ += std::chrono::duration<double, std::milli>(t1 - t0).count();
    return ok;
}

void RingStreamer::feederLoop() {
    for (;;) {
        int idx = -1;
        {
            std::unique_lock<std::mutex> lk(mu_);
            cv_feeder_.wait(lk, [&] {
                return stop_ || (issued_ < total_layers_ && issued_ < released_ + kSlots);
            });
            if (stop_ || issued_ >= total_layers_) return;
            idx = issued_;
        }
        int slot = idx % kSlots;
        bool ok = loadLayerIntoSlot(idx, slot);
        {
            std::lock_guard<std::mutex> lk(mu_);
            if (!ok) {
                io_error_ = true;
                stop_ = true;
            } else {
                ++issued_;
            }
        }
        cv_main_.notify_all();
        if (!ok) return;
    }
}

void RingStreamer::beginPass(int total_layers) {
    endPass();
    total_layers_ = total_layers;
    issued_ = 0;
    released_ = 0;
    stop_ = false;
    io_error_ = false;
    total_io_ms_ = 0.0;
    feeder_ = std::thread([this] { feederLoop(); });
}

cl_mem RingStreamer::acquire(int idx) {
    {
        std::unique_lock<std::mutex> lk(mu_);
        cv_main_.wait(lk, [&] { return issued_ > idx || io_error_ || stop_; });
        if (io_error_) return nullptr;
    }
    int slot = idx % kSlots;
    // Fast ~2.6 ms copy from host staging into device-optimal GPU buffer (main thread only)
    env_->api.clEnqueueWriteBuffer(
        env_->queue, slot_buf_[slot], CL_FALSE, 0, static_cast<size_t>(layer_stride_),
        slot_host_[slot], 0, nullptr, nullptr);
    return slot_buf_[slot];
}

void RingStreamer::release(int idx) {
    {
        std::lock_guard<std::mutex> lk(mu_);
        released_ = idx + 1;
    }
    cv_feeder_.notify_one();
}

void RingStreamer::endPass() {
    if (feeder_.joinable()) {
        {
            std::lock_guard<std::mutex> lk(mu_);
            stop_ = true;
        }
        cv_feeder_.notify_all();
        feeder_.join();
    }
}

}  // namespace qi21
