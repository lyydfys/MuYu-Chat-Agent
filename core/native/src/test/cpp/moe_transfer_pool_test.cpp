#include "../../main/cpp/mca/llm/moe_transfer_pool.hpp"

#include <algorithm>
#include <array>
#include <iostream>

static void pack(const void *layout, void *dst, const void *src, std::size_t bytes) {
    const auto mask = *static_cast<const unsigned char *>(layout);
    const auto *in = static_cast<const unsigned char *>(src);
    auto *out = static_cast<unsigned char *>(dst);
    for (std::size_t j = 0; j < bytes; ++j) out[j] = in[j] ^ mask;
}

int main() {
    using Pool = mca::llama::MoeTransferPool;
    constexpr std::size_t stride = 2053;
    // Exercise the range-hint boundary (48/49) and a non-power-of-two
    // number of disjoint destinations. Seven is coprime to 73.
    constexpr std::size_t slots = 73;
    std::array<unsigned char, stride * slots> input{}, output{}, reference{};
    const unsigned char mask = 0xa5;
    for (unsigned workers : {0u, 1u, 3u, 99u}) {
        for (int reload = 0; reload < 3; ++reload) {
            Pool pool(workers);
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
