#ifndef MCA_MNN_SAFETENSORS_CONVERTER_HPP
#define MCA_MNN_SAFETENSORS_CONVERTER_HPP

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace mca::mnn {

struct SafeTensorView {
    std::string dtype;
    std::vector<uint64_t> shape;
    uint64_t data_begin = 0u;
    uint64_t data_end = 0u;
};

struct SafeTensorsFile {
    uint64_t header_bytes = 0u;
    std::unordered_map<std::string, SafeTensorView> tensors;
};

/** Parses the JSON header and byte offsets of a SafeTensors file without reading payload. */
bool parse_safetensors_header(
        const std::string& path,
        SafeTensorsFile* out,
        std::string* error);

/** Decodes one SafeTensors tensor (`F32`, `F16`, `BF16`) into host `float` values. */
bool read_safetensors_f32(
        const std::string& path,
        const SafeTensorView& view,
        std::vector<float>* out,
        std::string* error);

/** Converts host IEEE-754 float32 into IEEE-754 float16 (`uint16_t`). */
uint16_t fp32_to_ieee_fp16(float value);

/**
 * Asymmetric 8-bit block quantization matching MNN `ConvolutionCommon::load` (`type=4, readType=1,
 * aMin=-128, aMaxOrBits=127, scaleStorage=FP32`). Outputs `q_out` (`int8_t`) and interleaved
 * `[min_val, scale]` pairs in `alpha_out`.
 */
void quantize_mnn_int8_asymmetric_blocks(
        const std::vector<float>& weights,
        size_t output_channels,
        size_t block_size,
        std::vector<int8_t>* q_out,
        std::vector<float>* alpha_out);

/**
 * Rewires an unpacked MNN FlatBuffer CLIP graph in place for CLIP Skip 2:
 * bypasses transformer layer 11 (`layers.11` / `layers_11`), connecting downstream
 * `final_layer_norm` inputs directly to `layers.10`'s output tensor and removing
 * isolated layer-11 ops. Returns the number of pruned ops (0 if layer 11 absent).
 */
int rewire_clip_net_bytes_for_clip_skip_2(
        std::vector<uint8_t>* mnn_bytes,
        std::string* error);

/**
 * Rewrites one template `.mnn` FlatBuffer using weights read from `fused_safetensors_path`,
 * writes quantized/FP16 external weights into `out_weight_path`, optionally applies
 * `clip_skip == 2` graph rewiring, and writes the repacked `.mnn` to `out_mnn_path`.
 */
bool rewrite_mnn_graph_with_safetensors(
        const std::string& template_mnn_path,
        const std::string& fused_safetensors_path,
        const std::string& out_mnn_path,
        const std::string& out_weight_path,
        const std::string& component_role,
        int quant_bits,
        int clip_skip,
        size_t* updated_op_count,
        std::string* error);

/**
 * Full native SafeTensors -> MNN bundle converter JSON entrypoint backing JNI:
 * accepts `{ "fusedSafeTensorsPath", "templateBundleDir", "outputDir", "arch",
 * "quantBits", "clipSkip" }` and returns `{ "ok", "updatedOps", "embeddingFiles", ... }`.
 */
std::string convert_safetensors_to_mnn_bundle_json(const std::string& request_json);

}  // namespace mca::mnn

#endif  // MCA_MNN_SAFETENSORS_CONVERTER_HPP
