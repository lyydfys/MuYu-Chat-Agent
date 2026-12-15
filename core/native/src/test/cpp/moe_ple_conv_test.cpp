#include "../../main/cpp/mca/llm/moe_ple_conv.hpp"
#include "ggml-cpu.h"

#include <cmath>
#include <cstdio>
#include <memory>
#include <vector>

static bool check(ggml_type type, int channels, int seqs, int tokens) {
    constexpr int kernel = 4;
    constexpr int dilation = 3;
    constexpr int history = (kernel - 1) * dilation;
    std::unique_ptr<ggml_context, decltype(&ggml_free)> mem(
        ggml_init({32 * 1024 * 1024, nullptr, false}), ggml_free);
    auto *ctx = mem.get();
    if (!ctx) return false;
    auto *w = ggml_new_tensor_3d(ctx, type, kernel, 1, channels);
    auto *x = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, history + tokens, 1, channels * seqs);
    for (int i = 0; i < kernel * channels; ++i) {
        const float value = ((i * 17 + 2) % 31 - 15) / 16.0f;
        if (type == GGML_TYPE_F16) static_cast<ggml_fp16_t *>(w->data)[i] = ggml_fp32_to_fp16(value);
        else static_cast<float *>(w->data)[i] = value;
    }
    for (int i = 0; i < (history + tokens) * channels * seqs; ++i) {
        static_cast<float *>(x->data)[i] = ((i * 13) % 61 - 30) / 32.0f;
    }
    auto *shape = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, kernel, 1);
    auto *im = ggml_im2col(ctx, shape, x, 1, 0, 0, 0, dilation, 0, false, GGML_TYPE_F32);
    auto *windows = ggml_reshape_4d(ctx, im, kernel, tokens, channels, seqs);
    auto *dot = ggml_mul_mat(ctx, w, windows);
    auto *reference = ggml_cont(ctx, ggml_permute(ctx, dot, 2, 1, 0, 3));
    auto *fast = mca::llama::verification_ple_conv(ctx, im, w, tokens, channels, seqs);
    if (!fast || fast->ne[0] != channels || fast->ne[1] != tokens || fast->ne[2] != seqs ||
        mca::llama::verification_ple_conv(ctx, im, w, tokens + 1, channels, seqs) ||
        mca::llama::verification_ple_conv(ctx, im, w, tokens, channels - 1, seqs) ||
        mca::llama::verification_ple_conv(ctx, im, w, tokens, channels, seqs + 1)) return false;
    auto *graph = ggml_new_graph(ctx);
    ggml_build_forward_expand(graph, reference);
    ggml_build_forward_expand(graph, fast);
    if (ggml_graph_compute_with_ctx(ctx, graph, 3) != GGML_STATUS_SUCCESS) return false;
    for (int i = 0; i < channels * seqs * tokens; ++i) {
        const int row = i % channels + (i / (channels * tokens)) * channels;
        float expected = 0.0f;
        for (int k = 0; k < kernel; ++k) {
            const int wi = (i % channels) * kernel + k;
            expected += (((wi * 17 + 2) % 31 - 15) / 16.0f) *
                static_cast<const float *>(x->data)[row * (history + tokens) + (i / channels) % tokens + k * dilation];
        }
        if (static_cast<const float *>(fast->data)[i] != expected ||
            static_cast<const float *>(reference->data)[i] != expected) {
            std::fprintf(stderr, "PLE mismatch at %d/%d, %s\n", i, channels * seqs, ggml_type_name(type));
            return false;
        }
    }
    return true;
}

int main() {
    ggml_cpu_init();
    for (auto type : {GGML_TYPE_F16, GGML_TYPE_F32}) {
        for (int tokens = 1; tokens <= 8; ++tokens) {
            if (!check(type, 8192, 1, tokens) || !check(type, 64, 3, tokens)) return 1;
        }
    }
    std::puts("PLE for 1-8 tokens matches the original graph and scalar dilated convolution");
    return 0;
}
