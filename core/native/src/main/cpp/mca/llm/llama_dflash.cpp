#include "mca/llm/llama_dflash.hpp"

#include <cstdio>
#if defined(MCA_LCO_CL_LAB)
#include <android/log.h>
#include <sys/system_properties.h>
#include <cstring>
#endif
#include <cerrno>
#include <fcntl.h>
#include <memory>
#include <sys/stat.h>
#include <unistd.h>
#if defined(MCA_Q4_LAB) && defined(__ANDROID__)
#include <android/log.h>
#include <cstddef>
#include <endian.h>
#include <sys/socket.h>
#include <sys/un.h>
#endif

#include "gguf.h"
#include "src/llama-ext.h"

namespace mca::llm {
namespace {

using File = std::unique_ptr<FILE, decltype(&std::fclose)>;

#if defined(MCA_Q4_LAB) && defined(__ANDROID__)
// An Android FUSE file lock is not a reliable signal across processes. Match
// the live test by UID and inode, then report exactly which file we opened.
pid_t acknowledge_trial(const struct stat &info) {
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    const int len = std::snprintf(addr.sun_path + 1, sizeof(addr.sun_path) - 1,
            "mca.q4lab.draft.%u.%llu", getuid(), static_cast<unsigned long long>(info.st_ino));
    if (len <= 0 || static_cast<size_t>(len) >= sizeof(addr.sun_path) - 1) return 0;
    const int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0) return 0;
    struct ucred peer{};
    socklen_t size = sizeof(peer);
    const uint64_t ack[] = {htobe64(static_cast<uint64_t>(info.st_size)), htobe64(info.st_ino)};
    const bool sent = connect(fd, reinterpret_cast<const sockaddr *>(&addr),
                             offsetof(sockaddr_un, sun_path) + 1 + len) == 0 &&
            getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &peer, &size) == 0 &&
            size == sizeof(peer) && peer.uid == getuid() && peer.pid > 0 &&
            send(fd, ack, sizeof(ack), MSG_NOSIGNAL) == sizeof(ack);
    close(fd);
    return sent ? peer.pid : 0;
}
#endif

File open_sibling(const std::string &path) {
    const size_t slash = path.rfind('/');
    const std::string sibling = path.substr(0, slash + 1) + "dflash2.gguf";
    File file(nullptr, std::fclose);
    if (slash == std::string::npos || sibling == path) return file;
    constexpr int flags = O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK;
#if defined(MCA_Q4_LAB) && defined(__ANDROID__)
    // A diagnostic run can use the real registered download without renaming
    // its paired draft. A leftover file after a crash is inert.
    const int trial = open((path + ".q4draft").c_str(), flags);
    if (trial >= 0) {
        struct stat info{};
        const pid_t holder = fstat(trial, &info) == 0 && S_ISREG(info.st_mode) &&
                info.st_uid == getuid() && info.st_nlink == 1 && info.st_size >= 24 ?
                acknowledge_trial(info) : 0;
        if (holder > 0) {
            file.reset(fdopen(trial, "rb"));
            if (!file) close(trial);
            else __android_log_print(ANDROID_LOG_INFO, "McaQ4Draft", "locked draft bytes=%lld holder=%d",
                                     static_cast<long long>(info.st_size), static_cast<int>(holder));
            return file;
        }
        close(trial);
    }
#endif
    const int fd = open(sibling.c_str(), flags);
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
    const auto anchor = gguf_find_key(h, "dflash.sample_from_anchor");
    const bool full_block = dspark && target.effective_config.spec_type == "draft-dspark" &&
            gguf_find_tensor(h, "markov_w1.weight") >= 0 && gguf_find_tensor(h, "markov_w2.weight") >= 0 &&
            anchor >= 0 && gguf_get_kv_type(h, anchor) == GGUF_TYPE_BOOL && gguf_get_val_bool(h, anchor);
    const auto requested = static_cast<uint32_t>(target.effective_config.spec_draft_n_max);
    const uint32_t width = llama_model_n_embd(target.model);
    if (arch < 0 || gguf_get_kv_type(h, arch) != GGUF_TYPE_STRING ||
        std::string(gguf_get_val_str(h, arch)) != "dflash" ||
        uint_value("dflash.embedding_length") != width ||
        block < requested || (block == requested && !full_block) ||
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

// Prefer HTP for the two measured dense packages. Other files and devices
// retain normal backend selection, including user-selected CPU mode.
ggml_backend_dev_t nanbeige_preferred_device(const std::string &path, std::uint64_t size) {
    if (size != 2793675360ULL && size != 2490192800ULL) return nullptr;
    std::unique_ptr<gguf_context, decltype(&gguf_free)> header(
            gguf_init_from_file(path.c_str(), {true, nullptr}), gguf_free);
    const auto key = header ? gguf_find_key(header.get(), "general.architecture") : -1;
    if (key < 0 || gguf_get_kv_type(header.get(), key) != GGUF_TYPE_STRING ||
        std::string(gguf_get_val_str(header.get(), key)) != "nanbeige") return nullptr;
    auto *reg = ggml_backend_reg_by_name("HTP");
    return reg && ggml_backend_reg_dev_count(reg) ? ggml_backend_reg_dev_get(reg, 0) : nullptr;
}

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
#if defined(MCA_LCO_CL_LAB)
    // The LES trunk is placed after parsing the original CPU request.
    // Use its actual backend. Never allocate a second MoE cache for the draft.
    ggml_backend_dev_t trunk[] = {llama_model_get_device(result.model, 0), nullptr};
    char mode[PROP_VALUE_MAX]{};
    const bool hybrid = result.effective_config.spec_type == "draft-dspark" &&
            result.effective_config.moe_cache_mib == 0 && params.n_gpu_layers == 0 &&
            __system_property_get("debug.mca.lco_graph", mode) == 1 && mode[0] == '2' &&
            trunk[0] && std::strcmp(ggml_backend_dev_name(trunk[0]), "HTP0") == 0;
    if (hybrid) {
        params.n_gpu_layers = -1;
        devices = trunk;
    }
#endif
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
#if defined(MCA_LCO_CL_LAB)
    if (variant == LLAMA_DFLASH_VARIANT_DSPARK && trunk[0]) {
        const auto draft_device = llama_model_get_device(model.get(), 0);
        const auto *ids = llama_model_target_layer_ids(model.get());
        const auto count = llama_model_target_layer_ids_n(model.get());
        std::string taps;
        for (int i = 0; i < int(count); ++i) {
            if (i) taps += ",";
            taps += std::to_string(ids[i]);
        }
        __android_log_print(ANDROID_LOG_INFO, "MCA-llama",
                "MCA CL LES: DSpark trunk=%s draft=%s cache_mib=%d taps=%s mixed=%d width_limit=%d",
                ggml_backend_dev_name(trunk[0]), draft_device ? ggml_backend_dev_name(draft_device) : "host",
                int(result.effective_config.moe_cache_mib), taps.c_str(), int(mixed),
                result.effective_config.spec_draft_n_max);
    }
#endif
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

bool load_v3_draft(const std::string &target_path, ModelLoadResult &result) {
    const size_t slash = target_path.rfind('/');
    const std::string sibling = slash == std::string::npos
            ? std::string("draft-v3.mca")
            : target_path.substr(0, slash + 1) + "draft-v3.mca";
    if (llama_model_n_layer(result.model) != 40 ||
        llama_model_n_embd(result.model) != 2048 ||
        llama_vocab_n_tokens(llama_model_get_vocab(result.model)) != 248320) {
        result.error_message = "draft-mca-v3 requires the 40-layer Qwen4-35B-A3B target (2048 hidden, 248320 vocab).";
        return false;
    }
    auto draft = std::make_shared<McaV3Draft>();
    std::string error;
    if (!draft->load(sibling, &error)) {
        result.error_message = "draft-mca-v3 could not load " + sibling + ": " + error +
                ". Place the independently trained draft-v3.mca beside the first target shard.";
        return false;
    }
    // Apply the checkpoint's feature contract before the first prefill.
    llama_set_layer_inp_attn_mix(result.context, draft->mixed_features());
    result.v3_draft = std::move(draft);
    return true;
}

} // namespace mca::llm
