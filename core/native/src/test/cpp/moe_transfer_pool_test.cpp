#include "../../main/cpp/mca/llm/moe_transfer_pool.hpp"
#include "../../main/cpp/mca/llm/moe_h4_reader.hpp"
#include <cstdio>

#include <algorithm>
#include <array>
#include <chrono>
#include <iostream>

using Pool = mca::llama::MoeTransferPool;

static void pack(const void *layout, void *dst, const void *src, std::size_t bytes) {
    const auto mask = *static_cast<const unsigned char *>(layout);
    const auto *in = static_cast<const unsigned char *>(src);
    auto *out = static_cast<unsigned char *>(dst);
    for (std::size_t j = 0; j < bytes; ++j) out[j] = in[j] ^ mask;
}

static bool queued(unsigned workers) {
    constexpr std::size_t size = 3 * 256 + 1;
    std::array<unsigned char, size> src{}, dst{}, retained{};
    Pool pool(workers);
    for (unsigned pass = 0; pass < 20; ++pass) {
        if (pass == 0 && workers == 3) pool.grow_idle(5);
        for (unsigned i = 0; i < size; ++i) src[i] = (i + pass * 13) % 255 + 1;
        {
            auto ticket = pool.begin();
            for (unsigned p = 0; p < 3; ++p) {
                std::vector<Pool::Segment> jobs;
                for (unsigned i = p * 256; i < (p + 1) * 256; ++i) {
                    jobs.push_back({dst.data() + i, src.data() + i, 1});
                    jobs.back().retain = retained.data() + i;
                }
                ticket.append(jobs.data(), jobs.size());
                // The caller reuses the descriptors, not the underlying
                // pinned buffers, before the other projections are ready.
                std::fill(jobs.begin(), jobs.end(), Pool::Segment{});
            }
            Pool::Segment extra{&dst.back(), &src.back(), 1};
            extra.retain = &retained.back();
            ticket.append(&extra, 1); // full queue falls back in the owner
            if (pass % 2 == 0) {
                ticket.wait();
                ticket.wait();
            } // Otherwise exercise unwinding before an explicit wait.
        }
        if (src != dst || src != retained) return false;
        auto empty = pool.begin();
        empty.append(nullptr, 0);
    }
    return true;
}

struct BlockingSource final : Pool::PackedSource {
    std::mutex mutex;
    std::condition_variable signal;
    bool running = false, resume = false;
    bool read(std::size_t, const Pool::Segment &job) noexcept override {
        std::unique_lock<std::mutex> lock(mutex);
        running = true;
        signal.notify_all();
        signal.wait(lock, [this] { return resume; });
        std::memcpy(job.dst, job.src, job.bytes);
        return true;
    }
};

static bool overlap() {
    Pool pool(1);
    BlockingSource source;
    unsigned char a[] = {39, 87}, b[] = {0, 0};
    auto batch = pool.begin();
    if (!batch.active()) return false;
    Pool::Segment first{b, a, 1};
    first.source = &source;
    batch.append(&first, 1);
    std::unique_lock<std::mutex> lock(source.mutex);
    const bool started = source.signal.wait_for(lock, std::chrono::seconds(5), [&] { return source.running; });
    // Same owner, worker still blocked. The second descriptor can be
    // prepared and posted before the first transfer has completed.
    Pool::Segment second{b + 1, a + 1, 1};
    batch.append(&second, 1);
    source.resume = true;
    source.signal.notify_all();
    lock.unlock();
    batch.wait();
    return started && b[0] == 39 && b[1] == 87;
}

// Stall exactly one projection in a worker. The owner may claim every
// other copy, but must not expose the partial expert to the DSP.
static bool ready_slots(bool scatter, unsigned stalled) {
    constexpr unsigned n = 24;
    Pool pool(1);
    BlockingSource source;
    std::array<unsigned char, 3 * n> input{}, output{};
    std::array<Pool::Segment, 3 * n> jobs{};
    for (unsigned i = 0; i < jobs.size(); ++i) {
        input[i] = static_cast<unsigned char>(i + 1);
        jobs[i] = {&output[i], &input[i], 1};
    }
    jobs[stalled * n].source = &source;
    auto batch = pool.begin();
    if (!batch.active() || batch.publish(jobs.data(), 0) || batch.publish(jobs.data(), n + 1) ||
        !batch.publish(jobs.data(), n, scatter)) return false;
    std::unique_lock<std::mutex> lock(source.mutex);
    const bool started = source.signal.wait_for(lock, std::chrono::seconds(5), [&] { return source.running; });
    bool correct = started;
    if (started) {
        correct = batch.ready() == 0 && batch.ready(true) == (1u << n) - 2 &&
                  batch.ready() == (1u << n) - 2;
        for (unsigned i = 0; i < jobs.size(); ++i) {
            if (i % n && input[i] != output[i]) correct = false;
        }
    }
    source.resume = true;
    source.signal.notify_all();
    lock.unlock();
    auto moved = std::move(batch);
    moved.wait();
    if (batch.ready() || moved.ready() || input != output) return false;
    auto next = pool.begin();
    return correct && !next.ready() && next.publish(jobs.data() + 1, 1, scatter);
}

static bool check_limited_workers() {
    Pool pool(5);
    constexpr unsigned count = 27;
    std::array<unsigned char, count> src{}, dst{};
    std::array<Pool::Segment, count> jobs{};
    for (unsigned i = 0; i < count; ++i) jobs[i] = {&dst[i], &src[i], 1};
    for (unsigned pass = 0; pass < 192; ++pass) {
        const unsigned limit = (pass * 5) % 7;
        if (!pool.limit_idle(limit) || pool.workers() != std::min(limit, 5u)) return false;
        for (unsigned i = 0; i < count; ++i) src[i] = (i + pass) % 255 + 1;
        dst.fill(0);
        auto prev = pool.wake_signals();
        pool.submit(jobs.data(), count);
        if (dst != src || pool.wake_signals() - prev != pool.workers()) return false;
        dst.fill(0);
        prev = pool.wake_signals();
        {
            auto ticket = pool.begin();
            if (ticket.active() != (limit != 0)) return false;
            if (ticket.active() && pool.limit_idle(0)) return false;
            ticket.append(jobs.data(), count, pass % 2 == 0);
        }
        if (dst != src || pool.wake_signals() - prev > pool.workers()) return false;
    }
    return true;
}

// Keep the first down read outstanding. Publishing gate/up must neither
// wait for this read nor expose the incomplete slot to a whole-expert user.
static bool projection_barrier() {
    Pool pool(1);
    constexpr unsigned n = 24;
    std::array<unsigned char, 3 * n> src{}, dst{}, old{}, saved{};
    std::array<Pool::Segment, 3 * n> jobs{};
    BlockingSource source;
    for (unsigned i = 0; i < jobs.size(); ++i) {
        src[i] = i + 1;
        dst[i] = 252;
        jobs[i] = {&dst[i], &src[i], 1};
        jobs[i].evict = &old[i];
        jobs[i].retain = &saved[i];
    }
    jobs[2 * n].source = &source;
    auto ticket = pool.begin();
    if (ticket.pending_down() || ticket.publish_gate_up_first(nullptr, n) ||
        ticket.publish_gate_up_first(jobs.data(), n + 1) ||
        !ticket.publish_gate_up_first(jobs.data(), n)) return false;
    std::unique_lock<std::mutex> lock(source.mutex);
    const bool started = source.signal.wait_for(lock, std::chrono::seconds(5), [&] { return source.running; });
    auto moved = std::move(ticket);
    const bool good = started && !ticket.pending_down() && !moved.ready() &&
            moved.pending_down() == (1u << n) - 1 && !moved.ready() &&
            std::equal(src.begin(), src.begin() + 2 * n, dst.begin());
    source.resume = true;
    source.signal.notify_all();
    lock.unlock();
    moved.wait();
    if (!good || moved.pending_down() || dst != src || saved != src ||
        !std::all_of(old.begin(), old.end(), [](auto x) { return x == 252; })) return false;
    // Untracked and grouped tickets must never inherit the short barrier.
    auto scatter = pool.begin();
    return scatter.publish(jobs.data(), n, true) && !scatter.pending_down();
}

static bool projection_stress() {
    Pool pool(5);
    std::array<unsigned char, 72> src{}, dst{};
    std::array<Pool::Segment, 72> jobs{};
    for (unsigned i = 0; i < jobs.size(); ++i) jobs[i] = {&dst[i], &src[i], 1};
    for (unsigned pass = 0; pass < 1200; ++pass) {
        const unsigned n = 1 + pass % 24;
        if (!pool.limit_idle(1 + pass % 5)) return false;
        dst.fill(0);
        for (unsigned i = 0; i < jobs.size(); ++i) src[i] = (i + pass) % 255 + 1;
        {
            auto ticket = pool.begin();
            if (!ticket.publish_gate_up_first(jobs.data(), n)) return false;
            if (pass % 7) {
                const auto pending = ticket.pending_down();
                if (pending >> n || !std::equal(src.begin(), src.begin() + 2 * n, dst.begin())) return false;
                for (unsigned i = 0; i < n; ++i) {
                    if (!(pending & (1u << i)) && src[2*n+i] != dst[2*n+i]) return false;
                }
            } // Also exercise cancellation before reaching the first barrier.
        }
        if (!std::equal(src.begin(), src.begin() + 3 * n, dst.begin())) return false;
    }
    return true;
}

#if defined(__linux__)
static bool h4_positioned_read() {
    using Reader = mca::llama::MoeH4Reader;
    constexpr size_t bytes = Reader::projection;
    constexpr size_t experts = 7;
    constexpr size_t count = 3 * experts;
    constexpr size_t prefix = 37;
    const unsigned char mask = 0x39;
    std::vector<unsigned char> input(prefix + bytes * count);
    std::vector<unsigned char> out(bytes * count + 1, 0);
    std::vector<unsigned char> expected(out.size(), 0);
    std::unique_ptr<FILE, decltype(&std::fclose)> file(std::tmpfile(), std::fclose);
    if (!file) return false;
    for (size_t i = 0; i < input.size(); ++i) input[i] = (i * 19 + i / bytes) % 251;
    const int fd = fileno(file.get());
    if (std::fwrite(input.data(), 1, input.size(), file.get()) != input.size() ||
        std::fflush(file.get()) || std::fseek(file.get(), 0, SEEK_SET)) return false;
    Reader reader;
    if (reader.configure(-1, input.data(), input.size()) || reader.configure(fd, nullptr, input.size()) ||
        !reader.configure(fd, input.data(), input.size())) return false;
    std::array<Pool::Segment, count> jobs;
    Pool pool(5);
    for (size_t i = 0; i < count; ++i) {
        auto *src = input.data() + prefix + (count - i - 1) * bytes;
        pack(&mask, expected.data() + i * bytes, src, bytes);
        jobs[i] = {out.data() + i * bytes, src, bytes, &mask, pack};
    }
    auto invalid = jobs.front();
    invalid.src = input.data() + input.size() - bytes + 1;
    if (reader.assign(invalid)) return false;
    invalid = jobs.front();
    invalid.bytes--;
    if (reader.assign(invalid)) return false;
    for (auto &job : jobs) if (!reader.assign(job) || reader.assign(job)) return false;
    {
        auto ticket = pool.begin();
        if (!ticket.publish_gate_up_first(jobs.data(), experts)) return false;
        ticket.pending_down();
        if (std::memcmp(out.data(), expected.data(), 2 * experts * bytes)) return false;
    }
    if (out != expected || reader.reads() != count || reader.failures() || std::ftell(file.get()) != 0) return false;
    // Truncate the backing file inside the first projection. Every short read
    // must discard scratch and re-pack the complete original memory segment.
    if (ftruncate(fd, prefix + 77)) return false;
    std::fill(out.begin(), out.end(), 0);
    pool.submit(jobs.data(), jobs.size());
    invalid = jobs.front();
    invalid.source = nullptr;
    return out == expected && reader.failures() == count && !reader.assign(invalid);
}
#endif

int main() {
#if defined(__linux__)
    if (!h4_positioned_read()) {
        std::cerr << "H4 mapped projection transfer failed\n";
        return 9;
    }
    std::cout << "H4 parallel projection reads, gate/up fence and fallback passed\n";
#endif
    if (!projection_barrier() || !projection_stress()) return 6;
    if (!check_limited_workers()) return 5;
    if (!overlap()) return 2;
    for (unsigned part = 0; part < 3; ++part) {
        if (!ready_slots(false, part) || !ready_slots(true, part)) return 4;
    }
    constexpr std::size_t stride = 2053;
    // Exercise the range-hint boundary (48/49) and a non-power-of-two
    // number of disjoint destinations. Seven is coprime to 73.
    constexpr std::size_t slots = 73;
    std::array<unsigned char, stride * slots> input{}, output{}, reference{};
    const unsigned char mask = 0xa5;
    for (unsigned workers : {0u, 1u, 3u, 99u}) {
        if (!queued(workers)) return 3;
        for (int reload = 0; reload < 3; ++reload) {
            Pool pool(workers);
            if (reload == 2) {
                pool.grow_idle(5);
                pool.grow_idle(2); // Never shrink running worker ownership.
            }
            pool.submit(nullptr, 0);
            for (std::size_t iteration = 0; iteration < 256; ++iteration) {
                std::vector<Pool::Segment> jobs;
                for (std::size_t i = 0; i < iteration % (slots + 1); ++i) {
                    const auto slot = (i * 7 + iteration) % slots;
                    const auto src = i * stride;
                    const auto dst = slot * stride + 1;
                    const auto len = stride - 2 - (iteration % 11);
                    std::fill_n(input.data() + src, len, (iteration * 31 + i) % 256);
                    if ((i + iteration) % 2 == 0) {
                        pack(&mask, reference.data() + dst, input.data() + src, len);
                        jobs.push_back({output.data() + dst, input.data() + src, len, &mask, pack});
                    } else {
                        std::copy_n(input.data() + src, len, reference.data() + dst);
                        jobs.push_back({output.data() + dst, input.data() + src, len});
                    }
                }
                pool.submit(jobs.data(), jobs.size());
                // A completed submit may be followed by an empty call and
                // the caller reusing the source buffers immediately.
                pool.submit(nullptr, 0);
                std::fill(input.begin(), input.end(), 0x17);
                if (output != reference) {
                    std::cerr << "Corrupt expert slice or guard at iteration " << iteration << '\n';
                    return 1;
                }
            }
        }
    }
    std::cout << "MoE transfer pool passed serial, parallel, guard and reload checks\n";
    return 0;
}
