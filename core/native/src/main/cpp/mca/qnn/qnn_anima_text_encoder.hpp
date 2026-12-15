#ifndef MCA_QNN_ANIMA_TEXT_ENCODER_HPP
#define MCA_QNN_ANIMA_TEXT_ENCODER_HPP

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#if !defined(MCA_HOST_CONTRACT_TEST_ONLY)
#include "mca/qnn/qnn_executable_graph.hpp"
#endif

namespace mca::qnn {

constexpr int kAnimaDefaultSize = 1024;
constexpr int kAnimaLatentChannels = 16;
constexpr int kAnimaLatentDownsample = 8;
constexpr size_t kAnimaSeqLen = 512;
constexpr size_t kAnimaQwenHiddenDim = 1024;

struct AnimaTensorDescriptor {
    std::string name;
    std::vector<uint32_t> dims;
    bool is_integer = false;
};

struct AnimaClipInputSlotRoles {
    int embed_idx = -1;
    int t5_ids_idx = -1;
    int t5_mask_idx = -1;
    int qwen_mask_idx = -1;
    int t5_weights_idx = -1;
};

struct AnimaDualTokenBranch {
    std::vector<int32_t> qwen_ids;
    std::vector<float> qwen_weights;
    std::vector<float> qwen_mask;
    std::vector<int32_t> t5_ids;
    std::vector<float> t5_weights;
    std::vector<float> t5_mask;
};

/**
 * Converts one IEEE-754 binary16 value into IEEE-754 binary32.
 */
float ieee_fp16_to_fp32(uint16_t bits);

/**
 * Matches the 4 (or optional 5 with t5_weights) Qwen3+T5 inputs of `clip.bin`
 * by lowercase tensor name, with strict shape+dtype fallback for stripped names.
 */
bool resolve_anima_clip_4input_slots(
        const std::vector<AnimaTensorDescriptor>& inputs,
        AnimaClipInputSlotRoles* roles,
        std::string* error);

/**
 * Embeds Qwen token IDs using `token_emb.bin` FP16 rows and applies mean-preserving
 * prompt attention scaling on active (`mask > 0.5f`) tokens.
 */
bool apply_anima_qwen_token_weights(
        const std::vector<int32_t>& ids,
        const std::vector<float>& weights,
        const std::vector<float>& qwen_mask,
        const uint16_t* token_emb_fp16,
        size_t vocab_size,
        size_t hidden_dim,
        std::vector<float>* out_embedding,
        std::string* error);

/**
 * Applies the Wan 2.1 16-channel latent affine transform (invert=true for VAE encoder
 * normalization before Flow-Match noise addition, invert=false before VAE decoder).
 */
void apply_wan21_channel_affine(
        std::vector<float>& latents,
        size_t spatial_size,
        bool invert);

#if !defined(MCA_HOST_CONTRACT_TEST_ONLY) && MCA_QNN_SYSTEM_LOADER_HAS_SDK

struct AnimaConditioningRequest {
    std::string bundle_root;
    std::string clip_path;
    std::string embeddings_path;
    std::string cond_format;
    bool use_cfg = false;
    bool has_dual_tokens = false;
    AnimaDualTokenBranch pos_branch;
    AnimaDualTokenBranch neg_branch;
    std::vector<int32_t> legacy_token_ids;
};

struct AnimaConditioningResult {
    std::vector<float> conditioning_blob;
    std::string cond_sha256;
    std::string clip_sha256;
    std::string clip_graph_name;
    bool clip_encoded = false;
    bool used_four_input_clip = false;
    bool prompt_cache_hit = false;
};

bool encode_anima_clip_conditioning(
        QnnCoherentRuntimeSession* session,
        const RuntimeProbe& runtime,
        const AnimaConditioningRequest& req,
        AnimaConditioningResult* out,
        std::string* error_stage,
        std::string* error_message);

#endif

}  // namespace mca::qnn

#endif  // MCA_QNN_ANIMA_TEXT_ENCODER_HPP
