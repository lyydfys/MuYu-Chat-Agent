#pragma once

#include "moe_tile_layout.hpp"
#include "moe_transfer_pool.hpp"
#include <algorithm>
#include <cstdint>

namespace mca::llama {

// One owner per context. The router fixes all slot assignments before entry.
// Only the copy order changes. The original mmap and the final DSP banks are
// the two payload buffers. No file or intermediate packed-weight allocation.
class T3Prompt final : private MoeTransferPool::PackedSource {
    using Pool = MoeTransferPool;
    using Segment = Pool::Segment;
    using Layout = MoeTileLayout;
    static constexpr size_t capacity = Layout::experts * Layout::parts;
    static constexpr size_t lead = 32;
    static constexpr size_t span = 4;

    // Valid only inside the synchronous submit below. No mutation by workers.
    const Segment *jobs_ = nullptr;
    size_t size_ = 0;
    size_t stride_ = Layout::stride;

    // Merge adjacent selected pieces only. Avoid advising gaps in a sparse
    // route. Each range covers at most four expert projections.
    void hint(size_t i) const noexcept {
        if (i>=size_ || i%span) return;
        const auto end=std::min(i+span,size_);
        while (i<end) {
            const auto &first=jobs_[i++];
            size_t n=first.bytes;
            const auto base=reinterpret_cast<uintptr_t>(first.src);
            while (i<end && jobs_[i].layout==first.layout &&
                   base<=UINTPTR_MAX-n && reinterpret_cast<uintptr_t>(jobs_[i].src)==base+n) {
                n+=jobs_[i++].bytes;
            }
            Pool::advise(first.src,n,true);
        }
    }

    bool read(size_t index,const Segment &job) noexcept override {
        hint(index+lead);
        job.pack(job.layout,job.dst,job.src,job.bytes);
        return true;
    }

public:
    uint64_t batches=0, pieces=0, bytes=0, fallback=0;

    void set_stride(size_t stride) { stride_ = stride; }

    // Called only before the first verification graph. A rejected batch
    // leaves the caller's plan intact and performs no hints or bank writes.
    bool submit(Pool &pool,Segment *items,size_t n) {
        if (!items || !n || n>capacity || n%Layout::parts || !pool.workers()) return false;
        for (size_t i=0;i<n;++i) {
            const auto &s=items[i];
            if (!s.src || !s.dst || !s.layout || !s.pack || s.source || s.key ||
                s.retain || s.evict || s.bytes!=stride_) return false;
        }
        std::sort(items,items+n,[](const Segment &a,const Segment &b) {
            return reinterpret_cast<uintptr_t>(a.src)<reinterpret_cast<uintptr_t>(b.src);
        });
        for (size_t i=0;i<n;++i) {
            items[i].source=this;
            items[i].key=i;
        }
        jobs_=items;
        size_=n;
        for (size_t i=0;i<std::min(n,lead);i+=span) hint(i);
        pool.submit(items,n);
        jobs_=nullptr;
        size_=0;
        for (size_t i=0;i<n;++i) {
            items[i].source=nullptr;
            items[i].key=0;
        }
        ++batches;
        pieces+=n;
        bytes+=n*stride_;
        return true;
    }
};

} // namespace mca::llama
