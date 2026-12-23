#pragma once

#include "moe_tile_reader.hpp"

#include <atomic>
#include <condition_variable>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <thread>
#include <utility>

namespace mca::llama {

// One optional, context-owned lookahead slot. The reader owner queues after
// the previous demand ticket has joined. Only the speculative worker writes
// the buffer. It never sees any model memory, mutable directory or DSP slot.
// At the next router callback either lend the complete verified triplet or
// discard it. A late speculative read never delays the demand transfer.
class MoeTilePrefetch final : public MoeTransferPool::PackedSource {
    using L = MoeTileLayout;
    using Record = MoeTileReader::PrefetchRecord;
    using Segment = MoeTransferPool::Segment;
    static constexpr unsigned all = (1u << L::parts) - 1;
    static_assert(MoeTileIndex::expert_bytes <= (1u << 20));
    enum class Phase { idle, pending, discard, ready };
    struct Worker {
        std::mutex mutex;
        std::condition_variable wake;
        std::thread thread;
        bool stop = false;
        std::atomic<Phase> phase{Phase::idle};
        Record record{};
        int fd = -1;
        void *buffer = nullptr;
        ~Worker() {
            if (fd >= 0) close(fd);
            std::free(buffer);
        }
    };
    static ssize_t normal_read(int fd, void *dst, size_t n, off_t offset) noexcept {
        return ::pread(fd, dst, n, offset);
    }
public:
    struct Stats {
        uint64_t queued, hits, stale, failed, dropped, completed;
    };
    using Read = ssize_t (*)(int, void *, size_t, off_t) noexcept;
    explicit MoeTilePrefetch(Read read = normal_read) noexcept : read_fn_(read) {}
    MoeTilePrefetch(const MoeTilePrefetch &) = delete;
    MoeTilePrefetch &operator=(const MoeTilePrefetch &) = delete;

    // Declare before the transfer pool and ticket so no borrower survives
    // teardown. Only context destruction waits for an outstanding read.
    ~MoeTilePrefetch() override {
        if (!worker_) return;
        {
            std::lock_guard<std::mutex> lock(worker_->mutex);
            worker_->stop = true;
            worker_->phase = Phase::discard;
        }
        worker_->wake.notify_one();
        worker_->thread.join();
    }

    Stats stats() const noexcept {
        return {queued_.load(), hits_.load(), stale_.load(), failed_.load(),
                dropped_.load(), completed_.load()};
    }

    // Owner only. A rejection lets the caller use the existing kernel hint.
    // No work queue builds up behind an I/O stall or a borrowed buffer.
    bool enqueue(const MoeTileReader &reader, uint32_t layer, uint32_t expert) {
        if (loan_ || disabled_ || !reader.indexed_ready(layer, expert)) {
            ++dropped_;
            return false;
        }
        if (!worker_ && !start()) {
            disabled_ = true;
            ++failed_;
            return false;
        }
        auto &w = *worker_;
        {
            std::lock_guard<std::mutex> lock(w.mutex);
            if (w.phase != Phase::idle) {
                ++dropped_;
                return false;
            }
            w.fd = reader.detach_prefetch(layer, expert, w.record);
            if (w.fd < 0) {
                ++failed_;
                return false;
            }
            w.phase = Phase::pending;
            ++queued_;
        }
        w.wake.notify_one();
        return true;
    }

    // Owner only, once per layer after drain(), before the next enqueue.
    // A loan pins this slot through the entire following demand ticket.
    bool begin(MoeTileReader &reader, uint32_t layer) {
        if (!take()) return false;
        const auto &record = worker_->record;
        if (record.layer != layer || !reader.accepts_prefetch(record)) {
            ++stale_;
            return false;
        }
        loan_ = &record;
        // Even a repeat of the same layer and expert gets a new key.
        generation_ = generation_ <= SIZE_MAX - 2 * L::parts ? generation_ + L::parts : 0;
        return true;
    }

    // Owner only after demand drain, including cancellation/pressure reset.
    void cancel() {
        if (take()) ++stale_;
    }

    // Keep the original GGUF pointer and pack function intact. The existing
    // pool handles eviction, retention, publication and any fallback.
    bool assign(Segment &job, uint32_t layer, uint32_t expert, uint32_t part) noexcept {
        if (!loan_ || loan_->layer != layer || loan_->expert != expert || job.source ||
                !matches(job, part)) return false;
        job.key = key(part);
        job.source = this;
        return true;
    }

    bool read(size_t index, const Segment &job) noexcept override {
        const unsigned part = unsigned(index % L::parts);
        if (!loan_ || job.source != this || job.key != index || index != key(part) ||
                !matches(job, part)) return false;
        copy(job, part);
        return true;
    }

    bool read_expert(const Segment *jobs) noexcept override {
        if (!loan_ || !jobs) return false;
        for (unsigned p = 0; p < L::parts; ++p) {
            if (jobs[p].source != this || jobs[p].key != key(p) || !matches(jobs[p], p)) return false;
        }
        for (unsigned p = 0; p < L::parts; ++p) copy(jobs[p], p);
        return true;
    }

private:
    bool start() noexcept {
        if (!read_fn_) return false;
        try {
            auto w = std::make_unique<Worker>();
            if (posix_memalign(&w->buffer, MoeTileIndex::alignment, MoeTileIndex::expert_bytes)) return false;
            w->thread = std::thread([this, state = w.get()] { run(*state); });
            worker_ = std::move(w);
            return true;
        } catch (...) {
            // The optional buffer and thread are not required for demand IO.
            return false;
        }
    }

    // Consume the previous generation. If the read is still in progress
    // its worker retains sole ownership until it acknowledges discard.
    bool take() {
        if (!worker_) return false;
        if (loan_) {
            loan_ = nullptr;
            if (copied_.exchange(0) != all) ++stale_;
        }
        auto &w = *worker_;
        std::lock_guard<std::mutex> lock(w.mutex);
        if (w.phase == Phase::pending) {
            w.phase = Phase::discard;
            ++stale_;
        }
        if (w.phase != Phase::ready) return false;
        w.phase = Phase::idle;
        return true;
    }

    bool load(const Worker &w, int fd) const noexcept {
        auto *bytes = static_cast<uint8_t *>(w.buffer);
        size_t pos = 0;
        while (pos < MoeTileIndex::expert_bytes) {
            if (w.phase.load(std::memory_order_relaxed) == Phase::discard) return false;
            const size_t left = MoeTileIndex::expert_bytes - pos;
            const auto got = read_fn_(fd, bytes + pos, left, off_t(w.record.offset + pos));
            if (got < 0 && errno == EINTR) continue;
            if (got <= 0 || size_t(got) > left) return false;
            pos += size_t(got);
        }
        for (unsigned p = 0; p < L::parts; ++p) {
            if (w.phase.load(std::memory_order_relaxed) == Phase::discard) return false;
            const auto hash = XXH3_128bits(bytes + p * L::stride, L::stride);
            if (!XXH128_isEqual(hash, w.record.hashes[p])) return false;
        }
        return true;
    }

    void run(Worker &w) {
        std::unique_lock<std::mutex> lock(w.mutex);
        for (;;) {
            w.wake.wait(lock, [&] {
                return w.stop || w.phase == Phase::pending || w.phase == Phase::discard;
            });
            if (w.stop) return;
            const bool wanted = w.phase == Phase::pending;
            const int fd = std::exchange(w.fd, -1);
            lock.unlock();
            const bool ok = wanted && load(w, fd);
            close(fd);
            lock.lock();
            if (w.phase == Phase::discard) {
                w.phase = Phase::idle;
            } else if (ok) {
                w.phase = Phase::ready;
                ++completed_;
            } else {
                w.phase = Phase::idle;
                ++failed_;
            }
        }
    }

    size_t key(unsigned part) const noexcept {
        return generation_ + part;
    }
    bool matches(const Segment &job, unsigned part) const noexcept {
        return part < L::parts && job.bytes == L::stride && job.pack && job.dst && job.src &&
                reinterpret_cast<uintptr_t>(job.src) == loan_->sources[part];
    }
    void copy(const Segment &job, unsigned part) noexcept {
        const auto *bytes = static_cast<const uint8_t *>(worker_->buffer);
        std::memcpy(job.dst, bytes + part * L::stride, L::stride);
        const unsigned bit = 1u << part;
        const auto previous = copied_.fetch_or(bit, std::memory_order_relaxed);
        if (previous != all && (previous | bit) == all) ++hits_;
    }

    Read read_fn_;
    std::unique_ptr<Worker> worker_;
    const Record *loan_ = nullptr;
    size_t generation_ = 0;
    bool disabled_ = false;
    std::atomic<unsigned> copied_{0};
    std::atomic<uint64_t> queued_{0}, hits_{0}, stale_{0}, failed_{0}, dropped_{0}, completed_{0};
};

} // namespace mca::llama
