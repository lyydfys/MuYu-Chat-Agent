#pragma once

#include "moe_tile_layout.hpp"

#include <array>
#include <atomic>
#include <cerrno>
#include <cstdlib>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

namespace mca::llama {

// Always open with O_NONBLOCK so a substituted FIFO cannot stall the loader.
// Once fstat has proved the descriptor is a regular file, allow complete
// reads. Some mounted filesystems otherwise return only a fraction of each
// expert even when all bytes are available. Keep O_DIRECT and other flags.
inline void moe_tile_regular_reads(int fd) noexcept {
    const int flags = fcntl(fd, F_GETFL);
    if (flags >= 0 && (flags & O_NONBLOCK)) (void) fcntl(fd, F_SETFL, flags & ~O_NONBLOCK);
}

// Optional direct reads into ordinary addressable memory. Device slots may
// not be page aligned or pinnable. The owner closes both descriptors only
// after the transfer pool drains. No scratch address escapes consume().
class MoeTileDirect {
    using L = MoeTileLayout;
    static constexpr size_t size = L::parts * L::stride;
    static constexpr size_t align = 4096;
    static_assert(L::stride % align == 0 && L::header_bytes % align == 0);
    struct Buffer {
        std::atomic_flag busy = ATOMIC_FLAG_INIT;
        void *ptr = nullptr;
        ~Buffer() { std::free(ptr); }
    };
public:
    MoeTileDirect() = default;
    MoeTileDirect(const MoeTileDirect &) = delete;
    MoeTileDirect &operator=(const MoeTileDirect &) = delete;
    ~MoeTileDirect() { if (fd_ >= 0) close(fd_); }

    bool open_same(const std::string &path, const struct stat &original) noexcept {
#if defined(O_DIRECT) && defined(__linux__)
        if (fd_ >= 0) return false;
        const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK | O_DIRECT);
        if (fd < 0) return false;
        struct stat st{};
        if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_dev != original.st_dev ||
                st.st_ino != original.st_ino || st.st_size != original.st_size) {
            close(fd);
            return false;
        }
        moe_tile_regular_reads(fd);
        fd_ = fd;
        return true;
#else
        (void) path;
        (void) original;
        return false;
#endif
    }

    template <class Consume>
    bool read(uint64_t offset, unsigned parts, Consume consume) noexcept {
        if (fd_ < 0 || off_ || (parts != 1 && parts != L::parts) ||
                offset % align != 0 || offset > INT64_MAX - size) return false;
        for (auto &buffer : buffers_) {
            if (buffer.busy.test_and_set(std::memory_order_acquire)) continue;
            struct Lease {
                Buffer &b;
                ~Lease() { b.busy.clear(std::memory_order_release); }
            } lease{buffer};
            // V1 can start at a 4 KiB offset. V2 files and every projection
            // are also 16 KiB aligned, even on a host with 4 KiB pages.
            if (!buffer.ptr && posix_memalign(&buffer.ptr, 16384, size)) {
                off_ = true;
                ++failures_;
                return false;
            }
            const size_t bytes = parts * L::stride;
            ssize_t got;
            do {
                got = pread(fd_, buffer.ptr, bytes, static_cast<off_t>(offset));
            } while (got < 0 && errno == EINTR);
            if (got != static_cast<ssize_t>(bytes)) {
                // Short reads, unsupported alignments or pinning failures
                // retry the ordinary verified path from the original offset.
                off_ = true;
                ++failures_;
                return false;
            }
            ++calls_;
            parts_ += parts;
            consume(static_cast<const uint8_t *>(buffer.ptr));
            return true;
        }
        return false;
    }

    bool opened() const { return fd_ >= 0; }
    uint32_t calls() const { return calls_.load(); }
    uint32_t parts() const { return parts_.load(); }
    uint32_t failures() const { return failures_.load(); }

private:
    int fd_ = -1;
    std::array<Buffer, 6> buffers_{}; // At most five workers and their synchronous owner.
    std::atomic<bool> off_{false};
    std::atomic<uint32_t> calls_{0}, parts_{0}, failures_{0};
};
} // namespace mca::llama
