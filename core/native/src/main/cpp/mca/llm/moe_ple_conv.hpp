#pragma once

#include "ggml.h"

namespace mca::llama {

// im2col already gathered each dilated causal window, including history.
// Treat each window as a separate sequence. A sliding SSM over adjacent
// windows would use the wrong history for dilation > 1.
inline ggml_tensor *verification_ple_conv(ggml_context *ctx, ggml_tensor *windows, ggml_tensor *weight,
                                          int64_t tokens_per_seq, int64_t channels, int64_t sequences) {
    if (tokens_per_seq < 1 || tokens_per_seq > 8 || channels <= 0 || sequences <= 0 ||
        sequences > INT64_MAX / channels || sequences > INT64_MAX / tokens_per_seq ||
        weight->ne[0] != 4 || weight->ne[1] != 1 || weight->ne[2] != channels || weight->ne[3] != 1 ||
        (weight->type != GGML_TYPE_F16 && weight->type != GGML_TYPE_F32) ||
        windows->type != GGML_TYPE_F32 || windows->ne[0] != weight->ne[0] || windows->ne[1] != tokens_per_seq ||
        windows->ne[2] != channels * sequences || windows->ne[3] != 1 ||
        !ggml_is_contiguous(windows) || !ggml_is_contiguous(weight)) return nullptr;
    if (tokens_per_seq > 1) {
        auto *by_time = ggml_reshape_4d(ctx, windows, weight->ne[0], tokens_per_seq, channels, sequences);
        windows = ggml_cont(ctx, ggml_permute(ctx, by_time, 0, 2, 1, 3));
    }
    auto *input = ggml_reshape_3d(ctx, windows, weight->ne[0], channels, sequences * tokens_per_seq);
    auto *kernel = ggml_reshape_2d(ctx, weight, weight->ne[0], channels);
    // The CPU fallback for GGML_OP_SSM_CONV requires FP32 weights.
    if (kernel->type != GGML_TYPE_F32) kernel = ggml_cast(ctx, kernel, GGML_TYPE_F32);
    auto *conv = ggml_ssm_conv(ctx, input, kernel);
    return tokens_per_seq == 1 ? conv : ggml_reshape_3d(ctx, conv, channels, tokens_per_seq, sequences);
}

} // namespace mca::llama
