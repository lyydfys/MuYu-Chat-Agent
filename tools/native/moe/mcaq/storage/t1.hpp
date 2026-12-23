#pragma once

#include "ggml.h"
#include "gguf.h"
#include "moe_tile_layout.hpp"

#include <array>
#include <cstdio>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <sys/stat.h>

// The diagnostic importer owns both digest checks before atomic publication in private storage.
// Never apply this private, preverified-volume adapter to a public download path.
namespace mcaq::t1 {
using L = mca::llama::MoeTileLayout;
constexpr size_t header = 15264;
constexpr uint64_t primary_size = 12922970208ull + header;
constexpr uint64_t ple_size = 11520258240ull;
constexpr uint64_t begin = 359859296ull + header;
constexpr uint64_t tensor_bytes = uint64_t(L::stride) * L::experts;
constexpr int packed_flag = 1 << 25; // Private to the diagnostic graph's host weight descriptors.
static_assert(begin % 16384 == 0 && L::stride % 16384 == 0);
static_assert(L::layers == 40 && L::parts == 3 && L::experts == 256 && L::stride == 344064);

// The pool issues MADV_WILLNEED for mapped jobs with a transfer callback.
// Victim hits deliberately have no callback and stay on the RAM-only path.
inline void copy_tiles(const void *, void *dst, const void *src, size_t bytes) {
    std::memcpy(dst, src, bytes);
}

inline bool packed(const ggml_tensor *t) { return t && (t->flags & packed_flag); }

inline uint64_t offset(unsigned l, unsigned p) {
    const unsigned order = l < 8 || l >= 16 ? l : l < 10 ? l + 6 : l - 2;
    return begin + tensor_bytes * (p == 2 ? 80 + order : 2 * order + p);
}

using Header = std::array<uint8_t, header>;
inline Header canonical() {
    Header h{};
    std::memcpy(h.data(), "MCAQT001", 8);
    const uint32_t attrs[] = {header, 1, 40, 256, 3, 344064, 336, 256};
    const uint64_t lengths[] = {primary_size, ple_size, begin, 120 * tensor_bytes};
    std::memcpy(h.data() + 8, attrs, sizeof(attrs));
    std::memcpy(h.data() + 40, lengths, sizeof(lengths));
    constexpr char hex[] =
        "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089"
        "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4";
    auto nibble = [](char c) { return c <= '9' ? c - '0' : c - 'a' + 10; };
    for (int i = 0; i < 64; ++i) h[72+i] = uint8_t(16*nibble(hex[2*i]) + nibble(hex[2*i+1]));
    for (unsigned j = 0; j < 120; ++j) {
        const uint64_t pos = offset(j / 3, j % 3);
        std::memcpy(h.data() + 136 + j * 8, &pos, 8);
    }
    return h;
}

struct Mount {
    std::string path, ple;
    bool active = false;
    explicit Mount(const std::string &name) : path(name) {
        auto ends = [&](const std::string &suffix) {
            return name.size() >= suffix.size() && !name.compare(name.size()-suffix.size(), suffix.size(), suffix);
        };
        if (ends(".mcaq")) {
            path = name;
            ple = name.substr(0, name.size()-5) + ".ple";
            active = true;
        }
#ifdef MCAQ_T1_FRONTEND_TRIAL
        // Only the historical instrumentation fixture uses the old repository key.
        if (ends("/q4-lab/Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")) {
            const auto dir = name.substr(0, name.find_last_of('/') + 1);
            path = dir + "mcaq42/model.mcaq";
            ple = dir + "Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf";
            active = true;
        }
#endif
    }
    gguf_context *open(gguf_init_params params, bool mapped, bool validate_raw) const {
        if (!active) return gguf_init_from_file(path.c_str(), params);
        if (!mapped || validate_raw) throw std::runtime_error("MCAQ-T1 requires mapped, preverified weights");
        std::unique_ptr<FILE, decltype(&fclose)> f(std::fopen(path.c_str(), "rb"), fclose);
        struct stat a{}, b{};
        Header actual{};
        if (!f || fstat(fileno(f.get()), &a) || !S_ISREG(a.st_mode) || a.st_size != primary_size ||
            stat(ple.c_str(), &b) || !S_ISREG(b.st_mode) || b.st_size != ple_size ||
            fread(actual.data(), 1, header, f.get()) != header || actual != canonical())
            throw std::runtime_error("MCAQ-T1 incompatible or incomplete volumes");
        return gguf_init_from_file_ptr(f.get(), params);
    }
    void bind(gguf_context *meta, ggml_context *ctx) const {
        if (!active) return;
        if (!ctx || gguf_get_n_tensors(meta) != 911 || gguf_get_data_offset(meta) != header + 11006560)
            throw std::runtime_error("MCAQ-T1 metadata size mismatch");
        for (unsigned j = 0; j < 120; ++j) {
            auto n = L::name(j / 3, j % 3);
            auto id = gguf_find_tensor(meta, n.c_str());
            auto *t = ggml_get_tensor(ctx, n.c_str());
            if (id < 0 || !t || t->type != GGML_TYPE_Q2_K || t->ne[0] != L::width(j % 3) ||
                t->ne[1] != L::rows(j % 3) || t->ne[2] != L::experts || t->ne[3] != 1 ||
                t->nb[2] != L::stride || ggml_nbytes(t) != tensor_bytes ||
                gguf_get_data_offset(meta) + gguf_get_tensor_offset(meta, id) != offset(j / 3, j % 3))
                throw std::runtime_error("MCAQ-T1 invalid projection " + n);
            t->flags |= packed_flag;
        }
    }
};
} // namespace mcaq::t1
