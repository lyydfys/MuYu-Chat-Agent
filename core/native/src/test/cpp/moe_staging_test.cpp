#include "../../main/cpp/mca/llm/moe_tile_reader.hpp"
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
}
} // namespace

int main() {
    try {
        format_test();
        for (unsigned workers : {0u, 3u}) for (bool truncate : {true, false}) transfers(workers, truncate);
        elastic();
        std::puts("MoE tile reader, byte-exact fallback, concurrent transfer and elastic cache passed");
        return 0;
    } catch (const std::exception &e) {
        std::fprintf(stderr, "%s\n", e.what());
        return 1;
    }
}
