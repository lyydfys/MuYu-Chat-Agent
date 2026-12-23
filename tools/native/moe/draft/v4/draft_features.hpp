#pragma once

#include "src/llama-ext.h"

#include <iostream>
#include <stdexcept>
#include <string>

inline void select_prefix_features(llama_context * target, bool mixed) {
    llama_set_layer_inp_attn_mix(target, mixed);
    std::cerr << "MCA_V4_FEATURES=" << (mixed ? "attn_mix" : "stream_mean") << std::endl;
}

// Match the MCA DFlash2 reader before the first prefill. The target is shared
// only within this benchmark process, which loads exactly one draft.
inline void select_features(llama_context * target, const llama_model * draft) {
    auto metadata = [draft](const char * key) {
        char buf[256] = {};
        const int n = llama_model_meta_val_str(draft, key, buf, sizeof(buf));
        if (n >= int(sizeof(buf))) throw std::runtime_error("oversized feature metadata");
        return n < 0 ? std::string() : std::string(buf);
    };
    const auto source = metadata("dflash.target.feature_source");
    const bool mixed = source.empty()
        ? metadata("general.name") == "RadixArk Dflash2" && metadata("general.base_model.0.name") == "Qwen4 35B A3B"
        : source == "attn_mix";
    select_prefix_features(target, mixed);
}
