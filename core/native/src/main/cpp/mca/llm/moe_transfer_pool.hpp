#pragma once

#include <algorithm>
#include <array>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <thread>
#include <utility>
#include <vector>
#if defined(__ANDROID__)
#include <sys/mman.h>
#include <unistd.h>
#endif

namespace mca::llama {

// A single cache callback submits disjoint, already validated host-to-shared
// copies. No worker calls a backend or outlives its ticket's completion fence.
class MoeTransferPool {
public:
    using Pack = void (*)(const void *, void *, const void *, std::size_t);
    struct Segment;
    class PackedSource {
    public:
        // The caller owns this source and all buffers until the batch joins.
        // Each distinct key has at most one writer in the current batch.
        virtual bool read(std::size_t key, const Segment &job) noexcept = 0;
        // Optional gate/up/down scatter read. Returning false asks the pool
        // to overwrite every destination with its individual transfer.
        virtual bool read_expert(const Segment *) noexcept { return false; }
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
        // Optional host slot, exclusively reserved until the batch joins.
        // Pack directly into it to avoid reading device memory back.
        void *retain = nullptr;
        // Exclusive tier only. Save the old packed bank slot before any
        // operation can overwrite it, including a partially successful read.
        void *evict = nullptr;
    };

    explicit MoeTransferPool(unsigned workers) {
        grow_idle(workers);
    }

    // Context initialization only, before the first ticket is issued.
    void grow_idle(unsigned workers) {
        // If Android declines to start another thread, the owner can still
        // drain all work. Never abandon a joinable thread on partial startup.
        try {
            for (auto i = threads_.size(); i < workers && i < 5; ++i) {
                threads_.emplace_back([this, i] { worker(i); });
            }
        } catch (...) {
            // Keep the workers we actually got.
        }
    }

    MoeTransferPool(const MoeTransferPool &) = delete;
    MoeTransferPool &operator=(const MoeTransferPool &) = delete;

    // Owner only, between batches. Park unused workers without waking
    // them on every projection. Existing tickets keep their original team.
    bool limit_idle(unsigned workers) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (jobs_ || queued_ || pending_) return false;
        allowance_ = std::min(workers, unsigned(ready_.size()));
        return true;
    }
    unsigned workers() const { return std::min<unsigned>(allowance_, threads_.size()); }
    uint64_t wake_signals() const { return wake_signals_; }

    // One in-flight layer per context. The owner publishes complete immutable
    // descriptors, then may prepare the other projections while workers start
    // on the first. The owner may hand a ticket to the same synchronous graph
    // evaluation, which joins before reading the bank or exiting on any path.
    class Ticket {
        friend class MoeTransferPool;
        explicit Ticket(MoeTransferPool *pool) : pool_(pool) {}
        MoeTransferPool *pool_;
    public:
        Ticket() : pool_(nullptr) {}
        Ticket(Ticket &&other) noexcept : pool_(std::exchange(other.pool_, nullptr)) {}
        Ticket(const Ticket &) = delete;
        Ticket &operator=(const Ticket &) = delete;
        ~Ticket() { wait(); }
        bool active() const { return pool_ != nullptr; }
        // With grouped=true the array is projection-major: all gate jobs,
        // all up jobs, then all down jobs in identical expert order.
        void append(const Segment *jobs, std::size_t count, bool grouped = false) {
            if (!count) return;
            grouped = grouped && count % 3 == 0;
            if (pool_ && pool_->enqueue(jobs, count, grouped)) return;
            // Empty pool, allocation failure or a full queue. The caller
            // still owns these disjoint destinations until wait().
            for (std::size_t i = 0; i < count; ++i) hint(jobs[i]);
            if (grouped) {
                for (std::size_t i = 0; i < count / 3; ++i) copy_expert(jobs + i, count / 3);
            } else {
                for (std::size_t i = 0; i < count; ++i) copy(jobs[i]);
            }
        }
        // Single owner. A complete layer is stored projection-major, but
        // scheduled in expert order so early slots become usable together.
        // A failed admission publishes nothing and leaves append() available.
        bool publish(const Segment *jobs, std::size_t experts, bool scatter = false) {
            return pool_ && jobs && experts && experts <= 24 &&
                   pool_->enqueue(jobs, 3 * experts, scatter, experts);
        }
        // Projection-major input. A scatter reader owns all three parts at
        // once, so only independent transfers can use the shorter barrier.
        bool publish_gate_up_first(const Segment *jobs, std::size_t experts) {
            return pool_ && jobs && experts && experts <= 24 &&
                   pool_->enqueue(jobs, 3 * experts, false, experts, true);
        }
        // Zero means use the ordinary join. A nonzero result guarantees
        // both input projections are visible and names outstanding down
        // slots. The ticket still pins ALL buffers until wait().
        uint32_t pending_down() {
            if (!pool_) return 0;
            std::unique_lock<std::mutex> lock(pool_->mutex_);
            if (!pool_->gate_first_) return 0;
            pool_->drain(lock, true);
            pool_->done_.wait(lock, [this] { return pool_->gate_up_done(); });
            return pool_->all_slots() & ~pool_->completed_[2];
        }
        // The queue mutex publishes all three projection stores. An assist
        // may claim unstarted jobs but never waits for another worker's IO.
        uint32_t ready(bool assist = false) {
            if (!pool_) return 0;
            std::unique_lock<std::mutex> lock(pool_->mutex_);
            if (!pool_->tracked_) return 0;
            if (assist && pool_->next_ < pool_->end_) pool_->drain(lock);
            const auto &done = pool_->completed_;
            return done[0] & done[1] & done[2];
        }
        void wait() {
            if (!pool_) return;
            pool_->join_batch();
            pool_ = nullptr;
        }
    };

    Ticket begin(bool enabled = true) {
        if (!enabled || !workers()) return Ticket(nullptr);
        if (!queue_) queue_.reset(new (std::nothrow) Queue);
        if (!queue_) return Ticket(nullptr);
        std::lock_guard<std::mutex> lock(mutex_);
        if (jobs_ || queued_) return Ticket(nullptr);
        queued_ = true;
        count_ = next_ = next_hint_ = end_ = 0;
        tracked_ = 0;
        gate_first_ = false;
        completed_.fill(0);
        return Ticket(this);
    }

    // Random expert pages must not trigger sequential readahead of nearby
    // experts. Explicitly request just the selected ranges before packing.
    static bool advise(const void *ptr, std::size_t bytes, bool selected) {
#if defined(__ANDROID__)
        static const long page = sysconf(_SC_PAGESIZE);
        if (page <= 0 || !ptr || !bytes) return false;
        const auto address = reinterpret_cast<std::uintptr_t>(ptr);
        const auto prefix = address % static_cast<std::uintptr_t>(page);
        if (bytes > SIZE_MAX - prefix) return false;
        return madvise(reinterpret_cast<void *>(address - prefix), bytes + prefix,
                selected ? MADV_WILLNEED : MADV_RANDOM) == 0;
#else
        (void) ptr;
        (void) bytes;
        (void) selected;
        return false;
#endif
    }

    ~MoeTransferPool() {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            stop_ = true;
        }
        for (auto &worker : ready_) worker.notify_one();
        for (auto &thread : threads_) thread.join();
    }

    // Called by the context owner, after the router readback fence and before
    // publishing the new slot map. Completion includes every participating CPU.
    void submit(const Segment *segments, std::size_t count) {
        if (!count) return;
        if (count < 2 || !workers()) {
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
        wake(std::min<size_t>(count - 1, workers()));
        drain(lock);
        done_.wait(lock, [this] { return pending_ == 0; });
        jobs_ = nullptr;
    }

private:
    // The complete largest Q2_K lookup (256 experts * 3 projections).
    // Only descriptors are copied. Source and destination data remain pinned
    // by the current layer. A joined queue contains no live descriptors.
    struct Queue {
        struct Run { std::size_t start, stride; };
        std::array<Segment, 3 * 256> jobs;
        std::array<Run, 3 * 256> runs;
    };

    bool enqueue(const Segment *jobs, std::size_t count, bool grouped, std::size_t track = 0,
                 bool gate_first = false) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (tracked_ || (track && count_) || count > queue_->jobs.size() - count_) return false;
        tracked_ = track;
        gate_first_ = gate_first;
        std::copy_n(jobs, count, queue_->jobs.data() + count_);
        const auto n = grouped ? count / 3 : count;
        for (std::size_t i = 0; i < n; ++i) {
            // For a split consumer, alternate gate/up by slot, then down.
            // Otherwise keep the original whole-expert completion order.
            const std::size_t width = gate_first ? 2 : 3;
            const auto offset = !grouped && i < width * track ? (i % width) * track + i / width : i;
            queue_->runs[end_++] = {count_ + offset, grouped ? n : 0};
        }
        count_ += count;
        wake(std::min<size_t>(end_ - next_, workers()));
        return true;
    }

    void join_batch() {
        std::unique_lock<std::mutex> lock(mutex_);
        drain(lock);
        done_.wait(lock, [this] { return pending_ == 0; });
        std::fill_n(queue_->jobs.data(), count_, Segment{});
        queued_ = false;
    }

    static void hint(const Segment &s) {
        if (s.pack && !s.source) advise(s.src, s.bytes, true);
    }
    static void replace(const Segment &s) {
        Segment job = s;
        if (s.retain) job.dst = s.retain;
        if (!job.source || !job.source->read(job.key, job)) {
            if (job.pack) job.pack(job.layout, job.dst, job.src, job.bytes);
            else std::memcpy(job.dst, job.src, job.bytes);
        }
        if (s.retain) std::memcpy(s.dst, s.retain, s.bytes);
    }
    static void copy(const Segment &s) {
        if (s.evict) std::memcpy(s.evict, s.dst, s.bytes);
        replace(s);
    }
    static void copy_expert(const Segment *first, std::size_t stride) {
        Segment parts[3] = {first[0], first[stride], first[2 * stride]};
        for (const auto &part : parts) {
            if (part.evict) std::memcpy(part.evict, part.dst, part.bytes);
        }
        if (parts[0].source && parts[0].source == parts[1].source && parts[0].source == parts[2].source) {
            for (auto &part : parts) if (part.retain) part.dst = part.retain;
            if (parts[0].source->read_expert(parts)) {
                for (unsigned i = 0; i < 3; ++i) {
                    if (parts[i].retain) std::memcpy(first[i * stride].dst, parts[i].retain, parts[i].bytes);
                }
                return;
            }
        }
        // A short vector read may already have changed the bank. The old
        // bytes were saved above and must never be copied out a second time.
        for (unsigned i = 0; i < 3; ++i) replace(first[i * stride]);
    }
    uint32_t all_slots() const { return (uint32_t(1) << tracked_) - 1; }
    bool gate_up_done() const { return (completed_[0] & completed_[1]) == all_slots(); }

    void drain(std::unique_lock<std::mutex> &lock, bool gate_only = false) {
        // Only wait for participants that actually claimed work. A late
        // wakeup sees the current range under the lock and never a stale job.
        ++pending_;
        while (next_ < end_ && (!gate_only || next_ < 2 * tracked_)) {
            if (queued_) {
                // Hints take priority as projections arrive. An append only
                // writes unused positions in the fixed array, never a run
                // already held by a worker outside the lock.
                const bool prefetch = next_hint_ < count_;
                const auto run = prefetch ? Queue::Run{next_hint_++, 0} : queue_->runs[next_++];
                const auto *part = queue_->jobs.data() + run.start;
                lock.unlock();
                if (prefetch) hint(*part);
                else if (run.stride) copy_expert(part, run.stride);
                else copy(*part);
                lock.lock();
                if (tracked_ && !prefetch) {
                    const auto bit = uint32_t(1) << (run.start % tracked_);
                    if (run.stride) {
                        for (auto &mask : completed_) mask |= bit;
                    } else {
                        const auto projection = run.start / tracked_;
                        completed_[projection] |= bit;
                        // Wake the sole owner while down readers are still
                        // running. The final join also waits for live hints.
                        if (gate_first_ && projection < 2 && gate_up_done()) done_.notify_one();
                    }
                }
                continue;
            }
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
    void wake(size_t count) {
        wake_signals_ += count;
        for (size_t i = 0; i < count; ++i) ready_[i].notify_one();
    }
    void worker(size_t index) {
        std::unique_lock<std::mutex> lock(mutex_);
        for (;;) {
            ready_[index].wait(lock, [this, index] {
                return stop_ || (index < allowance_ && next_ < end_);
            });
            if (stop_) return;
            drain(lock);
        }
    }

    std::mutex mutex_;
    std::array<std::condition_variable, 5> ready_;
    unsigned allowance_ = 5;
    uint64_t wake_signals_ = 0;
    std::condition_variable done_;
    std::unique_ptr<Queue> queue_;
    bool queued_ = false;
    std::size_t tracked_ = 0;
    bool gate_first_ = false;
    std::array<uint32_t, 3> completed_{};
    std::size_t next_hint_ = 0;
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
