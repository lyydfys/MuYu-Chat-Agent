#pragma once

#include <string_view>

namespace mca::llama {
enum class LcoPlacement { generic, hybrid, resident };

inline LcoPlacement lco_placement(std::string_view path, long long bytes, int gpu_layers,
        int cpu_moe, int ubatch, int cache, bool elastic, std::string_view spec) {
    if (bytes != 6819610624LL || gpu_layers != -1 || cpu_moe || ubatch < 1 || ubatch > 32)
        return LcoPlacement::generic;
    const auto file = path.substr(path.find_last_of('/') + 1);
    if (file == "MiniCPM5-15B-A2.5B-Q3_gud-LCO-Hybrid.gguf" && cache == 0 && spec == "none")
        return LcoPlacement::hybrid;
    if (file == "MiniCPM5-15B-A2.5B-Q3_gud-LCO-NPU.gguf" && cache > 4096 && elastic && spec == "draft-dspark")
        return LcoPlacement::resident;
    return LcoPlacement::generic;
}
} // namespace mca::llama

#ifdef MCA_MINICPM_LCO
LLAMA_API llama_model * mca_load_lco(const char *, llama_model_params, mca::llama::LcoPlacement);
#endif
