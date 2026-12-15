#include "mca/llm/llama_resident_pin.hpp"

#if MCA_WITH_LLAMA_CPP

#include "src/llama-model.h"

#include "ggml-backend.h"

#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#define MCA_RESIDENT_PIN_LOG(...) \
    __android_log_print(ANDROID_LOG_INFO, "mca_resident_pin", __VA_ARGS__)
#else
#define MCA_RESIDENT_PIN_LOG(...) ((void) 0)
#endif

namespace mca {
namespace llama {
namespace {

struct PinnedTensor {
    ggml_tensor * tensor = nullptr;
    void * original_data = nullptr;
    void * anonymous_copy = nullptr;
};

struct PinRecord {
    std::vector<PinnedTensor> tensors;
};

std::mutex g_pin_mutex;
std::map<const llama_model *, PinRecord> g_pins;

bool sidecar_enabled(const std::string & model_path) {
    const auto slash = model_path.find_last_of('/');
    if (slash == std::string::npos || slash == 0) return false;
    const std::string sidecar = model_path.substr(0, slash) + "/mca_resident_pin.on";
    return access(sidecar.c_str(), F_OK) == 0;
}

std::size_t available_bytes() {
    FILE * f = fopen("/proc/meminfo", "r");
    if (f == nullptr) return 0;
    char line[256];
    std::size_t kb = 0;
    while (fgets(line, sizeof(line), f) != nullptr) {
        if (strncmp(line, "MemAvailable:", 13) == 0) {
            kb = strtoul(line + 13, nullptr, 10);
            break;
        }
    }
    fclose(f);
    return kb * 1024;
}

bool is_dense_tensor(const std::string & name) {
    if (name.find("_exps") != std::string::npos) return false;
    if (name.find("per_layer_token_embd") != std::string::npos) return false;
    if (name == "token_embd.weight") return false;
    return true;
}

} // namespace

bool pin_dense_weights(const llama_model * model, const std::string & model_path) {
    if (model == nullptr) return false;
    if (!sidecar_enabled(model_path)) return false;

    const std::size_t avail = available_bytes();
    const std::size_t reserve = (std::size_t) 1200 * 1024 * 1024;
    if (avail <= reserve) return false;
    std::size_t budget = avail - reserve;

    PinRecord record;
    std::size_t pinned = 0;
    for (const auto & entry : llama_internal_get_tensor_map(model)) {
        if (!is_dense_tensor(entry.first)) continue;
        ggml_tensor * t = entry.second;
        if (t == nullptr || t->data == nullptr) continue;
        if (t->buffer != nullptr && !ggml_backend_buffer_is_host(t->buffer)) continue;
        const std::size_t bytes = ggml_nbytes(t);
        if (bytes == 0 || bytes > budget) continue;
        void * copy = malloc(bytes);
        if (copy == nullptr) continue;
        memcpy(copy, t->data, bytes);
        PinnedTensor p;
        p.tensor = t;
        p.original_data = t->data;
        p.anonymous_copy = copy;
        t->data = copy;
        record.tensors.push_back(p);
        pinned += bytes;
        budget -= bytes;
    }

    if (record.tensors.empty()) return false;
    MCA_RESIDENT_PIN_LOG("pinned %zu dense tensors, %.2f GiB into anonymous memory",
                         record.tensors.size(), (double) pinned / (1024.0 * 1024.0 * 1024.0));
    std::lock_guard<std::mutex> lock(g_pin_mutex);
    g_pins[model] = std::move(record);
    return true;
}

void release_resident_pin(const llama_model * model) {
    std::lock_guard<std::mutex> lock(g_pin_mutex);
    const auto it = g_pins.find(model);
    if (it == g_pins.end()) return;
    for (auto & p : it->second.tensors) {
        if (p.tensor != nullptr) p.tensor->data = p.original_data;
        free(p.anonymous_copy);
    }
    g_pins.erase(it);
}

} // namespace llama
} // namespace mca

#endif // MCA_WITH_LLAMA_CPP
