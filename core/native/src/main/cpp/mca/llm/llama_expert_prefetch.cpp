#include "mca/llm/llama_expert_prefetch.hpp"

#if MCA_WITH_LLAMA_CPP

#include "src/llama-model.h"
#include "moe_transfer_pool.hpp"

#include "ggml-backend.h"

#include <sys/mman.h>
#include <unistd.h>

#include <algorithm>
#include <cstdint>
#include <map>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#define MCA_EXPERT_PREFETCH_LOG(...) \
    __android_log_print(ANDROID_LOG_INFO, "mca_expert_prefetch", __VA_ARGS__)
#else
#define MCA_EXPERT_PREFETCH_LOG(...) ((void) 0)
#endif

namespace mca {
namespace llama {
namespace {

struct ExpertLayerTensors {
    ggml_tensor * gate = nullptr;
    ggml_tensor * up   = nullptr;
    ggml_tensor * down = nullptr;

    bool complete() const { return gate != nullptr && up != nullptr && down != nullptr; }
};

// blk.<layer>.ffn_gate_exps.weight / ffn_up_exps / ffn_down_exps
bool parse_expert_tensor_name(const std::string & name, int & layer, int & kind) {
    static const char * kSuffixes[3] = {
            ".ffn_gate_exps.weight",
            ".ffn_up_exps.weight",
            ".ffn_down_exps.weight",
    };
    for (int candidate = 0; candidate < 3; ++candidate) {
        const std::string suffix = kSuffixes[candidate];
        if (name.size() <= suffix.size()) continue;
        if (name.compare(name.size() - suffix.size(), suffix.size(), suffix) != 0) continue;
        const std::string prefix = name.substr(0, name.size() - suffix.size());
        if (prefix.rfind("blk.", 0) != 0) return false;
        const std::string digits = prefix.substr(4);
        if (digits.empty()) return false;
        int parsed = 0;
        for (const char c : digits) {
            if (c < '0' || c > '9') return false;
            parsed = parsed * 10 + (c - '0');
            if (parsed > 100000) return false;
        }
        layer = parsed;
        kind = candidate;
        return true;
    }
    return false;
}

void prefetch_expert_slice(ggml_tensor * weight, int32_t expert) {
    if (weight == nullptr || weight->data == nullptr) return;
    if (expert < 0 || expert >= weight->ne[2]) return;
    if (weight->buffer != nullptr && !ggml_backend_buffer_is_host(weight->buffer)) return;

    const std::size_t stride = (std::size_t) weight->nb[2];
    if (stride == 0) return;

    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) return;

    const std::uintptr_t base = reinterpret_cast<std::uintptr_t>(weight->data) +
                                (std::size_t) expert * stride;
    const std::uintptr_t mask = (std::uintptr_t) page_size - 1;
    const std::uintptr_t begin = base & ~mask;
    const std::uintptr_t end = (base + stride + mask) & ~mask;
    if (end > begin) {
        (void) madvise(reinterpret_cast<void *>(begin), end - begin, MADV_WILLNEED);
    }
}

} // namespace

struct ExpertPrefetchState {
    std::vector<ExpertLayerTensors> layers;
    int n_expert = 0;
    int n_expert_used = 0;
    std::size_t next_layer = 0;
    std::uint64_t prefetched_rows = 0;
    std::uint64_t prefetched_steps = 0;
};

std::string incompatible_expert_layout(const llama_model *model, ExpertLayoutCheck supported) {
    if (!supported) return "HTP expert layout support is unavailable in the loaded backend.";
    const auto count = std::min(model->layers.size(), static_cast<size_t>(llama_model_n_layer(model)));
    size_t routed = 0;
    for (size_t il = 0; il < count; ++il) {
        const auto &l = model->layers[il];
        for (const auto *w : {l.ffn_gate_exps, l.ffn_up_exps, l.ffn_gate_up_exps, l.ffn_down_exps}) {
            if (!w || !w->buffer || !ggml_backend_buffer_is_host(w->buffer)) continue;
            if (!supported(w)) {
                return std::string("HTP expert cache cannot pack ") + w->name + " (" + ggml_type_name(w->type) + ").";
            }
            ++routed;
        }
    }
    return routed == 0 ? "No mapped expert tensors in the loaded model." : "";
}

std::shared_ptr<ExpertPrefetchState> create_expert_prefetch_state(const llama_model * model, bool mapped) {
    if (model == nullptr) return nullptr;
    if (model->hparams.n_expert == 0) return nullptr;
    const int n_expert_used = (int) model->hparams.n_expert_used_max();
    if (n_expert_used <= 0) return nullptr;

    std::map<int, ExpertLayerTensors> by_layer;
    for (const auto & entry : llama_internal_get_tensor_map(model)) {
        int layer = 0;
        int kind = 0;
        if (!parse_expert_tensor_name(entry.first, layer, kind)) continue;
        ExpertLayerTensors & slot = by_layer[layer];
        if (kind == 0) {
            slot.gate = entry.second;
        } else if (kind == 1) {
            slot.up = entry.second;
        } else {
            slot.down = entry.second;
        }
    }

    auto state = std::make_shared<ExpertPrefetchState>();
    state->n_expert = (int) model->hparams.n_expert;
    state->n_expert_used = std::min(n_expert_used, state->n_expert);
    state->layers.reserve(by_layer.size());
    for (const auto & item : by_layer) {
        // A block without all three expert tensors would shift every later
        // layer index, so drop the whole hook instead of prefetching the wrong
        // layer.
        if (!item.second.complete()) return nullptr;
        state->layers.push_back(item.second);
    }
    if (state->layers.empty()) return nullptr;
    if (mapped) {
        for (const auto &layer : state->layers) {
            for (const auto *w : {layer.gate, layer.up, layer.down}) {
                if (w->buffer && ggml_backend_buffer_is_host(w->buffer)) {
                    MoeTransferPool::advise(w->data, ggml_nbytes(w), false);
                }
            }
        }
    }
    MCA_EXPERT_PREFETCH_LOG("enabled: layers=%zu n_expert=%d n_expert_used=%d",
                            state->layers.size(), state->n_expert, state->n_expert_used);
    return state;
}

bool expert_prefetch_eval_callback(ggml_tensor * tensor, bool ask, void * user_data) {
    auto * state = static_cast<ExpertPrefetchState *>(user_data);
    if (tensor == nullptr || state == nullptr || state->layers.empty()) return false;
    if (tensor->op != GGML_OP_ARGSORT) return false;
    if (tensor->type != GGML_TYPE_I32) return false;
    // Prefill sorts every prompt token at once; splitting the graph there would
    // cost far more than the prefetch saves.
    if (tensor->ne[1] != 1) return false;
    if (tensor->ne[0] != (int64_t) state->n_expert) return false;

    if (ask) return true;

    if (tensor->buffer != nullptr && !ggml_backend_buffer_is_host(tensor->buffer)) return true;
    const auto * ids = static_cast<const int32_t *>(tensor->data);
    if (ids != nullptr) {
        const ExpertLayerTensors & layer = state->layers[state->next_layer % state->layers.size()];
        const int count = std::min<int>(state->n_expert_used, (int) tensor->ne[0]);
        for (int i = 0; i < count; ++i) {
            prefetch_expert_slice(layer.gate, ids[i]);
            prefetch_expert_slice(layer.up, ids[i]);
            prefetch_expert_slice(layer.down, ids[i]);
            state->prefetched_rows += 3;
        }
    }
    state->next_layer++;
    state->prefetched_steps++;
    return true;
}

namespace {

std::mutex g_registry_mutex;
std::unordered_map<const llama_context *, std::shared_ptr<ExpertPrefetchState>> g_registry;

} // namespace

void install_expert_prefetch(llama_context * context, std::shared_ptr<ExpertPrefetchState> state) {
    if (context == nullptr || !state) return;
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    g_registry[context] = std::move(state);
}

void release_expert_prefetch(llama_context * context) {
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    g_registry.erase(context);
}

void expert_prefetch_begin_step(llama_context * context) {
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    const auto it = g_registry.find(context);
    if (it == g_registry.end()) return;
    it->second->next_layer = 0;
}

} // namespace llama
} // namespace mca

#endif // MCA_WITH_LLAMA_CPP
