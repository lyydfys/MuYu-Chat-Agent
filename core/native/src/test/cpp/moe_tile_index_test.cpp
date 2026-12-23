#include "../../main/cpp/mca/llm/moe_tile_reader.hpp"

#include <array>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <vector>

namespace {
using L = mca::llama::MoeTileLayout;
using Index = mca::llama::MoeTileIndex;
using Reader = mca::llama::MoeTileReader;
using Pool = mca::llama::MoeTransferPool;
using Bytes = std::vector<uint8_t>;
using Hashes = std::array<XXH128_hash_t, L::parts>;

void require(bool value, const char *message) {
    if (!value) throw std::runtime_error(message);
}

struct PackCount {
    mutable std::atomic<unsigned> calls{0};
    static void pack(const void *layout, void *dst, const void *src, size_t n) {
        ++static_cast<const PackCount *>(layout)->calls;
        const auto *in = static_cast<const uint8_t *>(src);
        auto *out = static_cast<uint8_t *>(dst);
        for (size_t i = 0; i < n; ++i) out[i] = in[i] ^ 0x5a;
    }
};

// Two non-contiguous logical IDs are deliberately stored in reverse order.
struct Fixture {
    static constexpr unsigned ids[] = {255, 3};
    static constexpr unsigned layer = 39;
    Index index;
    PackCount pack;
    int fd = -1;
    std::string dir, model, path;
    std::array<Bytes, 6> src, dst, ref;
    Fixture() {
        const char *base = std::getenv("TMPDIR");
        dir = std::string(base && *base ? base : "/tmp") + "/mca-index-XXXXXX";
        require(mkdtemp(dir.data()) != nullptr, "fixture directory");
        model = dir + "/fixture.gguf";
        path = model + ".mca-hvxtiles";
        fd = open(path.c_str(), O_CREAT | O_EXCL | O_RDWR | O_CLOEXEC, 0600);
        require(fd >= 0, "fixture create");
        require(index.create({layer, 1}, 2, 1ull << 34, {123}), "index create");
        for (unsigned i = 0; i < 2; ++i) {
            Hashes hashes{};
            for (unsigned p = 0; p < L::parts; ++p) {
                const auto n = p * 2 + i;
                src[n].assign(L::stride, uint8_t(n + 1));
                ref[n].assign(L::stride, uint8_t((n + 1) ^ 0x5a));
                dst[n].resize(L::stride);
                hashes[p] = XXH3_128bits(ref[n].data(), L::stride);
                write(index.payload() + (i * L::parts + p) * L::stride, ref[n].data(), L::stride);
            }
            require(index.record(layer, ids[i], i, hashes), "record");
        }
        require(index.complete(), "index complete");
        metadata();
    }
    ~Fixture() {
        if (fd >= 0) close(fd);
        unlink(path.c_str());
        unlink(model.c_str());
        rmdir(dir.c_str());
    }
    void write(uint64_t offset, const void *ptr, size_t bytes) {
        require(pwrite(fd, ptr, bytes, offset) == ssize_t(bytes), "fixture write");
    }
    void metadata() {
        write(0, index.header().data(), sizeof(Index::Header));
        write(Index::alignment, index.pages(), index.directory_bytes());
    }
    Pool::Segment job(unsigned n) {
        std::fill(dst[n].begin(), dst[n].end(), 0xa5);
        return {dst[n].data(), src[n].data(), L::stride, &pack, PackCount::pack};
    }
};

void layout_contract() {
    Index invalid, duplicate, full;
    require(!invalid.create({40, 1}, 1, 1ull << 34, {1}) &&
            !invalid.create({39, 2}, 1, 1ull << 34, {1}) &&
            !invalid.create({0, 1}, 257, 1ull << 34, {1}) &&
            !invalid.create({0, 1}, 0, 1ull << 34, {1}) &&
            !invalid.create({0, 1}, 1, 1, {1}) &&
            !invalid.create({0, 1}, 1, 1ull << 34, {}), "invalid layout");
    require(duplicate.create({0, 1}, 2, 1ull << 34, {1}) &&
            duplicate.record(0, 3, 0, {}) && !duplicate.complete() &&
            !duplicate.record(0, 3, 1, {}) && duplicate.record(0, 5, 0, {}) &&
            !duplicate.complete(), "reject repeated physical and logical IDs");
    require(full.create({0, 40}, 256, 1ull << 34, {1}), "full index");
    for (uint32_t layer = 0; layer < L::layers; ++layer) {
        for (uint32_t e = 0; e < L::experts; ++e) {
            require(full.record(layer, e, 255 - e, {}), "reverse index");
            const auto offset = full.offset((layer * L::experts + e) * 3);
            require(offset % 16384 == 0 && offset == full.payload() +
                    (layer * L::experts + 255 - e) * Index::expert_bytes, "aligned 64-bit offset");
        }
    }
    require(full.complete() && full.size() == 10569646080ull + 41 * 16384 &&
            !full.offset(40 * 256 * 3) && !full.offset(SIZE_MAX), "full range");
}

void metadata_contract() {
    Fixture f;
    const int flags = fcntl(f.fd, F_GETFL);
    require(flags >= 0 && !fcntl(f.fd, F_SETFL, flags | O_NONBLOCK), "nonblocking fixture");
    mca::llama::moe_tile_regular_reads(f.fd);
    require(fcntl(f.fd, F_GETFL) == flags, "reset only nonblocking after checking a regular file");
    Reader reader;
    const auto header = f.index.header();
    for (unsigned i : {7u, 8u, 9u, 12u, 16u, 24u, 40u, 44u, 48u, 72u, 76u,
                       80u, 84u, 88u, 96u, 104u, 112u, 144u, 176u, 208u, 16383u}) {
        auto corrupted = header;
        corrupted[i] ^= 0xff;
        f.write(0, corrupted.data(), corrupted.size());
        require(!reader.open_for(f.model), "changed header");
    }
    f.metadata();
    uint8_t value = 123;
    f.write(Index::alignment + 7, &value, 1);
    require(!reader.open_for(f.model), "changed directory");
    // A directory can carry internally consistent hashes and still be
    // invalid. Neither the ordinal nor an arbitrary offset may be trusted.
    for (unsigned pos : {0u, 4u, 8u, 15u}) {
        auto directory = *f.index.pages();
        auto h = header;
        directory[255][pos] ^= 3;
        const auto directory_hash = hash_sha256(&directory, sizeof(directory));
        std::copy(directory_hash.begin(), directory_hash.end(), h.begin() + 144);
        const auto header_hash = hash_sha256(h.data(), 176);
        std::copy(header_hash.begin(), header_hash.end(), h.begin() + 176);
        f.write(0, h.data(), h.size());
        f.write(Index::alignment, &directory, sizeof(directory));
        require(!reader.open_for(f.model), "reject noncanonical physical layout with consistent hashes");
    }
    f.metadata();
    require(!ftruncate(f.fd, f.index.size() + 1) && !reader.open_for(f.model), "trailing payload");
    require(!ftruncate(f.fd, f.index.size() - 1) && !reader.open_for(f.model), "short payload");
    require(!ftruncate(f.fd, Index::alignment - 1) && !reader.open_for(f.model), "interrupted header");
    require(!reader.indexed() && !reader.layers(), "no state after rejection");
}

void replaced_path() {
    Fixture f;
    Pool pool(0);
    Reader reader;
    require(reader.open_for(f.model) && reader.begin(39), "open before replacement");
    require(reader.prime(39, 255, 0, f.src[0].data(), f.ref[0].data(), L::stride), "prime original");
    auto job = f.job(0);
    require(reader.assign(job, 39, 255, 0), "bind original descriptor");
    require(rename(f.path.c_str(), f.model.c_str()) == 0, "move old path");
    const int other = open(f.path.c_str(), O_CREAT | O_EXCL | O_RDWR | O_CLOEXEC, 0600);
    require(other >= 0 && !ftruncate(other, f.index.size()), "replace pathname");
    close(other);
    pool.submit(&job, 1);
    require(f.dst[0] == f.ref[0] && !f.pack.calls && reader.bytes() == L::stride,
            "renaming a path cannot redirect an in-flight read");
}

void grouped(unsigned workers, bool direct, bool truncate) {
    Fixture f;
    Reader reader;
    Pool pool(workers);
    require(reader.open_for(f.model, direct) && reader.indexed() && reader.layers() == 1, "open index");
    require(reader.indexed_covered(39, 255) && !reader.indexed_covered(39, 1) &&
            !reader.indexed_covered(39, 256) && !reader.indexed_covered(40, 255) &&
            !reader.indexed_ready(39, 255) && !reader.indexed_ready(0, 0), "sparse coverage bounds");
    auto invalid = f.job(0);
    require(!reader.assign(invalid, 39, 1, 0) && !reader.assign(invalid, 38, 255, 0) &&
            !reader.hint(39, 255) && !reader.hint(39, 1), "missing or cold expert");
    require(!reader.prime(39, 1, 0, f.src[0].data(), f.ref[0].data(), L::stride) &&
            !reader.prime(39, 255, 0, nullptr, f.ref[0].data(), L::stride) &&
            !reader.prime(39, 255, 0, f.src[0].data(), f.ref[0].data(), L::stride - 1),
            "reject invalid priming inputs");
    for (unsigned p = 0; p < L::parts; ++p) {
        const auto n = p * 2;
        require(reader.prime(39, 255, p, f.src[n].data(), f.ref[n].data(), L::stride), "prefill prime");
        require(reader.prime(39, 255, p, f.src[n].data(), f.ref[n].data(), L::stride), "idempotent prime");
    }
    require(reader.primed() == 3 && reader.indexed_ready(39, 255) &&
            !reader.indexed_ready(39, 3), "count distinct projections");
    for (unsigned pass = 0; pass < 3; ++pass) {
        require(reader.begin(39), "begin layer");
        if (pass == 1) {
            const auto accepted = reader.hint(39, 255);
            require(reader.hints() == unsigned(accepted), "advisory accounting");
#if defined(__linux__) && defined(POSIX_FADV_WILLNEED)
            if (!reader.direct().opened()) require(reader.hints() + reader.hint_failures() == 1, "hint issued");
#endif
        }
        Pool::Segment jobs[6];
        for (unsigned n = 0; n < 6; ++n) {
            jobs[n] = f.job(n);
            require(reader.assign(jobs[n], 39, f.ids[n % 2], n / 2), "expert key");
        }
        Bytes evicted(L::stride), retained(L::stride);
        jobs[3].evict = evicted.data();
        jobs[5].retain = retained.data();
        if (pass == 2) {
            const auto offset = f.index.offset(3 * 3 + 1);
            const uint8_t bad = 0;
            if (truncate) require(!ftruncate(f.fd, offset + 1), "truncated expert");
            else f.write(offset, &bad, 1);
        }
        auto ticket = pool.begin();
        ticket.append(jobs, 6, true);
        ticket.wait();
        require(f.dst == f.ref && retained == f.ref[5] && evicted == Bytes(L::stride, 0xa5),
                "exact bytes across evict, partial and retained writes");
        if (pass == 0) {
            require(f.pack.calls == 3 && reader.primed() == 6 && reader.bytes() == 3 * L::stride,
                    "cold uses just one GGUF pack with no sidecar reads");
        } else if (pass == 1) {
            require(f.pack.calls == 3 && reader.bytes() == 9 * L::stride, "warm reads skip GGUF");
#if defined(__linux__)
            // Some mounted filesystems complete a 1 MiB preadv in many
            // short reads. Account for the actual number of kernel calls.
            require(reader.grouped() == 3 && reader.direct().calls() <= 3 &&
                    reader.reads() == 3 + reader.continuations(),
                    "one grouped request per warm expert including short-read continuation");
#endif
        }
    }
    require(reader.faults() == (truncate ? 2 : 1) && f.pack.calls == (truncate ? 5 : 4), "fault accounting");
    require(!reader.indexed_ready(39, 3) && reader.indexed_ready(39, 255), "fault isolation");
    require(!reader.begin(39) && !reader.indexed() && !reader.hint(39, 255) &&
            !reader.indexed_covered(39, 255) && !reader.indexed_ready(39, 255), "disable changed index");
}

void mismatched_source() {
    Fixture f;
    Reader reader;
    Pool pool(0);
    require(reader.open_for(f.model) && reader.begin(39), "open");
    f.src[0][10] ^= 7;
    auto job = f.job(0);
    require(reader.assign(job, 39, 255, 0), "cold mismatched package");
    pool.submit(&job, 1);
    f.ref[0][10] ^= 7;
    require(f.dst[0] == f.ref[0] && !reader.primed() && !reader.reads() && reader.faults() == 1,
            "source wins over file metadata");
    job = f.job(0);
    require(!reader.assign(job, 39, 255, 0), "skip known mismatched projection");
    require(reader.prime(39, 255, 1, f.src[2].data(), f.ref[2].data(), L::stride), "good sibling usable");
    job = f.job(2);
    require(reader.assign(job, 39, 255, 1), "valid sibling");
    job.src = f.src[0].data();
    pool.submit(&job, 1);
    require(f.dst[2] == f.ref[0] && !reader.reads(), "never reuse fingerprint for a different source");
}
} // namespace

int main() {
    try {
        layout_contract();
        metadata_contract();
        replaced_path();
        mismatched_source();
        for (unsigned workers : {0u, 3u}) for (bool direct : {true, false}) {
            for (bool truncate : {true, false}) grouped(workers, direct, truncate);
        }
        std::puts("Indexed MoE sparse layout, cold priming, grouped transfer and source recovery passed");
        return 0;
    } catch (const std::exception &err) {
        std::fprintf(stderr, "%s\n", err.what());
        return 1;
    }
}
