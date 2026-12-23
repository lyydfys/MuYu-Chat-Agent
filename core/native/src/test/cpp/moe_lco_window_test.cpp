#include "../../main/cpp/mca/llm/moe_lco_window.hpp"
#include "../../main/cpp/mca/llm/minicpm_lco.hpp"

#include <array>
#include <cstdlib>
#include <cstdio>
#include <cstring>
#include <vector>

namespace win = mca::llama::lco_window;

static void require(bool valid) {
    if (!valid) {
        std::fputs("LCO window check failed\n", stderr);
        std::exit(1);
    }
}

int main(int argc, char ** argv) {
    using mca::llama::LcoPlacement;
    using mca::llama::lco_placement;
    constexpr auto hybrid = "/models/MiniCPM5-15B-A2.5B-Q3_gud-LCO-Hybrid.gguf";
    constexpr auto npu = "/models/MiniCPM5-15B-A2.5B-Q3_gud-LCO-NPU.gguf";
    constexpr auto bytes = 6819610624LL;
    require(lco_placement(hybrid, bytes, -1, 0, 32, 0, false, "none") == LcoPlacement::hybrid);
    require(lco_placement(npu, bytes, -1, 0, 32, 6144, true, "draft-dspark") == LcoPlacement::resident);
    require(lco_placement(npu, bytes, -1, 0, 32, 6144, true, "none") == LcoPlacement::generic);
    require(lco_placement(npu, bytes, -1, 0, 32, 6144, false, "draft-dspark") == LcoPlacement::generic);
    require(lco_placement(hybrid, bytes, 0, 0, 32, 0, false, "none") == LcoPlacement::generic);
    require(lco_placement(hybrid, bytes, -1, 0, 64, 0, false, "none") == LcoPlacement::generic);
    require(lco_placement(hybrid, bytes - 1, -1, 0, 32, 0, false, "none") == LcoPlacement::generic);
    static_assert(win::stride == 1351680);
    static_assert(win::max_bytes > (std::uint64_t{1} << 32));
    require(win::budget(3072, 16000, 16384, true) == 0);
    require(win::budget(8192, 0, 16384, false) == 0);
    require(win::budget(8192, 16000, 32768, false) == 0);
    constexpr int minimum = int((5 * win::bank_bytes + win::mib - 1) / win::mib);
    require(win::budget(8192, 2688 + minimum - 1, 16384, true) == 0);
    require(win::budget(8192, 2688 + minimum, 16384, true) == minimum);
    require(win::budget(4096, 6784, 16384, true) == 0);
    require(win::budget(8192, 6784, 16384, true) == 4096);
    require(win::plan(4096 * win::mib).resident == 15);
    const int full = win::budget(8192, 16000, 16384, true);
    require(win::plan(full * win::mib).resident == 27);
    require(win::plan(win::max_bytes - 1).resident < 27);
    for (int available = 0; available <= 16384; ++available) {
        const int cap = win::budget(7168, available, 16384, true);
        if (!cap) continue;
        require(cap + 2688 <= available && cap <= 7168);
        auto plan = win::plan(cap * win::mib);
        require(plan.resident > 0 && plan.resident <= 27);
        require(plan.resident * win::bank_bytes + plan.shared <= cap * win::mib);
        if (plan.resident < 27) {
            require(plan.shared >= 4 * win::bank_bytes);
            require(plan.shared < 5 * win::bank_bytes);
        } else require(!plan.shared);
    }

    std::array<std::array<bool, 160>, 3> seen{};
    int writes = 0;
    require(!win::populate([&] { return writes == 117; },
            [&](int, size_t, size_t, size_t) { ++writes; }));
    require(writes == 117);
    // Optional input is a complete set of 16 interleaved LES1 experts.
    std::vector<unsigned char> raw, copy;
    if (argc == 2) {
        raw.resize(16 * win::stride);
        copy.resize(raw.size());
        auto * f = std::fopen(argv[1], "rb");
        require(f && std::fread(raw.data(), 1, raw.size(), f) == raw.size());
        require(std::fgetc(f) == EOF);
        std::fclose(f);
    }
    require(win::populate([] { return false; },
        [&](int part, size_t from, size_t to, size_t bytes) {
            const auto expert = to / win::plane;
            require(expert < 160 && part >= 0 && part < 3 && !seen[part][expert]);
            seen[part][expert] = true;
            require(bytes == 450560 && from == 1351680 * expert && to == 450560 * expert);
            require(from + (part + 1) * bytes <= win::stride * 160);
            if (!raw.empty() && expert < 16)
                std::memcpy(copy.data() + part * 16 * bytes + to, raw.data() + part * bytes + from, bytes);
        }));
    for (const auto & part : seen) for (bool done : part) require(done);
    for (size_t i = 0; i < raw.size(); ++i) {
        const size_t block = i / 450560;
        require(raw[i] == copy[(block % 3 * 16 + block / 3) * 450560 + i % 450560]);
    }
    std::printf("PASS budget sweep, cancellation, 480 offsets, %zu reference bytes, full=%d MiB\n",
                raw.size(), full);
}
