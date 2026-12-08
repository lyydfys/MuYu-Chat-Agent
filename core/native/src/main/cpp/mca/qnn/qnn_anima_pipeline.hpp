#ifndef MCA_QNN_ANIMA_PIPELINE_HPP
#define MCA_QNN_ANIMA_PIPELINE_HPP

#include <string>

namespace mca {
namespace qnn {

/**
 * Returns true if `bundle_root` contains a QNN Split-DiT Anima bundle
 * (`unet_part1.bin` + `unet_part2.bin` + `vae_decoder.bin` / `vae.bin`).
 */
bool is_qnn_anima_bundle(const std::string& bundle_root);

/**
 * Executes a QNN Split-DiT Anima pipeline (`clip.bin` + `unet_part1.bin` + `unet_part2.bin`
 * + 16-channel Wan 2.1 VAE decoder) with `FlowMatchEuler` scheduling, `PromptCache`, and
 * shared HTP `SpillFillGroup` resource management.
 */
std::string qnn_anima_generate_json(
        const std::string& bundle_root,
        const std::string& runtime_dirs_json,
        const std::string& params_json,
        const std::string& embeddings_path,
        const std::string& output_path);

}  // namespace qnn
}  // namespace mca

#endif  // MCA_QNN_ANIMA_PIPELINE_HPP
