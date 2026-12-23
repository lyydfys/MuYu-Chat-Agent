#include "../../main/cpp/mca/llm/moe_t3_prefill.hpp"

#include <array>
#include <iostream>

using namespace mca::llama;

static void pack(const void *, void *dst, const void *src, size_t bytes) {
    std::memcpy(dst, src, bytes);
}

int main() {
    MoeTransferPool pool(2), unavailable(0);
    MoeT3Prefill prefill;
    if (prefill.configure(false, 40, pool) || prefill.configure(true, 39, pool) ||
        prefill.configure(true, 40, unavailable) || prefill.use(32, 0, 1, false)) return 1;
    if (!prefill.configure(true, 40, pool)) return 2;

    constexpr size_t stride = MoeTileLayout::stride;
    std::vector<unsigned char> data(3 * stride), output(data.size());
    for (size_t i = 0; i < data.size(); ++i) data[i] = static_cast<unsigned char>(i % 251);
    std::array<MoeTransferPool::Segment, 3> jobs{};
    for (size_t i = 0; i < jobs.size(); ++i) {
        const size_t offset = (2 - i) * stride;
        jobs[i] = {output.data() + offset, data.data() + offset, stride, &stride, pack};
    }
    // Reuse the same context across prompt / verification / prompt.
    for (unsigned turn = 1; turn <= 2; ++turn) {
        std::fill(output.begin(), output.end(), 0);
        if (!prefill.use(32, turn - 1, 1, false)) return 3;
        prefill.bulk(pool, jobs.data(), 3, 1, true);
        if (data != output || prefill.stats().batches != turn ||
            prefill.stats().bytes != turn * data.size()) return 4;
        if (prefill.use(8, 1, 1, false) || prefill.use(16, 16, 1, false) ||
            prefill.use(32, 0, 0, false) || prefill.use(32, 0, 1, true)) return 5;
    }
    // Incomplete plan and reduced worker budget must still complete the copies.
    std::fill(output.begin(), output.end(), 0);
    prefill.bulk(pool, jobs.data(), 2, 1, true);
    if (std::memcmp(output.data(), data.data(), 2 * stride) || prefill.stats().fallback != 1) return 6;
    MoeT3Prefill h4;
    if (h4.configure(true, 40, pool, true) || !h4.configure(true, 27, pool, true)) return 9;
    h4.bulk(pool, jobs.data(), 3, 1, true);
    if (h4.stats().fallback != 1 || h4.stats().batches) return 10;
    constexpr size_t h4_bytes = 589824;
    std::vector<unsigned char> raw(3 * h4_bytes), tiled(raw.size());
    for (size_t i = 0; i < raw.size(); ++i) raw[i] = static_cast<unsigned char>(i % 239);
    auto h4_jobs = jobs;
    for (size_t i = 0; i < h4_jobs.size(); ++i) {
        h4_jobs[i] = {tiled.data() + i*h4_bytes, raw.data() + i*h4_bytes, h4_bytes, &h4_bytes, pack};
    }
    h4.bulk(pool, h4_jobs.data(), 3, 1, h4.use(32, 1, 1, false));
    if (tiled != raw || h4.stats().bytes != raw.size() || h4.stats().batches != 1 ||
        h4.use(8, 8, 1, false) || h4.use(16, 16, 1, false)) return 11;
    if (!pool.limit_idle(0)) return 7;
    prefill.bulk(pool, jobs.data(), 3, 1, true);
    if (data != output || prefill.stats().fallback != 2 || prefill.stats().batches != 2) return 8;
    std::cout << "PASS: T3 eligibility, repeated prompts, verification, partial and serial fallback\n";
}
