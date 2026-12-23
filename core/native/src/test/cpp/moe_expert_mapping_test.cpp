#include "../../main/cpp/mca/llm/moe_expert_mapping.hpp"
#include "../../main/cpp/mca/llm/moe_cache_budget.hpp"

#include <cstdio>
#include <limits>

int main() {
    using mca::llama::expert_budget_mib;
    using mca::llama::smaller_expert_budget;
    using mca::llama::plan_expert_budget;
    const auto full = plan_expert_budget(7168, true, true, 8500, 3200, 16384, true);
    const auto legacy = plan_expert_budget(7168, true, false, 8500, 3200, 16384, true);
    const auto fixed = plan_expert_budget(4096, false, true, 128, 3200, 16384, true);
    const auto low = plan_expert_budget(8192, true, true, 256, 3200, 16384, true);
    if (full.base_mib != 1734 || full.ceiling_mib != 7168 || !full.paging) return 30;
    if ((full.base_mib << 20) / (3 * 344064) - 1 != 1760) return 31;
    if (legacy.base_mib != 2432 || legacy.ceiling_mib != 4096 || legacy.paging) return 32;
    if (fixed.base_mib != 4096 || fixed.ceiling_mib != 4096 || fixed.paging) return 33;
    if (low.base_mib != 320 || low.ceiling_mib != 8192 || !low.paging) return 34;
    if (expert_budget_mib(0, 7000, 3200, 16384, false) != 0) return 20;
    if (expert_budget_mib(256, 512, 3200, 16384, true) != 256) return 21;
    if (expert_budget_mib(4096, 8000, 3200, 16384, false) != 2432) return 22;
    if (expert_budget_mib(2304, 8000, 3200, 16384, true) != 2304) return 23;
    if (expert_budget_mib(4096, 4096, 3200, 16384, true) != 1408) return 24;
    if (expert_budget_mib(4096, 4096, 3200, 16384, false) != 2048) return 25;
    if (expert_budget_mib(1904, 0, 0, 16384, true) != 1904) return 26;
    for (int n = 4096; n > 0; n = smaller_expert_budget(n)) {
        if (smaller_expert_budget(n) >= n) return 27;
    }
    using Scope = mca::llama::ExpertMappingScope;
    static std::size_t limit = 17;
    const auto set = [](std::size_t value) {
        const auto previous = limit;
        limit = value;
        return previous;
    };
    {
        Scope fallback(set, 0);
        Scope legacy(nullptr, 1904);
        if (limit != 17) return 10;
    }
    try {
        Scope model(set, 1904);
        if (limit != (128u << 20)) return 11;
        { Scope nested(set, 1904); }
        if (limit != (128u << 20)) return 12;
        throw 1;
    } catch (int) {
        if (limit != 17) return 13;
    }
    using mca::llama::expert_cache_trunk_layers;
    std::unique_ptr<gguf_context, decltype(&gguf_free)> ctx(gguf_init_empty(), gguf_free);
    auto *meta = ctx.get();
    if (!meta || expert_cache_trunk_layers(meta) != 0) return 1;
    gguf_set_val_str(meta, "general.architecture", "testmodel");
    gguf_set_val_u32(meta, "testmodel.block_count", 41);
    if (expert_cache_trunk_layers(meta) != 0) return 2;
    gguf_set_val_u32(meta, "testmodel.nextn_predict_layers", 1);
    if (expert_cache_trunk_layers(meta) != 40) return 3;
    gguf_set_val_u32(meta, "testmodel.nextn_predict_layers", 3);
    if (expert_cache_trunk_layers(meta) != 38) return 4;
    gguf_set_val_u32(meta, "testmodel.nextn_predict_layers", 41);
    if (expert_cache_trunk_layers(meta) != 0) return 5;
    gguf_set_val_u32(meta, "testmodel.nextn_predict_layers", 42);
    if (expert_cache_trunk_layers(meta) != 0) return 6;
    gguf_set_val_u32(meta, "testmodel.block_count", std::numeric_limits<std::uint32_t>::max());
    if (expert_cache_trunk_layers(meta) != 0) return 7;
    gguf_set_val_str(meta, "testmodel.block_count", "48");
    if (expert_cache_trunk_layers(meta) != 0) return 8;
    gguf_set_val_u32(meta, "general.architecture", 123);
    if (expert_cache_trunk_layers(meta) != 0) return 9;
    return 0;
}
