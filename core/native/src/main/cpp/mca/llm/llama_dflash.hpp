#pragma once

#include "mca/llm/llama_model_loader.hpp"

namespace mca::llm {

// A declaration on the draft takes precedence over legacy card names.
inline bool dflash_mixed_features(const std::string &source, const std::string &name,
                                   const std::string &base) {
    if (!source.empty()) return source == "attn_mix";
    return name == "RadixArk Dflash2" && base == "Qwen4 35B A3B";
}

// The draft borrows the target token embedding. Its context must be released
// before either model. Loading is explicit and cannot choose another model path.
bool load_dflash2(const std::string &target_path, const llama_context_params &target,
                  ggml_backend_dev_t *devices, ModelLoadResult &result);

} // namespace mca::llm
