#include "../../main/cpp/mca/llm/moe_tile_reader.hpp"
#include "../../main/cpp/mca/llm/moe_layer_cache_layout.hpp"
#include "../../main/cpp/mca/llm/moe_victim_cache.hpp"
#include "htp-repack.h"

#include <cstdio>
#include <cstdlib>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using L = mca::llama::MoeTileLayout;
using Reader = mca::llama::MoeTileReader;
using Cache = mca::llama::MoeVictimCache;
using Pool = mca::llama::MoeTransferPool;
using Bytes = std::vector<uint8_t>;

void require(bool ok, const char *name) {
    if (!ok) throw std::runtime_error(name);
}

struct Fixture {
    std::string root, model, file;
    int fd = -1;
    L layout{39, 1};
    Fixture() {
        char path[] = "/tmp/mca-moe-XXXXXX";
        require(mkdtemp(path) != nullptr, "temporary storage");
        root = path;
        model = root + "/model.gguf";
        file = model + ".mca-hvxtiles";
        fd = open(file.c_str(), O_CREAT | O_EXCL | O_RDWR | O_CLOEXEC, 0600);
        require(fd >= 0, "open fixture");
    }
    ~Fixture() {
        if (fd >= 0) close(fd);
        unlink(file.c_str());
        unlink(model.c_str());
        rmdir(root.c_str());
    }
    template<typename Buffer>
    void write(uint64_t offset, const Buffer &bytes) {
        require(pwrite(fd, bytes.data(), bytes.size(), offset) == ssize_t(bytes.size()), "write fixture");
    }
    void prepare() {
        require(ftruncate(fd, layout.size()) == 0, "sparse fixture");
        write(0, layout.header());
    }
};

struct Weights {
    ggml_tensor bank{};
    Bytes original, packed, dst;
    Weights(unsigned part, unsigned seed) : original(L::stride), packed(L::stride), dst(L::stride) {
        bank.type = GGML_TYPE_Q2_K;
        bank.ne[0] = L::width(part);
        bank.ne[1] = L::rows(part);
        bank.ne[2] = 2; // include the padding slot
        bank.ne[3] = 1;
        bank.nb[0] = ggml_type_size(bank.type);
        bank.nb[1] = ggml_row_size(bank.type, bank.ne[0]);
        bank.nb[2] = L::stride;
        bank.nb[3] = 2 * L::stride;
        ggml_set_name(&bank, ("moe_cache.0." + L::name(39, part)).c_str());
        std::mt19937 random(seed);
        for (auto &byte : original) byte = uint8_t(random());
        htp_pack_expert_tiles(&bank, packed.data(), original.data(), L::stride);
        auto view = bank;
        view.ne[2] = 1;
        view.nb[3] = L::stride;
        view.data = packed.data();
        htp_unpack_tensor_tiled(dst.data(), &view, 0, L::stride);
        require(dst == original, "inverse");
    }
    Pool::Segment job() {
        std::fill(dst.begin(), dst.end(), 0xa5);
        return {dst.data(), original.data(), dst.size(), &bank, htp_pack_expert_tiles};
    }
};

void cache_admission_is_layer_local() {
    auto make_expert = [](ggml_tensor &tensor, ggml_type type, int width, int rows) {
        tensor.type = type;
        tensor.ne[0] = width;
        tensor.ne[1] = rows;
        tensor.ne[2] = 256;
        tensor.ne[3] = 1;
        tensor.nb[0] = ggml_type_size(type);
        tensor.nb[1] = ggml_row_size(type, width);
        tensor.nb[2] = tensor.nb[1] * rows;
        tensor.nb[3] = tensor.nb[2] * 256;
    };
    ggml_tensor supported{}, unsupported{};
    make_expert(supported, GGML_TYPE_Q2_K, 2048, 512);
    make_expert(unsupported, GGML_TYPE_Q4_0, 2016, 512);
    const auto check_layout = htp_expert_cache_layout;
    std::vector<ggml_tensor *> supported_layer{&supported, &supported, &supported};
    std::vector<ggml_tensor *> mixed_layer{&supported, &unsupported, &supported};
    std::vector<ggml_tensor *> following_layer{&supported};
    std::vector<ggml_tensor *> empty_layer;
    const std::vector<std::vector<ggml_tensor *>> layers{
        supported_layer, mixed_layer, following_layer, empty_layer};
    std::vector<size_t> admitted;
    for (size_t i = 0; i < layers.size(); ++i) {
        if (mca::llama::moe_layer_cache_layout_supported(layers[i], check_layout)) {
            admitted.push_back(i);
        }
    }
    require(admitted == std::vector<size_t>{0, 2},
            "unsupported and empty layers fall back while neighbors remain cache eligible");
}

void format_test() {
    Fixture f;
    Reader reader;
    require(!reader.open_for("relative") && !reader.open_for("") &&
            !reader.open_for(f.model + std::string(1, '\0')), "invalid path");
    require(!reader.open_for(f.model), "empty file");
    f.prepare();
    auto header = f.layout.header();
    for (int i : {7, 8, 9, 12, 14, 16, 24, 27, 32, 40, 4095}) {
        auto invalid = header;
        invalid[i] ^= 0xff;
        f.write(0, invalid);
        require(!reader.open_for(f.model), "malformed header");
    }
    f.prepare();
    require(!L::parse(header, f.layout.size() + 1).valid(), "trailing data");
    require(!L{39, 2}.valid() && !L{0, 0}.valid() && !L{40, 1}.valid(), "invalid range");
    require(rename(f.file.c_str(), f.model.c_str()) == 0, "rename");
    require(symlink(f.model.c_str(), f.file.c_str()) == 0, "symlink");
    require(!reader.open_for(f.model), "do not follow symlinks");
    require(unlink(f.file.c_str()) == 0 && mkfifo(f.file.c_str(), 0600) == 0, "fifo");
    require(!reader.open_for(f.model), "non regular file");
}

void transfers(unsigned workers, bool truncate) {
    Fixture f;
    f.prepare();
    Pool pool(workers);
    std::vector<Weights> weights;
    for (uint32_t part = 0; part < 3; ++part) {
        weights.emplace_back(part, 100 + part);
        f.write(f.layout.offset(39, 255, part), weights.back().packed);
    }
    Reader reader;
    require(reader.open_for(f.model) && !reader.open_for(f.model), "open once");
    require(reader.layers() == 1 && !reader.begin(38) && !reader.begin(40), "coverage");
    auto invalid = weights.front().job();
    require(!reader.assign(invalid, 39, 256, 0) && !reader.assign(invalid, 39, 0, 3), "key bounds");
    invalid.bytes -= 1;
    require(!reader.assign(invalid, 39, 0, 0), "shape");
    // The middle part initially disagrees with the model.
    weights[1].original[42] ^= 7;
    weights[1].packed.assign(L::stride, 0);
    htp_pack_expert_tiles(&weights[1].bank, weights[1].packed.data(), weights[1].original.data(), L::stride);
    for (int iteration = 0; iteration < 3; ++iteration) {
        require(reader.begin(39), "stable identity");
        Pool::Segment jobs[3];
        for (uint32_t part = 0; part < 3; ++part) {
            jobs[part] = weights[part].job();
            require(reader.assign(jobs[part], 39, 255, part) == (!iteration || part != 1), "skip bad part");
        }
        // Race after fstat, before pread: a fingerprint or a short read
        // must trigger the same pack as if there were no sidecar.
        if (iteration == 2) {
            if (truncate) require(ftruncate(f.fd, L::header_bytes) == 0, "truncate");
            else f.write(f.layout.offset(39, 255, 2), Bytes{uint8_t(weights[2].packed[0] ^ 7)});
        }
        pool.submit(jobs, 3);
        for (const auto &w : weights) require(w.dst == w.packed, "exact fallback bytes");
    }
    require(reader.bytes() == (truncate ? 4 : 5) * L::stride, "verified bytes");
    require(reader.faults() == (truncate ? 3 : 2), "corruption count");
    require(!reader.begin(39) && !reader.layers(), "reject changed identity");
}

void grouped(unsigned workers, bool truncate, bool direct) {
    Fixture f;
    f.prepare();
    Pool pool(workers);
    constexpr unsigned count = 2;
    std::vector<Weights> weights;
    for (unsigned part = 0; part < L::parts; ++part) {
        for (unsigned i = 0; i < count; ++i) {
            weights.emplace_back(part, 200 + 10 * part + i);
            f.write(f.layout.offset(39, 254 + i, part), weights.back().packed);
        }
    }
    Reader reader;
    require(reader.open_for(f.model, direct), "open scatter input");
    require(direct || !reader.direct().opened(), "buffered path retained");
    for (unsigned pass = 0; pass < 3; ++pass) {
        require(reader.begin(39), "stable scatter input");
        Pool::Segment jobs[L::parts * count];
        Bytes retained(L::stride, 0);
        Bytes evicted(L::stride, 0);
        for (unsigned n = 0; n < weights.size(); ++n) {
            jobs[n] = weights[n].job();
            if (pass == 1 && n == 2) {
                // This projection is supplied by the host cache. A vector
                // spanning all three projections would clobber the hit.
                jobs[n] = {jobs[n].dst, weights[n].packed.data(), L::stride};
            } else {
                require(reader.assign(jobs[n], 39, 254 + n % count, n / count), "scatter key");
            }
        }
        jobs[5].retain = retained.data();
        jobs[3].evict = evicted.data();
        if (pass == 2) {
            const auto offset = f.layout.offset(39, 255, 1);
            if (truncate) require(ftruncate(f.fd, offset + 13) == 0, "partial vector");
            else f.write(offset, Bytes{uint8_t(weights[3].packed[0] ^ 7)});
        }
        auto ticket = pool.begin();
        ticket.append(jobs, L::parts * count, true);
        ticket.wait();
        for (const auto &w : weights) require(w.dst == w.packed, "scatter fallback bytes");
        require(retained == weights[5].packed, "scatter retained bytes");
        require(evicted == Bytes(L::stride, 0xa5), "short read never replaces old bank twice");
#if defined(__linux__)
        if (pass == 0) {
            require(reader.grouped() == 2 && reader.reads() == 2, "two full vectors");
            if (reader.direct().opened() && !reader.direct().failures()) {
                require(reader.direct().calls() == 2 && reader.direct().parts() == 6,
                        "two direct scatter reads");
            }
        }
        if (pass == 1) {
            require(reader.grouped() == 3 && reader.reads() == 5, "mixed hit and scatter");
        }
#endif
    }
    require(reader.faults() == (truncate ? 2 : 1), "scatter fault count");
    require(reader.bytes() == (truncate ? 15 : 16) * L::stride, "scatter verified bytes");
    require(!reader.begin(39), "scatter identity changed");
}

void direct_identity() {
    Fixture a, b;
    a.prepare();
    b.prepare();
    struct stat identity{};
    require(!fstat(a.fd, &identity), "identity");
    mca::llama::MoeTileDirect direct;
    require(!direct.open_same(b.file, identity), "substituted file rejected");
    bool called = false;
    auto take = [&](const uint8_t *) { called = true; };
    require(!direct.read(0, 1, take), "closed descriptor");
    if (direct.open_same(a.file, identity)) {
        require(!direct.read(1, 1, take), "unaligned offset");
        require(!direct.read(L::header_bytes, 4, take), "part count");
        require(!direct.read(UINT64_MAX - 4095, 3, take), "overflow");
        require(!direct.read(a.layout.size(), 3, take) && direct.failures() == 1, "short read");
        require(!direct.read(L::header_bytes, 1, take), "disable after failure");
    }
    require(!called && direct.calls() == 0, "no invalid submission");
}

void exclusive(unsigned workers) {
    Cache cache;
    Pool pool(workers);
    constexpr size_t ceiling = 17ull << 20;
    cache.configure(ceiling, true, true);
    cache.pressure(3400);
    require(cache.exclusive() && cache.bytes() <= ceiling, "exclusive ceiling");
    Weights a(0, 987), b(0, 654);
    Bytes bank(L::stride);
    // Identical local expert IDs from different layers share one bank slot.
    // Every incoming replacement sees the actual previous packed bytes.
    for (int n = 0; n < 24; ++n) {
        const int layer = n % 2 ? 39 : 0;
        auto &incoming = n % 2 ? b : a;
        auto &old = n % 2 ? a : b;
        require(cache.begin(), "exclusive batch");
        cache.promote(layer, 255);
        auto job = incoming.job();
        job.dst = bank.data();
        const int previous = n ? (39 - layer) * 256 + 255 : -1;
        const bool hit = cache.assign(job, layer, 255, 0, previous);
        require(!job.retain, "no duplicate incoming host copy");
        if (n < 11) require(!job.evict, "skip cold evictions");
        if (n < 12) require(!hit, "no reads before eviction");
        if (n == 12) require(hit, "cross-layer promotion");
        if (hit) require(job.src != job.evict && !job.pack, "source pinned during replacement");
        auto ticket = pool.begin();
        ticket.append(&job, 1);
        ticket.wait();
        require(bank == incoming.packed, "promoted bank exact");
        if (job.evict) require(!std::memcmp(job.evict, old.packed.data(), L::stride), "displaced bytes exact");
    }
    require(cache.hits() && cache.writes(), "exclusive traffic observed");
    // Large prefill consumes the restored expert without a host-tier read.
    require(cache.begin(), "prefill starts");
    cache.promote(0, 255);
    require(cache.begin(), "follow-up decode");
    cache.promote(0, 255);
    auto job = a.job();
    require(!cache.assign(job, 0, 255, 0), "no stale promotion after bypass");
    cache.pressure(0);
    require(!cache.begin(), "exclusive pressure shrink");
    for (unsigned i = 0; i < 5; ++i) cache.pressure(3000);
    require(cache.begin(), "exclusive pressure recovery");
    cache.promote(39, 255);
    job = b.job();
    require(!cache.assign(job, 39, 255, 0), "invalid after reclamation");
}

void compact_triplets(unsigned workers) {
    constexpr size_t ceiling = 100ull << 20;
    Cache legacy, cache;
    legacy.configure(ceiling, true, true);
    cache.configure(ceiling, true, true, true);
    const auto index = cache.bytes();
    legacy.pressure(1600);
    cache.pressure(1535);
    require(legacy.bytes() == index && cache.bytes() == index, "no low headroom growth");
    for (int n = 0; n < 6; ++n) cache.pressure(1600);
    const auto peak = index + 4 * Cache::chunk_bytes;
    require(cache.bytes() == peak && cache.peak() == peak && peak < ceiling, "compact tier ceiling");
    cache.pressure(1280);
    require(cache.bytes() == peak && cache.samples() == 8, "compact hysteresis");

    Pool pool(workers);
    std::vector<Weights> a, b;
    std::array<Bytes, L::parts> banks;
    for (unsigned p = 0; p < L::parts; ++p) {
        a.emplace_back(p, 41 + p);
        b.emplace_back(p, 54 + p);
        banks[p].resize(L::stride);
    }
    for (int n = 0; n < 22; ++n) {
        require(cache.begin(), "compact batch");
        auto &incoming = (n % 2) ? b : a;
        const auto layer = n % 2 ? 39 : 0;
        cache.promote(layer, 255);
        const bool complete = cache.packed(layer, 255);
        require(!cache.packed(40, 255) && !cache.packed(layer, 256), "packed bounds");
        if (n <= 12) require(!complete, "partial triplet cannot be published early");
        if (n == 13) require(complete, "three retained projections can be prioritized");
        Pool::Segment jobs[L::parts];
        unsigned hits = 0;
        for (unsigned p = 0; p < L::parts; ++p) {
            jobs[p] = incoming[p].job();
            jobs[p].dst = banks[p].data();
            // Deliberately withhold one eviction from the first eligible triplet.
            const int displaced = !n || (n == 11 && p == 1) ? -1 : (39 - layer) * 256 + 255;
            hits += cache.assign(jobs[p], layer, 255, p, displaced);
            require(!cache.packed(layer, 255), "a consumed pin cannot be published twice");
        }
        if (n == 12) require(hits == 2, "mixed cached and direct projections");
        require(complete == (hits == L::parts), "preflight predicts actual hits");
        pool.submit(jobs, L::parts);
        for (unsigned p = 0; p < L::parts; ++p) {
            require(banks[p] == incoming[p].packed, "reused triplet byte-exact");
        }
    }
    cache.pressure(1279);
    require(!cache.begin() && !cache.packed(0, 255) && cache.bytes() == index, "compact reclaim");
    require(cache.low_mib() == 1279 && cache.high_mib() == 1600 && cache.peak() == peak, "watermarks");
    for (int n = 0; n < 4; ++n) cache.pressure(1600);
    require(cache.bytes() == index, "cooldown survives a pressure bounce");
    cache.pressure(1600);
    require(cache.begin(), "compact recovery");
    cache.promote(0, 255);
    require(!cache.packed(0, 255), "released triplets invalidated");
    cache.pressure(0);
    require(cache.bytes() == index, "unknown memory sample releases compact tier");
}

void elastic() {
    Pool pool(3);
    Cache cache;
    cache.configure(Cache::chunk_bytes - 1);
    cache.pressure(8000);
    require(cache.bytes() == 0, "small budget");
    constexpr size_t ceiling = 33ull << 20;
    cache.configure(ceiling);
    auto metadata = cache.bytes();
    cache.pressure(2000);
    require(cache.bytes() == metadata, "hysteresis");
    for (int i = 0; i < 6; ++i) cache.pressure(3000);
    require(cache.bytes() <= ceiling && cache.resizes() == 2, "bounded growth");
    std::vector<Weights> weights;
    for (unsigned i = 0; i < 105; ++i) weights.emplace_back(i % 3, i + 21);
    for (unsigned pass = 0; pass < 7; ++pass) {
        require(cache.begin(), "data chunks exist");
        std::vector<Pool::Segment> jobs;
        for (unsigned i = 0; i < weights.size(); ++i) {
            auto job = weights[i].job();
            auto hit = cache.assign(job, 39, i / 3, i % 3);
            if (pass < 3) require(!hit, "premature hit");
            if (pass == 2) require(bool(job.retain) == (i < 96), "unique slots pinned");
            if (pass == 3) require(hit == (i < 96), "read retained slot");
            jobs.push_back(job);
        }
        pool.submit(jobs.data(), jobs.size());
        for (const auto &w : weights) require(w.dst == w.packed, "slot content");
    }
    require(cache.hits() >= 96 && cache.writes() >= 96, "cache counters");
    cache.pressure(1800);
    require(cache.bytes() == metadata && !cache.begin(), "release under pressure");
    cache.pressure(2400);
    require(cache.begin(), "regrow");
    auto job = weights[0].job();
    require(!cache.assign(job, 39, 0, 0) && job.retain, "old contents invalidated");
    pool.submit(&job, 1);
    require(weights[0].packed == weights[0].dst, "refill");
    cache.pressure(0);
    require(cache.bytes() == metadata, "missing pressure sample");
    Cache adaptive;
    adaptive.configure(100ull << 20, true);
    adaptive.pressure(3400);
    require(adaptive.bytes() == metadata + 2 * Cache::chunk_bytes, "adaptive high headroom");
    adaptive.pressure(3400);
    adaptive.pressure(3400);
    require(adaptive.bytes() == metadata + 4 * Cache::chunk_bytes, "no growth without reuse");
    adaptive.pressure(1600);
    for (int i = 0; i < 4; ++i) adaptive.pressure(3600);
    require(adaptive.bytes() == metadata, "no immediate rebound");
    adaptive.pressure(2300);
    require(adaptive.bytes() == metadata + Cache::chunk_bytes, "measured recovery");
    adaptive.pressure(0);
    require(adaptive.bytes() == metadata, "adaptive missing sample");
}
} // namespace

int main() {
    try {
        cache_admission_is_layer_local();
        format_test();
        for (unsigned workers : {0u, 3u}) for (bool truncate : {true, false}) {
            transfers(workers, truncate);
            grouped(workers, truncate, false);
            grouped(workers, truncate, true);
        }
        direct_identity();
        for (unsigned workers : {0u, 3u}) exclusive(workers);
        for (unsigned workers : {0u, 3u}) compact_triplets(workers);
        elastic();
        std::puts("MoE tile reader, byte-exact fallback, concurrent transfer and elastic cache passed");
        return 0;
    } catch (const std::exception &e) {
        std::fprintf(stderr, "%s\n", e.what());
        return 1;
    }
}
