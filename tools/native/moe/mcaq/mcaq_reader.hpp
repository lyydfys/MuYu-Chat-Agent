#pragma once

// Offline MCAQB01 reader. The caller supplies independently verified base digests.
extern "C" {
#include "hash/sha256/sha256.h"
}

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <map>
#include <stdexcept>
#include <vector>

namespace mcaq {
using Digest = std::array<uint8_t, 32>;
using Binding = std::array<uint8_t, 84>;
using Key = std::pair<unsigned, unsigned>;
constexpr size_t blocks = 32768;

inline void check(bool ok, const char *message) {
    if (!ok) throw std::runtime_error(message);
}

inline uint64_t le(const uint8_t *p, unsigned bytes) {
    uint64_t result = 0;
    for (unsigned i = 0; i < bytes; ++i) result |= uint64_t(p[i]) << (8 * i);
    return result;
}

inline Digest hash(const uint8_t *p, size_t len) {
    Digest result{};
    sha256_t ctx;
    sha256_init(&ctx);
    sha256_update(&ctx, p, len);
    sha256_final(&ctx, result.data());
    return result;
}

inline size_t bytes(unsigned bits) {
    check(bits == 3 || bits == 4, "invalid bit width");
    return blocks * (2 + 4 * bits);
}

struct Entry {
    uint64_t offset;
    std::array<unsigned, 3> bits;
    Digest digest;
    size_t length() const { return bytes(bits[0]) + bytes(bits[1]) + bytes(bits[2]); }
};

inline float scale(uint16_t h) {
    int exponent = (h >> 10) & 31;
    check(exponent != 31, "nonfinite scale");
    const float mantissa = float((h & 1023) + (exponent ? 1024 : 0));
    return std::ldexp(h >> 15 ? -mantissa : mantissa, std::max(1, exponent) - 25);
}

class Expert {
    friend class Reader;
    std::vector<uint8_t> data;
    std::array<unsigned, 3> bits{};
    template<class Fn> void visit(unsigned part, Fn apply) const {
        check(part < 3 && !data.empty(), "missing projection");
        const auto *p = data.data();
        for (unsigned i = 0; i < part; ++i) p += bytes(bits[i]);
        const int bias = 1 << (bits[part] - 1);
        for (size_t b = 0; b < blocks; ++b) {
            const float s = scale(uint16_t(le(p + 2*b, 2)));
            const auto *q = p + 2*blocks + 4*b;
            const uint32_t u = uint32_t(le(q, 4));
            const uint32_t v = uint32_t(le(q + 4*blocks, 4));
            const uint32_t w = uint32_t(le(q + 8*blocks, 4));
            const uint32_t t = bits[part] == 4 ? uint32_t(le(q + 12*blocks, 4)) : 0;
            for (unsigned i = 0; i < 32; ++i) {
                const int code = int((u >> i & 1) | ((v >> i & 1) << 1) |
                                     ((w >> i & 1) << 2) | ((t >> i & 1) << 3));
                apply(32*b + i, (code - bias) * s);
            }
        }
    }

public:
    std::vector<float> decode(unsigned part) const {
        std::vector<float> out(blocks * 32);
        visit(part, [&](size_t i, float value) { out[i] = value; });
        return out;
    }

    // Reference CPU kernel. Only one packed expert needs to be resident.
    std::vector<float> project(unsigned part, const std::vector<float> &x) const {
        const size_t width = part == 2 ? 512 : 2048;
        check(x.size() == width, "unexpected activation width");
        std::vector<float> out(blocks * 32 / width, 0);
        visit(part, [&](size_t i, float value) { out[i/width] += value * x[i%width]; });
        return out;
    }
};

class Reader {
    std::ifstream file;
    std::map<Key, Entry> index;

    void read(uint8_t *dst, size_t n) {
        check(bool(file.read(reinterpret_cast<char *>(dst), std::streamsize(n))), "short read");
    }

public:
    Reader(const char *path, const Binding &expected) : file(path, std::ios::binary | std::ios::ate) {
        check(bool(file), "cannot open overlay");
        const auto length = file.tellg();
        check(length >= std::streamoff(4096), "truncated overlay");
        file.seekg(0);
        std::array<uint8_t, 132> header{};
        read(header.data(), header.size());
        const auto *p = header.data();
        check(!std::memcmp(p, "MCAQB01", 8) && !std::memcmp(p+16, expected.data(), 84),
              "wrong version, base or teacher");
        const auto count = le(p+8, 4);
        uint64_t cursor = le(p+12, 4);
        check(count && count <= 10240 && cursor == ((132+count*48+4095)/4096)*4096, "bad directory");
        std::vector<uint8_t> authenticated(size_t(cursor-32));
        std::memcpy(authenticated.data(), p, 100);
        read(authenticated.data()+100, authenticated.size()-100);
        check(!std::memcmp(hash(authenticated.data(), authenticated.size()).data(), p+100, 32),
              "directory digest");
        check(std::all_of(authenticated.begin()+100+48*count, authenticated.end(),
                          [](uint8_t x) { return x == 0; }), "bad alignment padding");
        for (size_t n = 0; n < count; ++n) {
            const auto *e = authenticated.data() + 100 + 48*n;
            Key key{unsigned(le(e, 2)), e[2]};
            Entry item{le(e+8, 8), {e[3], e[4], e[5]}, {}};
            std::memcpy(item.digest.data(), e+16, 32);
            check(key.first < 40 && e[3] == e[4] && !e[6] && !e[7] && item.offset == cursor &&
                  index.emplace(key, item).second, "invalid expert entry");
            cursor += item.length();
        }
        check(cursor == uint64_t(std::streamoff(length)), "overlay length mismatch");
    }

    const std::map<Key, Entry> &entries() const { return index; }

    bool load(unsigned layer, unsigned expert, Expert &result) {
        result = Expert{};
        check(layer < 40 && expert < 256, "out of range");
        auto it = index.find({layer, expert});
        if (it == index.end()) return false;
        const auto &entry = it->second;
        Expert tmp;
        tmp.bits = entry.bits;
        tmp.data.resize(entry.length());
        file.seekg(std::streamoff(entry.offset));
        read(tmp.data.data(), tmp.data.size());
        check(hash(tmp.data.data(), tmp.data.size()) == entry.digest, "payload digest");
        result = std::move(tmp);
        return true;
    }
};
} // namespace mcaq
