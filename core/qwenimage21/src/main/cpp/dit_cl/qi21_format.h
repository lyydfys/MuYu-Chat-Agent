#pragma once

#include <cstdint>

namespace qi21 {

constexpr uint32_t kPageSize = 4096;
constexpr uint32_t kFormatVersion = 1;    // Q4_K -> GPU-coalesced uint4 + half2
constexpr uint32_t kFormatVersionQ8 = 2;  // Q8_0 -> GPU-coalesced 2x uint4 (int8) + half2

enum GlobalIdx : int {
    G_TXT_NORM_W = 0,  // [4096] fp32 (+1.0 baked in)
    G_TXT_IN_W1  = 1,  // [4096, 4096] fp16
    G_TXT_IN_W2  = 2,  // [4096, 4096] fp16
    G_IMG_IN_W   = 3,  // [4096, 64] fp16
    G_T_LIN1_W   = 4,  // [4096, 256] fp16
    G_T_LIN2_W   = 5,  // [4096, 4096] fp16
    G_MOD_W      = 6,  // [16384, 4096] fp16
    G_NORM_OUT_W = 7,  // [4096, 4096] fp16
    G_PROJ_OUT_W = 8,  // [64, 4096] fp16
    G_COUNT      = 9
};

enum LayerIdx : int {
    L_NORM_Q     = 0,   // [128] fp32
    L_NORM_K     = 1,   // [128] fp32
    L_TO_Q_Q     = 2,   // [128, 4096, 16] u8
    L_TO_Q_SM    = 3,   // [128, 4096, 2] fp16
    L_TO_K_Q     = 4,
    L_TO_K_SM    = 5,
    L_TO_V_Q     = 6,
    L_TO_V_SM    = 7,
    L_TO_OUT_Q   = 8,
    L_TO_OUT_SM  = 9,
    L_GATE_UP_Q  = 10,  // [128, 24576, 16] u8
    L_GATE_UP_SM = 11,  // [128, 24576, 2] fp16
    L_MLP_OUT_Q  = 12,  // [384, 4096, 16] u8
    L_MLP_OUT_SM = 13,  // [384, 4096, 2] fp16
    L_TO_Q_LA    = 14,  // [R, 4096] fp16
    L_TO_Q_LB    = 15,  // [4096, R] fp16
    L_TO_K_LA    = 16,
    L_TO_K_LB    = 17,
    L_TO_V_LA    = 18,
    L_TO_V_LB    = 19,
    L_TO_OUT_LA  = 20,
    L_TO_OUT_LB  = 21,
    L_COUNT      = 22
};

#pragma pack(push, 1)
struct FileHeader {
    char     magic[8];          // "QI21CL01"
    uint32_t version;
    uint32_t num_layers;
    uint32_t dim;
    uint32_t heads;
    uint32_t head_dim;
    uint32_t mlp_dim;
    uint32_t in_ch;
    uint32_t lora_rank;
    uint64_t global_offset;
    uint64_t global_bytes;
    uint64_t layers_offset;
    uint64_t layer_stride;
    uint64_t global_offsets[G_COUNT];
    uint64_t layer_offsets[L_COUNT];
};
#pragma pack(pop)

static_assert(sizeof(FileHeader) <= kPageSize, "FileHeader must fit in 4096 bytes");

}  // namespace qi21
