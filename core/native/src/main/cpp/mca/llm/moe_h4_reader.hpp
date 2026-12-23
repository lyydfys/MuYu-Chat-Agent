#pragma once

#include "moe_transfer_pool.hpp"

#include <atomic>
#include <cerrno>
#include <cstdint>
#if defined(__linux__)
#include <unistd.h>
#endif

namespace mca::llama {

// A Q4_0 H4 projection spans 144 4-KiB pages. Issue a positioned read in
// each existing transfer worker, then run the normal byte-exact DSP packer.
// Six slots cover the transfer pool and its joining owner. Every error gives
// the whole job back to the original mapping, never a partial destination.
class MoeH4Reader final : public MoeTransferPool::PackedSource {
    static constexpr unsigned readers = 6;
    std::unique_ptr<unsigned char[]> scratch_;
    std::atomic<unsigned> busy_{0};
    std::atomic<uint64_t> reads_{0}, failures_{0};
    uintptr_t base_ = 0;
    size_t length_ = 0;
    int fd_ = -1; // borrowed from the parent model

public:
    static constexpr size_t projection = 2048 * 512 / 32 * 18;

    // Before any transfers. Only a single read-only GGUF mapping is used.
    bool configure(int fd, const void *base, size_t bytes) noexcept {
#if defined(__linux__)
        if (scratch_ || fd < 0 || !base || bytes < projection || sizeof(off_t) < 8 || bytes > INT64_MAX) return false;
        scratch_.reset(new (std::nothrow) unsigned char[projection * readers]);
        if (!scratch_) return false;
        fd_ = fd;
        base_ = reinterpret_cast<uintptr_t>(base);
        length_ = bytes;
        return true;
#else
        (void)fd; (void)base; (void)bytes;
        return false;
#endif
    }

    bool assign(MoeTransferPool::Segment &job) noexcept {
        if (!scratch_ || !job.pack || job.source || job.retain || job.evict ||
            job.bytes != projection || !job.layout || !job.src || !job.dst || failures() >= 3) return false;
        const auto ptr = reinterpret_cast<uintptr_t>(job.src);
        if (ptr < base_ || ptr - base_ > length_ - projection) return false;
        job.source = this;
        job.key = ptr - base_;
        return true;
    }

    bool read(size_t offset, const MoeTransferPool::Segment &job) noexcept override {
#if defined(__linux__)
        if (!scratch_ || job.bytes != projection || offset > length_ - projection ||
            job.source != this || reinterpret_cast<uintptr_t>(job.src) != base_ + offset) return false;
        unsigned mask = busy_.load(std::memory_order_relaxed), bit, slot;
        do {
            const unsigned free = ~mask & ((1u << readers) - 1);
            if (!free) return false;
            slot = __builtin_ctz(free);
            bit = 1u << slot;
        } while (!busy_.compare_exchange_weak(mask, mask | bit, std::memory_order_acquire));
        auto *data = scratch_.get() + slot * projection;
        size_t done = 0;
        while (done < projection) {
            const auto n = pread(fd_, data + done, projection - done, static_cast<off_t>(offset + done));
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) break;
            done += size_t(n);
        }
        if (done == projection) {
            job.pack(job.layout, job.dst, data, projection);
            reads_.fetch_add(1, std::memory_order_relaxed);
        } else {
            failures_.fetch_add(1, std::memory_order_relaxed);
        }
        busy_.fetch_and(~bit, std::memory_order_release);
        return done == projection;
#else
        (void)offset; (void)job;
        return false;
#endif
    }

    uint64_t reads() const { return reads_.load(std::memory_order_relaxed); }
    uint64_t failures() const { return failures_.load(std::memory_order_relaxed); }
};

} // namespace mca::llama
