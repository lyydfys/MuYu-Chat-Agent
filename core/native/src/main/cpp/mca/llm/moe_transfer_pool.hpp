#pragma once

#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <thread>
#include <vector>
#if defined(__ANDROID__)
#include <sys/mman.h>
#include <unistd.h>
#endif

namespace mca::llama {

// A single cache callback submits disjoint, already validated host-to-shared
// copies. No thread calls a backend or retains an mmap address across submit().
class MoeTransferPool {
public:
    using Pack = void (*)(const void *, void *, const void *, std::size_t);
    struct Segment;
    class PackedSource {
    public:
        // The caller owns this source and the segment until submit returns.
        // Each distinct key has at most one writer in the current batch.
        virtual bool read(std::size_t key, const Segment &job) noexcept = 0;
        virtual ~PackedSource() = default;
    };
    struct Segment {
        void *dst;
        const void *src;
        std::size_t bytes;
        const void *layout = nullptr;
        Pack pack = nullptr;
        PackedSource *source = nullptr;
        std::size_t key = 0;
        // Optional host slot, exclusively reserved until submit() returns.
        // Pack directly into it to avoid reading device memory back.
        void *retain = nullptr;
    };

    explicit MoeTransferPool(unsigned workers) {
        // If Android declines to start another thread, the owner can still
        // drain all work. Never abandon a joinable thread on partial startup.
        try {
            for (unsigned i = 0; i < workers && i < 5; ++i) {
                threads_.emplace_back([this] { worker(); });
            }
        } catch (...) {
            // Keep the workers we actually got.
        }
    }

    MoeTransferPool(const MoeTransferPool &) = delete;
    MoeTransferPool &operator=(const MoeTransferPool &) = delete;

    // Random expert pages must not trigger sequential readahead of nearby
    // experts. Explicitly request just the selected ranges before packing.
    static void advise(const void *ptr, std::size_t bytes, bool selected) {
#if defined(__ANDROID__)
        static const long page = sysconf(_SC_PAGESIZE);
        if (page <= 0 || !ptr || !bytes) return;
        const auto address = reinterpret_cast<std::uintptr_t>(ptr);
        const auto prefix = address % static_cast<std::uintptr_t>(page);
        if (bytes > SIZE_MAX - prefix) return;
        madvise(reinterpret_cast<void *>(address - prefix), bytes + prefix,
                selected ? MADV_WILLNEED : MADV_RANDOM);
#else
        (void) ptr;
        (void) bytes;
        (void) selected;
#endif
    }

    ~MoeTransferPool() {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            stop_ = true;
        }
        ready_.notify_all();
        for (auto &thread : threads_) thread.join();
    }

    // Called by the context owner, after the router readback fence and before
    // publishing the new slot map. Completion includes every participating CPU.
    void submit(const Segment *segments, std::size_t count) {
        if (!count) return;
        if (count < 2 || threads_.empty()) {
            for (std::size_t i = 0; i < count; ++i) {
                hint(segments[i]);
                copy(segments[i]);
            }
            return;
        }
        // During decode, queue all selected range hints before packing.
        // A hint is best-effort and can safely overlap subsequent reads.
        // Large prefill batches amortize the original serial hint pass.
        const bool serial = count > 48;
        if (serial) {
            for (std::size_t i = 0; i < count; ++i) hint(segments[i]);
        }
        std::unique_lock<std::mutex> lock(mutex_);
        jobs_ = segments;
        count_ = count;
        next_ = 0;
        pending_ = 0;
        parallel_ = !serial;
        end_ = parallel_ ? count * 2 : count;
        ready_.notify_all();
        drain(lock);
        done_.wait(lock, [this] { return pending_ == 0; });
        jobs_ = nullptr;
    }

private:
    static void hint(const Segment &s) {
        if (s.pack && !s.source) advise(s.src, s.bytes, true);
    }
    static void copy(const Segment &s) {
        Segment job = s;
        if (s.retain) job.dst = s.retain;
        if (!job.source || !job.source->read(job.key, job)) {
            if (job.pack) job.pack(job.layout, job.dst, job.src, job.bytes);
            else std::memcpy(job.dst, job.src, job.bytes);
        }
        if (s.retain) std::memcpy(s.dst, s.retain, s.bytes);
    }
    void drain(std::unique_lock<std::mutex> &lock) {
        // Only wait for participants that actually claimed work. A late
        // wakeup sees the current range under the lock and never a stale job.
        ++pending_;
        while (next_ < end_) {
            const auto i = next_++;
            const auto &job = jobs_[i < count_ ? i : i - count_];
            const bool prefetch = parallel_ && i < count_;
            lock.unlock();
            if (prefetch) hint(job);
            else copy(job);
            lock.lock();
        }
        if (--pending_ == 0) done_.notify_one();
    }
    void worker() {
        std::unique_lock<std::mutex> lock(mutex_);
        for (;;) {
            ready_.wait(lock, [this] { return stop_ || next_ < end_; });
            if (stop_) return;
            drain(lock);
        }
    }

    std::mutex mutex_;
    std::condition_variable ready_;
    std::condition_variable done_;
    const Segment *jobs_ = nullptr;
    std::size_t count_ = 0;
    std::size_t pending_ = 0;
    std::size_t next_ = 0;
    std::size_t end_ = 0;
    bool parallel_ = false;
    bool stop_ = false;
    std::vector<std::thread> threads_;
};

} // namespace mca::llama
