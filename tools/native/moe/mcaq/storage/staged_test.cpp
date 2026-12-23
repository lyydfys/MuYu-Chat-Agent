// Linux host test. Compile with -D__ANDROID__ -Wl,--wrap=madvise to observe
// the Android hint path without changing the transfer pool under test.
#include "moe_transfer_pool.hpp"
#include <atomic>
#include <chrono>
#include <iostream>
#include <stdexcept>

using Pool = mca::llama::MoeTransferPool;
constexpr size_t page = 4096;
constexpr size_t max_slots = 24;
alignas(page) static unsigned char source[3 * max_slots * page];
static std::atomic<unsigned> copied, down_at, pair_count, down_count;

extern "C" int __wrap_madvise(void *ptr, size_t bytes, int mode) {
    if (mode != MADV_WILLNEED) std::abort();
    const auto pos = static_cast<unsigned char *>(ptr) - source;
    if (pos % (3 * page) == 0 && bytes == 2 * page) {
        ++pair_count;
    } else if (pos % (3 * page) == 2 * page && bytes == page) {
        if (++down_count == 1) down_at = copied.load();
    } else {
        std::abort();
    }
    return 0;
}

static void copy(const void *, void *dst, const void *src, size_t bytes) {
    std::memcpy(dst, src, bytes);
    ++copied;
}

static void check(bool ok) {
    if (!ok) throw std::runtime_error("staged transfer assertion failed");
}

static void verify(Pool &pool, size_t n, bool delayed, bool victim) {
    std::array<Pool::Segment, 3 * max_slots> jobs{};
    std::vector<unsigned char> dst(3*n*page);
    std::vector<unsigned char> saved(dst.size());
    copied = down_count = pair_count = 0;
    down_at = 999;
    for (size_t i = 0; i < n; ++i) {
        for (size_t p = 0; p < 3; ++p) {
            const size_t j = p*n + i;
            auto *src = source + (3*i+p)*page;
            std::memset(src, unsigned(j+1), page);
            auto &job = jobs[j];
            job = {dst.data() + j*page, src, page};
            if (p == 0 || (p == 2 && !(victim && i == 0))) job.pack = copy;
            if (p == 0) job.hint_bytes = 2*page;
            job.retain = saved.data() + j*page;
        }
    }
    auto ticket = pool.begin();
    check(ticket.publish_gate_up_first(jobs.data(), n, delayed));
    // No assist before the worker finishes. With a single worker this makes
    // the relative order of hints and copies fully deterministic.
    const auto stop = std::chrono::steady_clock::now() + std::chrono::seconds(3);
    while (ticket.ready() != (1u << n)-1 && std::chrono::steady_clock::now() < stop)
        std::this_thread::yield();
    check(ticket.ready() == (1u << n)-1);
    ticket.wait();
    check(pair_count == n && down_count == n - size_t(victim));
    check(down_at == (delayed ? n : 0));
    check(dst == saved);
    for (size_t j = 0; j < dst.size(); ++j) check(dst[j] == j/page+1);
}

int main() {
    check(sysconf(_SC_PAGESIZE) == page);
    Pool pool(1);
    for (size_t n = 3; n <= max_slots; ++n) {
        verify(pool, n, true, false);
        verify(pool, n, false, false);
        verify(pool, n, true, true);
    }
    std::cout << "PASS 66 ordered hint, partial RAM hit and reset cases\n";
}
