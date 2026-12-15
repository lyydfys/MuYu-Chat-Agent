#pragma once

#include "gguf.h"

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>

namespace mca::llama {

// Keep full expert banks, KV and the current layer in the same DSP window.
// Missing support in older backends is safe. Each attempt restores the prior
// thread-local limit even on a failed load or fallback to another backend.
class ExpertMappingScope {
public:
    using SetLimit = std::size_t (*)(std::size_t);
    explicit ExpertMappingScope(SetLimit set, int cache_mib)
        : set_(cache_mib > 0 ? set : nullptr), prior_(set_ ? set_(128u << 20) : 0) {}
    ~ExpertMappingScope() { if (set_) set_(prior_); }
    ExpertMappingScope(const ExpertMappingScope &) = delete;
    ExpertMappingScope &operator=(const ExpertMappingScope &) = delete;
private:
    SetLimit set_;
    std::size_t prior_;
};

// Zero means a single override for every expert. Limit the number of regexes
// we will construct from an untrusted GGUF before the normal model load.
inline int expert_cache_trunk_layers(const gguf_context *meta) {
    if (!meta) return 0;
    const auto arch = gguf_find_key(meta, "general.architecture");
    if (arch < 0 || gguf_get_kv_type(meta, arch) != GGUF_TYPE_STRING) return 0;
    const std::string name = gguf_get_val_str(meta, arch);
    if (name.empty() || name.size() > 128) return 0;
    auto count = [&](const char *suffix) -> std::uint32_t {
        const auto key = gguf_find_key(meta, (name + suffix).c_str());
        if (key < 0 || gguf_get_kv_type(meta, key) != GGUF_TYPE_UINT32) return 0;
        return gguf_get_val_u32(meta, key);
    };
    const auto layers = count(".block_count");
    const auto heads = count(".nextn_predict_layers");
    if (heads == 0 || heads >= layers || layers > 512) return 0;
    return static_cast<int>(layers - heads);
}

inline int expert_cache_trunk_layers(const std::string &path) {
    std::unique_ptr<gguf_context, decltype(&gguf_free)> meta(
        gguf_init_from_file(path.c_str(), {true, nullptr}), gguf_free);
    return expert_cache_trunk_layers(meta.get());
}

} // namespace mca::llama
