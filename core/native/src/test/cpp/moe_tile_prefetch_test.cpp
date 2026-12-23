#include "../../main/cpp/mca/llm/moe_tile_prefetch.hpp"

#include <array>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <thread>
#include <vector>

namespace {
using Index = mca::llama::MoeTileIndex;
using L = mca::llama::MoeTileLayout;
using Reader = mca::llama::MoeTileReader;
using Prefetch = mca::llama::MoeTilePrefetch;
using Pool = mca::llama::MoeTransferPool;
using Bytes = std::vector<uint8_t>;
using namespace std::chrono_literals;

void require(bool condition, const char *reason) {
    if (!condition) throw std::runtime_error(reason);
}

template<class F>
void eventually(F condition, const char *reason) {
    const auto limit = std::chrono::steady_clock::now() + 10s;
    while (!condition()) {
        require(std::chrono::steady_clock::now() < limit, reason);
        std::this_thread::sleep_for(1ms);
    }
}

struct Fixture {
    static constexpr unsigned layer = 15;
    static constexpr unsigned ids[] = {255, 7};
    std::string dir, model, path;
    int fd = -1;
    Index index;
    std::array<Bytes, 6> src, ref, dst;
    mutable std::atomic<unsigned> packs{0};

    Fixture() {
        const char *tmp = std::getenv("TMPDIR");
        dir = std::string(tmp && *tmp ? tmp : "/tmp") + "/mca-prefetch-XXXXXX";
        require(mkdtemp(dir.data()), "temporary directory");
        model = dir + "/weights.gguf";
        path = model + ".mca-hvxtiles";
        fd = open(path.c_str(), O_CREAT | O_EXCL | O_RDWR | O_CLOEXEC, 0600);
        require(fd >= 0 && index.create({layer, 1}, 2, 1ull << 34, {123}), "open fixture");
        for (unsigned i = 0; i < 2; ++i) {
            std::array<XXH128_hash_t, L::parts> hashes{};
            for (unsigned p = 0; p < L::parts; ++p) {
                const unsigned n = p * 2 + i;
                src[n].assign(L::stride, uint8_t(n + 1));
                ref[n].assign(L::stride, uint8_t((n + 1) ^ 0x73));
                dst[n].assign(L::stride, 0xa5);
                hashes[p] = XXH3_128bits(ref[n].data(), L::stride);
                write(index.payload() + (i * L::parts + p) * L::stride, ref[n].data(), L::stride);
            }
            require(index.record(layer, ids[i], i, hashes), "record index");
        }
        write(0, index.header().data(), sizeof(Index::Header));
        write(Index::alignment, index.pages(), index.directory_bytes());
    }
    ~Fixture() {
        if (fd >= 0) close(fd);
        unlink(path.c_str());
        rmdir(dir.c_str());
    }
    void write(uint64_t offset, const void *data, size_t n) {
        require(pwrite(fd, data, n, off_t(offset)) == ssize_t(n), "write fixture");
    }
    void open_and_prime(Reader &reader) const {
        require(reader.open_for(model) && reader.indexed(), "open V2 index");
        for (unsigned n = 0; n < src.size(); ++n) {
            require(reader.prime(layer, ids[n % 2], n / 2, src[n].data(), ref[n].data(), L::stride),
                    "locally validated HTP reference");
        }
    }
    static void pack(const void *owner, void *out, const void *in, size_t n) {
        ++static_cast<const Fixture *>(owner)->packs;
        for (size_t i = 0; i < n; ++i)
            static_cast<uint8_t *>(out)[i] = static_cast<const uint8_t *>(in)[i] ^ 0x73;
    }
    Pool::Segment job(unsigned n) { return {dst[n].data(), src[n].data(), L::stride, this, pack}; }
};
constexpr auto layer = Fixture::layer;
constexpr auto expert = Fixture::ids[0];

void admission() {
    Fixture f;
    Prefetch p;
    Reader r;
    require(!p.enqueue(r, layer, expert) && r.open_for(f.model), "no reader");
    require(!p.enqueue(r, layer, expert) && !p.enqueue(r, layer, 8) &&
            !p.enqueue(r, 40, expert), "cold, absent, out-of-range refused");
    require(r.prime(layer, expert, 0, f.src[0].data(), f.ref[0].data(), L::stride) &&
            !p.enqueue(r, layer, expert), "partial verification refused");
    const L legacy{layer, 1};
    f.write(0, legacy.header().data(), L::header_bytes);
    require(!ftruncate(f.fd, off_t(legacy.size())), "sparse V1 fixture");
    Reader old;
    require(old.open_for(f.model) && !old.indexed() && !p.enqueue(old, layer, expert), "V1 refused");
    require(p.stats().dropped == 6 && !p.stats().queued, "no speculative IO");
}

std::atomic<unsigned> reads{0};
std::atomic<bool> valid_fd{true};
ssize_t short_read(int fd, void *dst, size_t n, off_t offset) noexcept {
    if (reads++ == 0) {
        valid_fd = uintptr_t(dst) % Index::alignment == 0 && (fcntl(fd, F_GETFD) & FD_CLOEXEC);
        errno = EINTR;
        return -1;
    }
    return pread(fd, dst, std::min<size_t>(n, 32768), offset);
}

void transfer(unsigned workers, bool grouped) {
    Fixture f;
    Reader r;
    f.open_and_prime(r);
    Prefetch p(short_read);
    Pool pool(workers);
    require(p.enqueue(r, layer, expert) && !p.enqueue(r, layer, 7), "one bounded slot");
    // A separate warm expert can be read through the normal demand path.
    auto demand = f.job(1);
    require(r.assign(demand, layer, 7, 0), "normal concurrent demand");
    pool.submit(&demand, 1);
    eventually([&] { return p.stats().completed == 1; }, "short-read continuation");
    require(p.begin(r, layer) && !p.enqueue(r, layer, 7), "a loan prevents overwrites");
    Pool::Segment jobs[6];
    for (unsigned n = 0; n < 6; ++n) {
        jobs[n] = f.job(n);
        const auto e = Fixture::ids[n % 2];
        const bool used = p.assign(jobs[n], layer, e, n / 2);
        require(used == (n % 2 == 0), "only requested prefetched expert");
        if (!used) require(r.assign(jobs[n], layer, e, n / 2), "ordinary demand");
    }
    Bytes evicted(L::stride), retained(L::stride);
    jobs[2].evict = evicted.data();
    jobs[4].retain = retained.data();
    require(!p.stats().hits, "scheduling alone cannot count as a hit");
    auto ticket = pool.begin();
    if (!ticket.publish(jobs, 2, grouped)) ticket.append(jobs, 6, grouped);
    ticket.wait();
    require(f.dst == f.ref && evicted == Bytes(L::stride, 0xa5) && retained == f.ref[4] &&
            f.packs == 0 && r.bytes() == 4 * L::stride, "correct bytes and tier ownership");
    require(p.stats().hits == 1 && p.stats().dropped == 2 && p.stats().queued == 1, "one expert hit");
    pool.submit(jobs, 1);
    p.cancel();
    require(p.stats().hits == 1 && !p.stats().stale && !p.stats().failed, "count a complete loan once");
    require(!p.read(jobs[0].key, jobs[0]) && !p.begin(r, layer), "expired descriptors rejected");
}

void invalidation() {
    Fixture f;
    Reader r;
    f.open_and_prime(r);
    Prefetch p;
    Pool pool(3);
    for (unsigned pass = 1; pass <= 3; ++pass) {
        require(p.enqueue(r, layer, expert), "new generation");
        eventually([&] { return p.stats().completed == pass; }, "prefetch completion");
        if (pass == 1) {
            require(!p.begin(r, layer + 1) && !p.begin(r, layer), "wrong layer invalidates");
        } else if (pass == 2) {
            require(p.begin(r, layer), "borrow second generation");
            auto job = f.job(0);
            require(!p.assign(job, layer, expert, 3) && !p.assign(job, layer + 1, expert, 0) &&
                    !p.assign(job, layer, 7, 0) && !p.assign(job, layer, expert, 1), "exact keys and src");
            require(p.assign(job, layer, expert, 0), "single part");
            pool.submit(&job, 1);
            require(f.dst[0] == f.ref[0] && !p.stats().hits, "partial use is not a hit");
            job.src = f.src[1].data();
            pool.submit(&job, 1);
            require(f.dst[0] == f.ref[1] && f.packs == 1, "source replacement triggers original pack");
            p.cancel();
        } else {
            require(!ftruncate(f.fd, off_t(f.index.size() - 1)), "changed package");
            require(!p.begin(r, layer) && !r.indexed(), "no reuse after file change");
        }
    }
    require(p.stats().stale == 3 && !p.stats().hits, "each stale generation counted once");
}

void identity_and_generation() {
    Fixture f, same_bytes;
    Reader r, other;
    f.open_and_prime(r);
    require(other.open_for(same_bytes.model), "second sidecar");
    for (unsigned part = 0; part < L::parts; ++part) {
        const auto i = 2 * part;
        require(other.prime(layer, expert, part, f.src[i].data(), f.ref[i].data(), L::stride),
                "same original GGUF mapping");
    }
    Prefetch p;
    auto old = f.job(0);
    for (unsigned round = 1; round <= 3; ++round) {
        require(p.enqueue(r, layer, expert), "queue same key");
        eventually([&] { return p.stats().completed == round; }, "same key completion");
        if (round == 1) {
            require(!p.begin(other, layer), "refuse lending across a file switch");
        } else if (round == 2) {
            require(p.begin(r, layer) && p.assign(old, layer, expert, 0), "borrow same key");
            p.cancel();
        } else {
            require(p.begin(r, layer) && !p.read(old.key, old), "expired generation rejected");
            p.cancel();
        }
    }
    require(p.stats().stale == 3 && !p.stats().hits, "stale generation accounting");
}

void invalid_payload() {
    Fixture f;
    const uint8_t corrupt = 0;
    f.write(f.index.payload() + 2 * L::stride + 16, &corrupt, 1);
    Reader r;
    f.open_and_prime(r);
    Prefetch unavailable(nullptr);
    require(!unavailable.enqueue(r, layer, expert) && unavailable.stats().failed == 1,
            "startup failure leaves demand available");
    Prefetch p;
    Pool pool(0);
    require(p.enqueue(r, layer, expert), "enqueue fully primed record");
    eventually([&] { return p.stats().failed == 1; }, "payload hash mismatch");
    require(!p.begin(r, layer), "reject a single corrupt plane");
    Pool::Segment jobs[3];
    for (unsigned i = 0; i < 3; ++i) {
        jobs[i] = f.job(i * 2);
        require(!p.assign(jobs[i], layer, expert, i) && r.assign(jobs[i], layer, expert, i),
                "demand recovery");
    }
    auto ticket = pool.begin();
    ticket.append(jobs, 3, true);
    ticket.wait();
    require(f.packs == 1 && r.faults() == 1 && !p.enqueue(r, layer, expert), "isolate bad projection");
    for (unsigned i : {0u, 2u, 4u}) require(f.dst[i] == f.ref[i], "exact fallback bytes");
}

std::atomic<bool> entered{false}, release_read{false}, timeout{false};
ssize_t delayed(int fd, void *dst, size_t n, off_t offset) noexcept {
    entered = true;
    const auto deadline = std::chrono::steady_clock::now() + 5s;
    while (!release_read) {
        if (std::chrono::steady_clock::now() > deadline) {
            timeout = true;
            return 0;
        }
        std::this_thread::sleep_for(1ms);
    }
    return pread(fd, dst, n, offset);
}

void late_read() {
    Fixture f;
    Prefetch p(delayed);
    struct Release { ~Release() { release_read = true; } } guard;
    {
        Reader r;
        f.open_and_prime(r);
        require(p.enqueue(r, layer, expert), "detached descriptor");
        eventually([] { return entered.load(); }, "worker enters slow IO");
        require(!p.begin(r, layer) && !timeout, "late read never blocks demand");
        auto job = f.job(0);
        require(!p.assign(job, layer, expert, 0) && r.assign(job, layer, expert, 0), "use original path");
        Pool(0).submit(&job, 1);
        p.cancel();
        require(f.dst[0] == f.ref[0] && !p.enqueue(r, layer, 7) && p.stats().stale == 1,
                "late read retains sole ownership");
    }
    // The original reader is already destroyed. The worker owns only its
    // duplicate descriptor, immutable trust snapshot and aligned scratch.
    release_read = true;
    Reader next;
    f.open_and_prime(next);
    eventually([&] { return p.enqueue(next, layer, 7); }, "recover after late completion");
    eventually([&] { return p.stats().completed == 1; }, "new expert available");
    auto job = f.job(1);
    require(p.begin(next, layer) && p.assign(job, layer, 7, 0) && !timeout, "new generation only");
    p.cancel();
    require(p.stats().stale == 2 && p.stats().queued == 2 && !p.stats().hits, "cancel borrowed slot");
}
} // namespace

int main() {
    try {
        admission();
        for (unsigned workers : {0u, 3u}) for (bool grouped : {false, true}) transfer(workers, grouped);
        require(valid_fd && reads > 32, "aligned short reads and CLOEXEC");
        invalidation();
        identity_and_generation();
        invalid_payload();
        late_read();
        std::puts("Bounded MoE prefetch, verified transfers, cancellation and fallback passed");
        return 0;
    } catch (const std::exception &error) {
        std::fprintf(stderr, "%s\n", error.what());
        return 1;
    }
}
