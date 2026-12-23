#include "moe_tile_layout.hpp"
#include <cstdio>
#include <vector>

extern "C" int mcaq_pack(unsigned, const void *, void *, size_t);

// Three distinct inputs exercise both K widths and every block lane.
// Write raw bytes so the host can compare against its own HTP codec.
int main() {
    using L = mca::llama::MoeTileLayout;
    std::vector<uint8_t> src(L::stride), dst(L::stride);
    for (unsigned p = 0; p < 3; ++p) {
        for (unsigned i = 0; i < L::stride; ++i)
            src[i] = uint8_t(i * 41u + (i >> 6) + p * 151u + (i >> 13));
        for (unsigned i = 0; i < L::stride; i += 84) {
            src[i+81] &= 0x3f;
            src[i+83] &= 0x3f;
        }
        if (!mcaq_pack(p, src.data(), dst.data(), src.size()) ||
            fwrite(dst.data(), 1, dst.size(), stdout) != dst.size()) return 1;
    }
    if (mcaq_pack(3, src.data(), dst.data(), src.size()) ||
        mcaq_pack(0, src.data(), dst.data(), src.size()-1)) return 2;
    return 0;
}
