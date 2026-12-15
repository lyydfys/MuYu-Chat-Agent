#pragma once

#include "moe_tile_layout.hpp"
#include "moe_transfer_pool.hpp"
#include "hash/xxhash/xxhash.h"

#include <atomic>
#include <cerrno>
#include <fcntl.h>
#include <memory>
#include <new>
#include <sys/stat.h>
#include <unistd.h>

namespace mca::llama {

// The sidecar is an optional read cache. It never supplies an offset, a tensor
// size, or a trusted digest. On first use of a part, compare it byte-for-byte
// with the actual model repacked by this backend. Subsequent reads use a local
// fingerprint and a stable open file identity. A short or changed read always
// falls back to packing the original data before the slot is published.
class MoeTileReader final : public MoeTransferPool::PackedSource {
public:
    using Layout = MoeTileLayout;
    struct Entry {
        XXH128_hash_t fingerprint{};
        bool checked = false;
        bool bad = false;
    };

    MoeTileReader() = default;
    MoeTileReader(const MoeTileReader &) = delete;
    MoeTileReader &operator=(const MoeTileReader &) = delete;
    ~MoeTileReader() { if (fd_ >= 0) close(fd_); }

    bool open_for(const std::string &model) {
        if (fd_ >= 0 || model.empty() || model[0] != '/' || model.find('\0') != std::string::npos)
            return false;
        const auto path = model + ".mca-hvxtiles";
        const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (fd < 0) return false;
        struct stat st{};
        Layout::Header header;
        if (!fstat(fd, &st) && S_ISREG(st.st_mode) && st.st_size > 0 &&
                read_all(fd, 0, header.data(), header.size())) {
            layout_ = Layout::parse(header, uint64_t(st.st_size));
        }
        if (!layout_.valid()) {
            close(fd);
            return false;
        }
        std::unique_ptr<Entry[]> entries(new (std::nothrow) Entry[layout_.count * Layout::experts * Layout::parts]);
        if (!entries) {
            layout_ = {};
            close(fd);
            return false;
        }
        fd_ = fd;
        entries_ = std::move(entries);
        identity_ = st;
        return true;
    }

    bool covers(uint32_t layer) const { return fd_ >= 0 && !changed_ && layout_.covers(layer); }
    uint32_t layers() const { return changed_ ? 0 : layout_.count; }
    uint64_t bytes() const { return bytes_.load(std::memory_order_relaxed); }
    uint64_t faults() const { return faults_.load(std::memory_order_relaxed); }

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
                job.bytes != Layout::stride || !job.pack) return false;
        const auto offset = layout_.offset(layer, expert, part);
        const auto index = (offset - Layout::header_bytes) / Layout::stride;
        if (entries_[index].bad) return false;
        job.key = index;
        job.source = this;
        return true;
    }

    // Return true only when the destination contains a verified packed part.
    // On false the pool invokes the exact original packing operation.
    bool read(size_t index, const MoeTransferPool::Segment &job) noexcept override {
        if (changed_ || index >= layout_.count * Layout::experts * Layout::parts) return false;
        auto &e = entries_[index];
        if (job.bytes != Layout::stride || !job.pack || e.bad) return false;
        const auto offset = Layout::header_bytes + uint64_t(index) * Layout::stride;
        if (read_all(fd_, offset, job.dst, job.bytes)) {
            const auto fingerprint = XXH3_128bits(job.dst, job.bytes);
            if (!e.checked) {
                std::unique_ptr<uint8_t[]> reference(new (std::nothrow) uint8_t[job.bytes]);
                if (!reference) return false;
                job.pack(job.layout, reference.get(), job.src, job.bytes);
                if (!std::memcmp(reference.get(), job.dst, job.bytes)) {
                    e.fingerprint = fingerprint;
                    e.checked = true;
                }
            }
            if (e.checked && XXH128_isEqual(e.fingerprint, fingerprint)) {
                bytes_.fetch_add(job.bytes, std::memory_order_relaxed);
                return true;
            }
        }
        e.bad = true;
        ++faults_;
        return false;
    }

private:
    static bool read_all(int fd, uint64_t start, void *dest, size_t count) {
        auto *p = static_cast<uint8_t *>(dest);
        while (count) {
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
    Layout layout_;
    struct stat identity_{};
    bool changed_ = false;
    std::unique_ptr<Entry[]> entries_;
    std::atomic<uint64_t> bytes_{0}, faults_{0};
};

} // namespace mca::llama
