#pragma once
// Opt-in diagnostic build only. The instrumented test owns a private, empty
// output and a versioned request next to its temporary, layout-checked GGUF.
#include <array>
#include <cstdint>
#include <cstring>
#include <fcntl.h>
#include <memory>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

namespace mca::llama {
class Q4Lab {
    static constexpr size_t capacity = 8u << 20;
    int out_ = -1;
    std::unique_ptr<uint8_t[]> buf_;
    size_t used_ = 0;
    uint32_t dropped_ = 0;

    static bool owned(int fd, off_t length) {
        struct stat st{};
        return fd >= 0 && fstat(fd, &st) == 0 && S_ISREG(st.st_mode) &&
               st.st_uid == getuid() && st.st_nlink == 1 && st.st_size == length;
    }
    void append(const void *data, size_t n) {
        std::memcpy(buf_.get() + used_, data, n);
        used_ += n;
    }
    bool room(size_t bytes) {
        if (!buf_) return false;
        if (bytes <= capacity - used_) return true;
        ++dropped_;
        return false;
    }
    void words(uint32_t kind, uint32_t a, uint32_t b, uint32_t c, uint32_t d, uint32_t e) {
        const uint32_t values[] = {kind, a, b, c, d, e};
        append(values, sizeof(values));
    }

public:
    bool enabled() const { return out_ >= 0; }
    bool tracing() const { return bool(buf_); }
    unsigned limit() const { return limit_; }
    unsigned features() const { return features_; }
    unsigned hvx_mode() const { return hvx_; }
    unsigned expert_flags() const { return experts_; }
    // Q4L6 is an output marker only. A v5 request may fall back to the
    // standard cache, in which case it still produces a v5 trace.
    void fine_classes() {
        if (enabled() && version_ == 5 && hvx_ == 5 && (features_ & 32)) {
            version_ = 6;
            summary_[0] = 0x364d3451u;
        }
    }
    void mmid_stats(const uint32_t (&stats)[6]) {
        std::memcpy(summary_ + 12, stats, sizeof(stats));
    }
    void draft_stats(unsigned blocks, unsigned lazy, unsigned copies, unsigned copied, unsigned accepted) {
        summary_[18] = blocks;
        summary_[19] = lazy;
        summary_[20] = copies;
        summary_[21] = copied;
        summary_[22] = accepted;
    }
    bool profiling() const { return (features_ & 16) && version_ >= 3; }
    void direct_stats(bool opened, uint32_t calls, uint32_t parts, uint32_t failures) {
        summary_[24] = opened;
        summary_[25] = calls;
        summary_[26] = parts;
        summary_[27] = failures;
    }
    // Use identical layer bins with or without the optional eight-layer sidecar.
    void waited(bool tail, uint32_t us) {
        if (version_ < 4) return;
        const unsigned i = tail ? 30 : 28;
        summary_[i] += us;
        ++summary_[i + 1];
    }
    bool need_boundary() const { return profiling() && !summary_[23]; }
    uint64_t * profile(bool initial) { return times_ + (initial ? 0 : 256); }
    void captured_boundary() { summary_[23] = 1; }

    void expert_stats(unsigned flags, unsigned reads, unsigned grouped, unsigned jobs, unsigned wait_us) {
        summary_[3] = flags;
        summary_[4] = reads;
        summary_[5] = grouped;
        summary_[6] = jobs;
        summary_[7] = wait_us;
    }
    void split_stats(uint32_t dispatched, uint32_t overlapped, uint32_t joined, uint32_t wait_us) {
        summary_[8] = dispatched;
        summary_[9] = overlapped;
        summary_[10] = joined;
        summary_[11] = wait_us;
    }

    void configure(const std::string &model, uint32_t slots) {
        if (enabled() || model.empty() || model.front() != '/' ||
            model.find('\0') != std::string::npos) return;
        const auto prefix = model + ".q4lab";
        int in = open(prefix.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (in < 0) return;
        uint8_t flags[6]{};
        const bool extended = owned(in, 6);
        const ssize_t length = extended ? 6 : 2;
        bool valid = (extended || owned(in, 2)) && read(in, flags, length) == length &&
                     (!extended || (flags[2] == 2 && flags[3] <= 15 && flags[4] <= 2 && flags[5] <= 7) ||
                         (flags[2] == 3 && flags[3] <= 127 && flags[4] <= 4 && flags[5] <= 7) ||
                         (flags[2] == 4 && flags[4] <= 4 && flags[5] <= 31) ||
                         (flags[2] == 5 && flags[4] <= 5 && flags[5] <= 63)) &&
                     (flags[0] == 8 || flags[0] == 32) && flags[1] <= 1;
        close(in);
        if (!valid) return;
        int out = open((prefix + ".out").c_str(), O_WRONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (out < 0) return;
        if (!owned(out, 0)) { close(out); return; }
        if (flags[1]) {
            buf_.reset(new (std::nothrow) uint8_t[capacity]);
            if (!buf_) { close(out); return; }
        }
        out_ = out;
        version_ = extended ? flags[2] : 1;
        features_ = flags[3];
        hvx_ = flags[4];
        experts_ = flags[5];
        summary_[0] = 0x304d3451u + (uint32_t(version_) << 24);
        summary_[1] = features_;
        summary_[2] = hvx_;
        summary_[3] = experts_;
        limit_ = flags[0];
        slots_ = slots;
    }

    void plan(unsigned il, unsigned rows, bool bypass) {
        if (tracing() && il < 40 && rows <= 32 && room(24)) words(1, il, rows, bypass, 0, 0);
    }
    void route(unsigned il, unsigned rows, const int32_t *ids, unsigned hits, unsigned misses,
               uint64_t time_us) {
        if (!tracing() || !rows || rows > 32 || il >= 40) return;
        const size_t n = size_t(rows) * 8;
        if (!room(24 + n)) return;
        words(2, il, rows, hits, misses, uint32_t(time_us));
        for (size_t i = 0; i < n; ++i) buf_[used_++] = uint8_t(ids[i]);
    }
    void commit(unsigned base, unsigned width, unsigned accepted, unsigned output, bool rejection) {
        if (room(24)) words(3, base, width, accepted, output, rejection);
    }
    ~Q4Lab() {
        if (!enabled()) return;
        const uint32_t header[] = {0x304c3451u + (uint32_t(version_) << 24), limit_, slots_,
                                   uint32_t(used_), dropped_, uint32_t(tracing())};
        const size_t size = version_ >= 4 ? sizeof(summary_) :
                version_ == 3 ? 24 * sizeof(uint32_t) : version_ == 2 ? 16 * sizeof(uint32_t) : 0;
        // No file I/O in the measured interval. Partial files fail the size check.
        if (write(out_, header, sizeof(header)) == ssize_t(sizeof(header)) &&
            (!size || write(out_, summary_, size) == ssize_t(size)) &&
            (!profiling() || write(out_, times_, sizeof(times_)) == ssize_t(sizeof(times_)))) {
            size_t pos = 0;
            while (pos < used_) {
                const ssize_t n = write(out_, buf_.get() + pos, used_ - pos);
                if (n <= 0) break;
                pos += size_t(n);
            }
        }
        close(out_);
    }
private:
    unsigned limit_ = 8;
    uint32_t slots_ = 0;
    uint8_t version_ = 1;
    uint8_t features_ = 0;
    uint8_t hvx_ = 0;
    uint8_t experts_ = 0;
    uint32_t summary_[32]{};
    uint64_t times_[512]{};
};
} // namespace mca::llama
