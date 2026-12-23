#include "../../main/cpp/mca/llm/dflash_prefix.hpp"
#include <cstdlib>
#include <cstdio>
#include <cstring>

using Cache = mca::llm::DFlashPrefix;
static void check(bool ok) {
    if (!ok) std::abort();
}

int main() {
    Cache pair;
    Cache::Tokens input(101, 42);
    check(Cache::boundary(101,16,32) == 64);
    check(Cache::boundary(64,16,32) == 32);
    check(!Cache::boundary(32,32,32));
    check(!Cache::boundary(101,0,32));
    check(!Cache::boundary(101,16,0));
    check(!Cache::boundary(2048,1024,32));
    auto write = [](bool draft, uint8_t *dst, size_t n) {
        std::memset(dst, draft ? 1 : 2, n);
        return n;
    };
    auto read = [](bool draft, const uint8_t *src, size_t n) {
        check(n == (draft ? 3u : 5u));
        for (size_t i = 0; i < n; ++i) check(src[i] == (draft ? 1 : 2));
        return n;
    };
    check(!pair.capture(input, 64, Cache::budget, 1, write));
    check(!pair.capture(input, 64, 2, SIZE_MAX, write));
    check(!pair.capture(input, 64, 2, 1, [](bool draft, uint8_t *, size_t n) {
        return n - draft;
    }));
    check(!pair.size());
    int resets = 0;
    auto reset = [&] { ++resets; };
    auto aligned = [](size_t n) { return n == 64; };
    check(pair.capture(input, 64, 5, 3, write));
    check(pair.bytes() == 264 && pair.matches(input, 16));
    check(!pair.matches(input, 65) && !pair.matches(input, 0));
    check(!pair.matches(Cache::Tokens(64,42), 16));
    input[64] = 0;
    check(pair.matches(input, 16));
    input[63] = 1;
    check(!pair.matches(input, 16));
    check(pair.restore(read, aligned, reset) && !resets);
    check(!pair.restore(read, [](size_t) { return false; }, reset));
    check(!pair.size() && resets == 1);
    for (bool fail_draft : {false, true}) {
        check(pair.capture(input, 64, 5, 3, write));
        check(!pair.restore([&](bool draft, const uint8_t *, size_t n) {
            return draft == fail_draft ? 0u : n;
        }, aligned, reset));
        check(!pair.size() && !pair.bytes());
    }
    check(resets == 3);
    std::puts("DFlash2 paired prefix bounds, token identity, rollback and short I/O passed");
}
