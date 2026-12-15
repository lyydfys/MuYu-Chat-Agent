#include "mca/qnn/qnn_anima_text_encoder.hpp"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <vector>

int main() {
    using mca::qnn::AnimaClipInputSlotRoles;
    using mca::qnn::AnimaTensorDescriptor;
    using mca::qnn::apply_anima_qwen_token_weights;
    using mca::qnn::apply_wan21_channel_affine;
    using mca::qnn::ieee_fp16_to_fp32;
    using mca::qnn::resolve_anima_clip_4input_slots;

    // 1. IEEE-754 FP16 -> FP32 exact values (1.0f = 0x3C00, -2.5f = 0xC100, 0.5f = 0x3800)
    assert(std::abs(ieee_fp16_to_fp32(0x3C00u) - 1.0f) < 1e-6f);
    assert(std::abs(ieee_fp16_to_fp32(0xC100u) - (-2.5f)) < 1e-6f);
    assert(std::abs(ieee_fp16_to_fp32(0x3800u) - 0.5f) < 1e-6f);

    // 2. 4-input clip.bin slot resolution (named + stripped names)
    AnimaClipInputSlotRoles roles{};
    std::string err;
    const std::vector<AnimaTensorDescriptor> named = {
        {"qwen_mask", {1u, 512u}, false},
        {"input_embedding", {1u, 512u, 1024u}, false},
        {"t5_mask", {1u, 512u}, false},
        {"t5_ids", {1u, 512u}, true},
    };
    assert(resolve_anima_clip_4input_slots(named, &roles, &err));
    assert(roles.embed_idx == 1);
    assert(roles.t5_ids_idx == 3);
    assert(roles.t5_mask_idx == 2);
    assert(roles.qwen_mask_idx == 0);

    const std::vector<AnimaTensorDescriptor> stripped = {
        {"input_0", {1u, 512u, 1024u}, false},
        {"input_1", {1u, 512u}, true},
        {"input_2", {1u, 512u}, false},
        {"input_3", {1u, 512u}, false},
    };
    assert(resolve_anima_clip_4input_slots(stripped, &roles, &err));
    assert(roles.embed_idx == 0);
    assert(roles.t5_ids_idx == 1);
    assert(roles.t5_mask_idx == 2);
    assert(roles.qwen_mask_idx == 3);

    // 3. Mean-preserving prompt weight scaling over FP16 token_emb lookup
    // vocab=2, hidden=4; row0 = [1.0, 1.0, 1.0, 1.0], row1 = [2.0, 2.0, 2.0, 2.0] (2.0 = 0x4000)
    const std::vector<uint16_t> token_emb = {
        0x3C00u, 0x3C00u, 0x3C00u, 0x3C00u,
        0x4000u, 0x4000u, 0x4000u, 0x4000u,
    };
    const std::vector<int32_t> ids = {0, 1, 0};
    const std::vector<float> weights = {1.0f, 1.5f, 1.0f};
    const std::vector<float> mask = {1.0f, 1.0f, 0.0f};
    std::vector<float> embed_out;
    assert(apply_anima_qwen_token_weights(ids, weights, mask, token_emb.data(), 2u, 4u, &embed_out, &err));
    assert(embed_out.size() == 12u);
    // Original active mean = (1.0 + 2.0)/2 = 1.5; scaled mean = (1.0*1.0 + 2.0*1.5)/2 = 2.0; rescale = 0.75
    assert(std::abs(embed_out[0] - 0.75f) < 1e-4f);
    assert(std::abs(embed_out[4] - 2.25f) < 1e-4f);
    // Inactive padding token (idx=2) keeps original unweighted embedding 1.0f
    assert(std::abs(embed_out[8] - 1.0f) < 1e-5f);

    // 4. Wan 2.1 16-channel affine forward/inverse exact round-trip
    std::vector<float> latents(16u * 4u);
    for (size_t i = 0; i < latents.size(); ++i) {
        latents[i] = static_cast<float>((static_cast<int>(i) % 7) - 3) * 0.25f;
    }
    const std::vector<float> expected = latents;
    apply_wan21_channel_affine(latents, 4u, false);
    apply_wan21_channel_affine(latents, 4u, true);
    for (size_t i = 0; i < latents.size(); ++i) {
        assert(std::abs(latents[i] - expected[i]) < 1e-4f);
    }
    return 0;
}
