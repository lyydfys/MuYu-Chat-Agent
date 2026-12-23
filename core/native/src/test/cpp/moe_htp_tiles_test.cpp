// Also run on Android arm64 to exercise the NEON implementation.
#include "htp-repack.h"

#include <algorithm>
#include <cstdio>
#include <random>
#include <vector>

static bool verify(ggml_type type, int width, int rows, int experts, bool stream = false, size_t skew = 0) {
    ggml_tensor bank{};
    bank.type = type;
    bank.ne[0] = width;
    bank.ne[1] = rows;
    bank.ne[2] = experts + 1;
    bank.ne[3] = 1;
    bank.nb[0] = ggml_type_size(type);
    bank.nb[1] = ggml_row_size(type, width);
    bank.nb[2] = rows * bank.nb[1];
    bank.nb[3] = bank.ne[2] * bank.nb[2];
    ggml_set_name(&bank, stream ? "moe_cache.hvx5.0" : "moe_cache.0.blk.0.ffn_up_exps.weight");
    if (!htp_expert_cache_bank(&bank)) return false;
    ggml_tensor view = bank;
    view.view_src = &bank;
    view.ne[2]--;
    view.nb[3] = experts * view.nb[2];
    if (!htp_expert_cache_view(&view)) return false;
    view.view_offs = view.nb[2];
    if (htp_expert_cache_view(&view)) return false;
    view.view_src = nullptr;
    view.view_offs = 0;

    const size_t guard = 128 + skew;
    const size_t bytes = view.nb[3];
    std::vector<uint8_t> raw(bytes), reference(bytes + 2 * guard, 0xa5), packed(reference);
    std::mt19937 random(1234);
    for (auto & v : raw) v = static_cast<uint8_t>(random());
    view.data = reference.data() + guard;
    htp_repack_tensor_tiled(&view, raw.data(), bytes);
    htp_pack_expert_tiles(&bank, packed.data() + guard, raw.data(), bytes);
    if (reference != packed) {
        const auto mismatch = std::mismatch(reference.begin(), reference.end(), packed.begin());
        std::fprintf(stderr, "Mismatch %s %dx%dx%d at %td\n", ggml_type_name(type), width, rows,
                     experts, mismatch.first - reference.begin());
        return false;
    }
    std::fill(raw.begin(), raw.end(), 0);
    htp_pack_expert_tiles(&bank, packed.data() + guard, raw.data(), bytes);
    htp_repack_tensor_tiled(&view, raw.data(), bytes);
    return reference == packed;
}

static bool rejects_unsupported_layout(ggml_type type, int width, int rows) {
    ggml_tensor bank{};
    bank.type = type;
    bank.ne[0] = width;
    bank.ne[1] = rows;
    bank.ne[2] = 2;
    bank.ne[3] = 1;
    bank.nb[0] = ggml_type_size(type);
    bank.nb[1] = ggml_row_size(type, width);
    bank.nb[2] = rows * bank.nb[1];
    bank.nb[3] = bank.ne[2] * bank.nb[2];
    ggml_set_name(&bank, "moe_cache.0.blk.0.ffn_up_exps.weight");
    if (htp_expert_cache_layout(&bank) || htp_expert_cache_bank(&bank)) {
        std::fprintf(stderr, "Unsupported expert layout accepted: %s %dx%d\n",
                     ggml_type_name(type), width, rows);
        return false;
    }
    return true;
}

int main() {
    for (auto type : {GGML_TYPE_Q2_K, GGML_TYPE_IQ2_XXS, GGML_TYPE_Q4_0}) {
        if (!verify(type, 256, 32, 1) || !verify(type, 2048, 512, 3) ||
            !verify(type, 512, 2048, 2) || !verify(type, 768, 96, 4)) return 1;
    }
    // Exercise aligned 8-row streaming and the misaligned 4-row fallback
    // with the same reference packer and guard bytes on both sides.
    for (size_t skew : {0u, 4u}) {
        if (!verify(GGML_TYPE_Q2_K, 256, 32, 1, true, skew) ||
            !verify(GGML_TYPE_Q2_K, 2048, 512, 3, true, skew) ||
            !verify(GGML_TYPE_Q2_K, 512, 2048, 2, true, skew) ||
            !verify(GGML_TYPE_Q2_K, 768, 96, 4, true, skew)) return 1;
    }
    if (!rejects_unsupported_layout(GGML_TYPE_Q4_0, 2048, 31) ||
        !rejects_unsupported_layout(GGML_TYPE_Q4_0, 2016, 512)) return 1;
    std::puts("Expert tiles match ggml byte-for-byte, including slot reuse and guards");
    return 0;
}
