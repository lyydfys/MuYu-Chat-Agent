#pragma once

#include <algorithm>

namespace mca::llama {

// Cache layout support is a per-layer optimization decision. An unsupported
// tensor must leave its layer on the original expert-weight path.
template <typename Experts, typename CheckLayout>
bool moe_layer_cache_layout_supported(const Experts &experts, CheckLayout check_layout) {
    return !experts.empty() && std::all_of(experts.begin(), experts.end(),
            [check_layout](const auto *expert) { return check_layout(expert); });
}

} // namespace mca::llama
