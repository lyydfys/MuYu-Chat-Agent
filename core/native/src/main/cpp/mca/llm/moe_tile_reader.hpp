#pragma once

#include "moe_tile_layout.hpp"
#include "moe_tile_direct.hpp"
#include "moe_tile_index.hpp"
#include "moe_transfer_pool.hpp"
#include "hash/xxhash/xxhash.h"

#include <atomic>
#include <cerrno>
#include <fcntl.h>
#include <memory>
#include <new>
#include <sys/stat.h>
#include <sys/uio.h>
#include <unistd.h>

namespace mca::llama {

// The sidecar is an optional read cache. V1 checks the first read against a
// freshly repacked reference. V2 obtains the same local fingerprint from a
// normal model upload and skips sidecar IO entirely on cold projections.
// A short or changed read falls back to packing the original data before
// publication. Neither version trusts a fingerprint supplied by the file.
class MoeTileReader final : public MoeTransferPool::PackedSource {
public:
    using Layout = MoeTileLayout;
    struct Entry {
        XXH128_hash_t fingerprint{};
        const void *source = nullptr;
        bool checked = false;
        bool bad = false;
    };

    MoeTileReader() = default;
    MoeTileReader(const MoeTileReader &) = delete;
    MoeTileReader &operator=(const MoeTileReader &) = delete;
    ~MoeTileReader() { if (fd_ >= 0) close(fd_); }

    bool open_for(const std::string &model, bool direct = false) {
        if (fd_ >= 0 || model.empty() || model[0] != '/' || model.find('\0') != std::string::npos)
            return false;
        const auto path = model + ".mca-hvxtiles";
        const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (fd < 0) return false;
        struct stat st{};
        Layout::Header header{};
        MoeTileIndex index;
        Layout range;
        if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size <= 0) {
            close(fd);
            return false;
        }
        moe_tile_regular_reads(fd);
        if (read_all(fd, 0, header.data(), header.size())) {
            if (MoeTileIndex::matches(header)) {
                if (index.load(uint64_t(st.st_size), [fd](uint64_t pos, void *ptr, size_t n) {
                        return read_all(fd, pos, ptr, n);
                    })) range = index.range();
            } else {
                range = Layout::parse(header, uint64_t(st.st_size));
            }
        }
        if (!range.valid()) {
            close(fd);
            return false;
        }
        std::unique_ptr<Entry[]> entries(new (std::nothrow) Entry[range.count * Layout::experts * Layout::parts]);
        if (!entries) {
            close(fd);
            return false;
        }
        fd_ = fd;
        layout_ = range;
        index_ = std::move(index);
        entries_ = std::move(entries);
        identity_ = st;
        if (direct) direct_.open_same(path, identity_);
#if defined(__linux__) && defined(POSIX_FADV_RANDOM)
        if (indexed()) (void) posix_fadvise(fd_, 0, 0, POSIX_FADV_RANDOM);
#endif
        return true;
    }

    bool covers(uint32_t layer) const { return fd_ >= 0 && !changed_ && layout_.covers(layer); }
    uint32_t layers() const { return changed_ ? 0 : layout_.count; }
    uint64_t bytes() const { return bytes_.load(std::memory_order_relaxed); }
    uint64_t faults() const { return faults_.load(std::memory_order_relaxed); }
    uint64_t reads() const { return reads_.load(std::memory_order_relaxed); }
    uint64_t grouped() const { return grouped_.load(std::memory_order_relaxed); }
    uint64_t continuations() const { return continuations_.load(std::memory_order_relaxed); }
    bool indexed() const { return !changed_ && index_.per_layer() != 0; }
    uint64_t primed() const { return primed_.load(std::memory_order_relaxed); }
    uint64_t hints() const { return hints_.load(std::memory_order_relaxed); }
    uint64_t hint_failures() const { return hint_failures_.load(std::memory_order_relaxed); }
    const MoeTileDirect &direct() const { return direct_; }

    // Query from the owning context after the previous batch has drained.
    bool indexed_covered(uint32_t layer, uint32_t expert) const noexcept {
        if (!indexed() || !covers(layer) || expert >= Layout::experts) return false;
        const auto i = key(layer, expert, 0);
        if (!index_.offset(i)) return false;
        for (unsigned p = 0; p < Layout::parts; ++p) {
            if (!entries_[i + p].bad) return true;
        }
        return false;
    }

    bool indexed_ready(uint32_t layer, uint32_t expert) const noexcept {
        if (!indexed() || !covers(layer) || expert >= Layout::experts) return false;
        const auto i = key(layer, expert, 0);
        for (unsigned p = 0; p < Layout::parts; ++p) {
            if (!entries_[i + p].checked || entries_[i + p].bad) return false;
        }
        return index_.offset(i) != 0;
    }

    // Owner only, between joined demand batches. A speculative read must
    // never keep a pointer to this reader, the mapping or a mutable Entry.
    // Address tokens are only compared with the next batch's original src.
    struct PrefetchRecord {
        uint32_t layer = 0, expert = 0;
        uint64_t offset = 0;
        dev_t device = 0;
        ino_t inode = 0;
        std::array<uintptr_t, Layout::parts> sources{};
        std::array<XXH128_hash_t, Layout::parts> hashes{};
    };

    // The caller owns the duplicated descriptor on success. pread leaves
    // the shared open-file offset alone, including on concurrent demand IO.
    int detach_prefetch(uint32_t layer, uint32_t expert, PrefetchRecord &record) const noexcept {
        if (!indexed_ready(layer, expert)) return -1;
        const auto first = key(layer, expert, 0);
        record.layer = layer;
        record.expert = expert;
        record.offset = index_.offset(first);
        record.device = identity_.st_dev;
        record.inode = identity_.st_ino;
        for (unsigned p = 0; p < Layout::parts; ++p) {
            record.sources[p] = reinterpret_cast<uintptr_t>(entries_[first + p].source);
            record.hashes[p] = entries_[first + p].fingerprint;
        }
        return fcntl(fd_, F_DUPFD_CLOEXEC, 0);
    }

    // Recheck the current file generation and local trust before lending
    // the buffer. A demand read may have invalidated a projection meanwhile.
    bool accepts_prefetch(const PrefetchRecord &record) noexcept {
        if (record.device != identity_.st_dev || record.inode != identity_.st_ino ||
                !indexed_ready(record.layer, record.expert) || !begin(record.layer)) return false;
        const auto first = key(record.layer, record.expert, 0);
        if (index_.offset(first) != record.offset) return false;
        for (unsigned p = 0; p < Layout::parts; ++p) {
            const auto &e = entries_[first + p];
            if (reinterpret_cast<uintptr_t>(e.source) != record.sources[p] ||
                    !XXH128_isEqual(e.fingerprint, record.hashes[p])) return false;
        }
        return true;
    }

    // Owner only, after a successful synchronous GGUF pack. Never call this
    // on a pending device write, an untrusted file buffer or a raw tensor.
    bool prime(uint32_t layer, uint32_t expert, uint32_t part, const void *source,
               const void *packed, size_t bytes) noexcept {
        if (!indexed() || !covers(layer) || expert >= Layout::experts || part >= Layout::parts ||
                !source || !packed || source == packed || bytes != Layout::stride) return false;
        const auto i = key(layer, expert, part);
        if (!index_.offset(i)) return false;
        return remember(i, source, packed);
    }

    // Called by the owner between submissions. This is a bounded, advisory
    // kernel read-ahead request. It does not create or publish cache slots.
    bool hint(uint32_t layer, uint32_t expert) noexcept {
#if defined(__linux__) && defined(POSIX_FADV_WILLNEED)
        if (!indexed_ready(layer, expert) ||
                (direct_.opened() && !direct_.failures())) return false;
        const auto offset = index_.offset(key(layer, expert, 0));
        if (posix_fadvise(fd_, off_t(offset), MoeTileIndex::expert_bytes, POSIX_FADV_WILLNEED)) {
            ++hint_failures_;
            return false;
        }
        ++hints_;
        return true;
#else
        (void) layer;
        (void) expert;
        return false;
#endif
    }

    // Called on the context owner before dispatching a lookup. No worker
    // retains an entry between submissions. The router deduplicates IDs.
    bool begin(uint32_t layer) {
        if (!covers(layer)) return false;
        struct stat st{};
        if (fstat(fd_, &st) || st.st_size != identity_.st_size ||
                st.st_mtim.tv_sec != identity_.st_mtim.tv_sec || st.st_mtim.tv_nsec != identity_.st_mtim.tv_nsec ||
                st.st_ctim.tv_sec != identity_.st_ctim.tv_sec || st.st_ctim.tv_nsec != identity_.st_ctim.tv_nsec) {
            changed_ = true;
            ++faults_;
            return false;
        }
        return true;
    }

    bool assign(MoeTransferPool::Segment &job, uint32_t layer, uint32_t expert, uint32_t part) {
        if (!covers(layer) || expert >= Layout::experts || part >= Layout::parts ||
                !job.src || !job.dst || job.bytes != Layout::stride || !job.pack) return false;
        const auto index = key(layer, expert, part);
        const auto &e = entries_[index];
        if (!position(index) || e.bad || (e.checked && e.source != job.src)) return false;
        job.key = index;
        job.source = this;
        return true;
    }

    // Return true only when the destination contains a verified packed part.
    // On false the pool invokes the exact original packing operation.
    bool read(size_t index, const MoeTransferPool::Segment &job) noexcept override {
        if (changed_ || index >= layout_.count * Layout::experts * Layout::parts) return false;
        auto &e = entries_[index];
        if (job.bytes != Layout::stride || !job.src || !job.dst || !job.pack || e.bad ||
                job.source != this || job.key != index || (e.checked && e.source != job.src)) return false;
        const auto offset = position(index);
        if (!offset) return false;
        if (indexed() && !e.checked) {
            job.pack(job.layout, job.dst, job.src, job.bytes);
            // Even a mismatched package leaves a valid packed destination.
            (void) remember(index, job.src, job.dst);
            return true;
        }
        bool verified = false;
        if (direct_.read(offset, 1, [&](const uint8_t *src) {
                verified = verify(e, job, src);
            })) {
            ++reads_;
            return verified;
        }
        if (read_all(fd_, offset, job.dst, job.bytes, &reads_)) return verify(e, job);
        e.bad = true;
        ++faults_;
        return false;
    }

    // The pool passes disjoint, final destinations (including retained host
    // slots). No 1 MiB scratch copy. A missing projection or an unsupported
    // scatter read falls back to the three normal, independently checked reads.
    bool read_expert(const MoeTransferPool::Segment *jobs) noexcept override {
        if (changed_ || !jobs || !entries_) return false;
        const size_t index = jobs[0].key;
        if (index % Layout::parts || index >= layout_.count * Layout::experts * Layout::parts)
            return false;
        iovec vectors[Layout::parts];
        for (unsigned p = 0; p < Layout::parts; ++p) {
            const auto &job = jobs[p];
            const auto &e = entries_[index + p];
            if (job.source != this || job.key != index + p || job.bytes != Layout::stride ||
                    !job.dst || !job.src || !job.pack || e.bad || (indexed() && !e.checked) ||
                    (e.checked && e.source != job.src)) return false;
            vectors[p] = {job.dst, job.bytes};
        }
        const auto offset = position(index);
        if (!offset) return false;
        if (direct_.read(offset, Layout::parts, [&](const uint8_t *src) {
                for (unsigned p = 0; p < Layout::parts; ++p) {
                    const auto &job = jobs[p];
                    if (!verify(entries_[index + p], job, src + p * Layout::stride))
                        job.pack(job.layout, job.dst, job.src, job.bytes);
                }
            })) {
            ++reads_;
            ++grouped_;
            return true;
        }
        if (!scatter(offset, vectors)) return false;
        grouped_.fetch_add(1, std::memory_order_relaxed);
        for (unsigned p = 0; p < Layout::parts; ++p) {
            const auto &job = jobs[p];
            if (!verify(entries_[index + p], job)) job.pack(job.layout, job.dst, job.src, job.bytes);
        }
        return true;
    }

private:
    size_t key(uint32_t layer, uint32_t expert, uint32_t part) const noexcept {
        return ((layer - layout_.first) * Layout::experts + expert) * Layout::parts + part;
    }
    uint64_t position(size_t i) const noexcept {
        return indexed() ? index_.offset(i) : Layout::header_bytes + uint64_t(i) * Layout::stride;
    }
    bool remember(size_t i, const void *source, const void *packed) noexcept {
        auto &e = entries_[i];
        if (e.bad) return false;
        if (e.checked) return e.source == source;
        const auto hash = XXH3_128bits(packed, Layout::stride);
        if (!index_.agrees(i, hash)) {
            e.bad = true;
            ++faults_;
            return false;
        }
        e.fingerprint = hash;
        e.source = source;
        e.checked = true;
        ++primed_;
        return true;
    }

    bool verify(Entry &e, const MoeTransferPool::Segment &job, const uint8_t *staged = nullptr) noexcept {
        const void *data = staged ? staged : job.dst;
        const auto fingerprint = XXH3_128bits(data, job.bytes);
        if (!e.checked) {
            std::unique_ptr<uint8_t[]> reference(new (std::nothrow) uint8_t[job.bytes]);
            if (!reference) return false;
            job.pack(job.layout, reference.get(), job.src, job.bytes);
            if (!std::memcmp(reference.get(), data, job.bytes)) {
                e.fingerprint = fingerprint;
                e.source = job.src;
                e.checked = true;
            }
        }
        if (e.checked && XXH128_isEqual(e.fingerprint, fingerprint)) {
            if (staged) std::memcpy(job.dst, staged, job.bytes);
            bytes_.fetch_add(job.bytes, std::memory_order_relaxed);
            return true;
        }
        e.bad = true;
        ++faults_;
        return false;
    }

    bool scatter(uint64_t offset, iovec *vectors) noexcept {
#if defined(__linux__) || (defined(__APPLE__) && __ENVIRONMENT_MAC_OS_X_VERSION_MIN_REQUIRED__ >= 110000)
        unsigned next = 0;
        while (next < Layout::parts) {
            reads_.fetch_add(1, std::memory_order_relaxed);
            const auto got = preadv(fd_, vectors + next, int(Layout::parts - next), off_t(offset));
            if (got < 0 && errno == EINTR) continue;
            if (got <= 0) return false;
            offset += got;
            size_t remaining = size_t(got);
            while (next < Layout::parts && remaining >= vectors[next].iov_len) {
                remaining -= vectors[next++].iov_len;
            }
            if (remaining) {
                if (next >= Layout::parts) return false;
                auto &v = vectors[next];
                v.iov_base = static_cast<uint8_t *>(v.iov_base) + remaining;
                v.iov_len -= remaining;
            }
            if (next < Layout::parts) ++continuations_;
        }
        return true;
#else
        (void) offset;
        (void) vectors;
        return false;
#endif
    }

    static bool read_all(int fd, uint64_t start, void *dest, size_t count,
                         std::atomic<uint64_t> *counter = nullptr) {
        auto *p = static_cast<uint8_t *>(dest);
        while (count) {
            if (counter) counter->fetch_add(1, std::memory_order_relaxed);
            const auto got = pread(fd, p, count, static_cast<off_t>(start));
            if (got < 0 && errno == EINTR) continue;
            if (got <= 0) return false;
            start += got;
            p += got;
            count -= got;
        }
        return true;
    }

    int fd_ = -1;
    MoeTileDirect direct_;
    Layout layout_;
    MoeTileIndex index_;
    struct stat identity_{};
    bool changed_ = false;
    std::unique_ptr<Entry[]> entries_;
    std::atomic<uint64_t> bytes_{0}, faults_{0};
    std::atomic<uint64_t> reads_{0}, grouped_{0}, continuations_{0};
    std::atomic<uint64_t> primed_{0}, hints_{0}, hint_failures_{0};
};

} // namespace mca::llama
