#include "gguf.h"
#include "htp-repack.h"
#include "moe_tile_layout.hpp"
#include <algorithm>
#include <array>
#include <memory>
#include <vector>

#ifdef _WIN32
#define MCAQ_API extern "C" __declspec(dllexport)
#else
#define MCAQ_API extern "C" __attribute__((visibility("default")))
#endif

using L = mca::llama::MoeTileLayout;

// Offsets in layer, projection order. No ABI dependency on the ggml_tensor struct in Python.
MCAQ_API int mcaq_offsets(const char *file, uint64_t *offsets, size_t count) {
    if (!file || !offsets || count != L::layers * L::parts) return 0;
    std::unique_ptr<gguf_context, decltype(&gguf_free)> model(
        gguf_init_from_file(file, {true, nullptr}), gguf_free);
    if (!model || gguf_get_n_tensors(model.get()) != 911) return 0;
    for (unsigned i = 0; i < count; ++i) {
        const auto part = i % L::parts;
        const auto id = gguf_find_tensor(model.get(), L::name(i / L::parts, part).c_str());
        if (id < 0 || gguf_get_tensor_type(model.get(), id) != GGML_TYPE_Q2_K) return 0;
        const auto *ne = gguf_get_tensor_ne(model.get(), id);
        if (ne[0] != L::width(part) || ne[1] != L::rows(part) || ne[2] != L::experts ||
            ne[3] != 1 || gguf_get_tensor_size(model.get(), id) != L::stride * L::experts) return 0;
        offsets[i] = gguf_get_data_offset(model.get()) + gguf_get_tensor_offset(model.get(), id);
    }
    return 1;
}

// Stateless, one whole projection per call. Reject before emitting on any inverse mismatch.
MCAQ_API int mcaq_pack(unsigned part, const void *src, void *dst, size_t bytes) {
    if (!src || !dst || src == dst || part >= L::parts || bytes != L::stride) return 0;
    ggml_tensor bank{};
    bank.type = GGML_TYPE_Q2_K;
    bank.ne[0] = L::width(part);
    bank.ne[1] = L::rows(part);
    bank.ne[2] = L::experts;
    bank.ne[3] = 1;
    bank.nb[0] = ggml_type_size(bank.type);
    bank.nb[1] = ggml_row_size(bank.type, bank.ne[0]);
    bank.nb[2] = L::stride;
    bank.nb[3] = L::stride * L::experts;
    ggml_set_name(&bank, "moe_cache.hvx5.storage");
    if (!htp_expert_cache_bank(&bank)) return 0;
    htp_pack_expert_tiles(&bank, dst, src, bytes);
    bank.data = dst;
    bank.ne[2] = 1;
    bank.nb[3] = L::stride;
    thread_local std::array<uint8_t, L::stride> restored;
    htp_unpack_tensor_tiled(restored.data(), &bank, 0, bytes);
    return std::memcmp(src, restored.data(), bytes) == 0;
}
