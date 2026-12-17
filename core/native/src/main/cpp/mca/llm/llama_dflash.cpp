#include "mca/llm/llama_dflash.hpp"

#include <cstdio>
#include <fcntl.h>
#include <memory>
#include <sys/stat.h>
#include <unistd.h>

#include "gguf.h"
#include "src/llama-ext.h"

namespace mca::llm {
namespace {

using File = std::unique_ptr<FILE, decltype(&std::fclose)>;

File open_sibling(const std::string &path) {
    const size_t slash = path.rfind('/');
    const std::string sibling = path.substr(0, slash + 1) + "dflash2.gguf";
    File file(nullptr, std::fclose);
    if (slash == std::string::npos || sibling == path) return file;
    const int fd = open(sibling.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return file;
    struct stat st{};
    if (fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_size >= 24) {
        file.reset(fdopen(fd, "rb"));
    }
    if (!file) close(fd);
    return file;
}

bool validate_header(FILE *file, const ModelLoadResult &target, bool &mixed) {
    std::unique_ptr<gguf_context, decltype(&gguf_free)> header(
            gguf_init_from_file_ptr(file, {true, nullptr}), gguf_free);
    if (!header || std::fseek(file, 0, SEEK_SET) != 0) return false;
    auto *h = header.get();
    auto uint_value = [h](const char *name) -> uint32_t {
        const auto i = gguf_find_key(h, name);
        if (i < 0 || gguf_get_kv_type(h, i) != GGUF_TYPE_UINT32) return 0;
        return gguf_get_val_u32(h, i);
    };
    const auto arch = gguf_find_key(h, "general.architecture");
    const auto layers = gguf_find_key(h, "dflash.target_layers");
    const auto block = uint_value("dflash.block_size");
    const uint64_t k = uint_value("dflash.selector_top_k");
    // DSpark (DSPARK variant) reuses the dflash container without the DFlash2 sparse
    // selector: it carries a confidence head and a Markov head instead.
    const bool dspark = k == 0;
    const uint32_t width = llama_model_n_embd(target.model);
    if (arch < 0 || gguf_get_kv_type(h, arch) != GGUF_TYPE_STRING ||
        std::string(gguf_get_val_str(h, arch)) != "dflash" ||
        uint_value("dflash.embedding_length") != width ||
        block <= static_cast<uint32_t>(target.effective_config.spec_draft_n_max) ||
        (!dspark && (!k || k > width || k * (k + 1) > width ||
                     gguf_find_tensor(h, "selector_hidden.weight") < 0)) ||
        layers < 0 || gguf_get_kv_type(h, layers) != GGUF_TYPE_ARRAY ||
        gguf_get_arr_type(h, layers) != GGUF_TYPE_INT32) return false;
    const auto count = gguf_get_arr_n(h, layers);
    const int depth = llama_model_n_layer(target.model);
    const auto *ids = static_cast<const int32_t *>(gguf_get_arr_data(h, layers));
    if (depth <= 0 || !count || count > static_cast<size_t>(depth) || !ids) return false;
    for (size_t i = 0; i < count; ++i) {
        if (ids[i] < 0 || ids[i] >= depth) return false;
        for (size_t j = 0; j < i; ++j) if (ids[i] == ids[j]) return false;
    }
    auto metadata = [h](const char *key) -> std::string {
        const auto i = gguf_find_key(h, key);
        return i >= 0 && gguf_get_kv_type(h, i) == GGUF_TYPE_STRING ? gguf_get_val_str(h, i) : "";
    };
    mixed = dflash_mixed_features(metadata("dflash.target.feature_source"),
                                   metadata("general.name"), metadata("general.base_model.0.name"));
    return true;
}

} // namespace

bool load_dflash2(const std::string &target_path, const llama_context_params &target,
                  ggml_backend_dev_t *devices, ModelLoadResult &result) {
    File file = open_sibling(target_path);
    bool mixed = false;
    if (!file || !validate_header(file.get(), result, mixed)) {
        result.error_message = "draft-dflash2 requires a compatible dflash2.gguf beside the target. "
                "Check layer indices, width, selector and block size.";
        return false;
    }

    auto params = llama_model_default_params();
    params.n_gpu_layers = result.effective_config.n_gpu_layers;
    params.split_mode = LLAMA_SPLIT_MODE_NONE;
    if (devices && devices[0] && params.n_gpu_layers != 0) {
        params.devices = devices;
        params.no_host = true;
        params.use_extra_bufts = false;
    }
    llama_model_ptr model(llama_model_load_from_file_ptr(file.get(), params));
    const auto variant = model ? llama_model_dflash_variant(model.get()) : LLAMA_DFLASH_VARIANT_NONE;
    if (!model ||
        (variant != LLAMA_DFLASH_VARIANT_DFLASH2 && variant != LLAMA_DFLASH_VARIANT_DSPARK)) {
        result.error_message = "Failed to load the DFlash2/DSpark draft weights.";
        return false;
    }
    const auto *vocab = llama_model_get_vocab(model.get());
    const auto *target_vocab = llama_model_get_vocab(result.model);
    if (!vocab || llama_vocab_n_tokens(vocab) != llama_vocab_n_tokens(target_vocab) ||
        llama_vocab_mask(vocab) < 0 || llama_vocab_mask(vocab) >= llama_vocab_n_tokens(vocab) ||
        !llama_model_target_layer_ids_n(model.get()) || !llama_model_target_layer_ids(model.get())) {
        result.error_message = "DFlash2 draft vocabulary, mask token or target layer mismatch.";
        return false;
    }
    llama_context_params draft = target;
    draft.ctx_type = LLAMA_CONTEXT_TYPE_DEFAULT;
    draft.ctx_other = result.context;
    draft.n_ctx = llama_n_ctx(result.context);
    draft.n_rs_seq = 0;
    draft.moe_cache_size = 0;
    draft.cb_eval = nullptr;
    draft.cb_eval_user_data = nullptr;
    draft.n_outputs_max = result.effective_config.spec_draft_n_max + 1;
    result.mtp_context = llama_init_from_model(model.get(), draft);
    if (!result.mtp_context) {
        result.error_message = "Failed to create a DFlash2 draft context.";
        return false;
    }
    llama_set_layer_inp_attn_mix(result.context, mixed);
    result.draft_model = std::move(model);
    return true;
}

} // namespace mca::llm
