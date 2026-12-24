#pragma once

#include "mca/llm/llama_model_loader.hpp"

namespace mca::llm {

// A declaration on the draft takes precedence over legacy card names.
inline bool dflash_mixed_features(const std::string &source, const std::string &name,
                                   const std::string &base) {
    if (!source.empty()) return source == "attn_mix";
    return name == "RadixArk Dflash2" && base == "Qwen4 35B A3B";
}

ggml_backend_dev_t nanbeige_preferred_device(const std::string &path, std::uint64_t size);

// The draft borrows the target token embedding. Its context must be released
// before either model. Loading is explicit and cannot choose another model path.
bool load_dflash2(const std::string &target_path, const llama_context_params &target,
                  ggml_backend_dev_t *devices, ModelLoadResult &result);

// Independent self-trained MCA V3 proposal draft. The sibling file is read-only
// and never replaces the target shards or the legacy dflash2.gguf asset.
bool load_v3_draft(const std::string &target_path, ModelLoadResult &result);

} // namespace mca::llm
