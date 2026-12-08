#ifndef MCA_QNN_UPSCALER_EXECUTION_HPP
#define MCA_QNN_UPSCALER_EXECUTION_HPP

#include <string>

namespace mca {
namespace qnn {

/**
 * Executes a QNN HTP 4x tiled upscaler context binary (`upscaler.bin`, 192x192 -> 768x768)
 * on an arbitrary RGB input image with feathered tile overlap and cancellation support.
 */
std::string qnn_upscale_image_json(
        const std::string& upscaler_path,
        const std::string& runtime_dirs_json,
        const std::string& input_path,
        const std::string& params_json,
        const std::string& output_path);

}  // namespace qnn
}  // namespace mca

#endif  // MCA_QNN_UPSCALER_EXECUTION_HPP
