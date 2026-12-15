#ifndef MCA_SD_MCA_DIT_CLIENT_HPP
#define MCA_SD_MCA_DIT_CLIENT_HPP

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

#include "mca/sd/sd_component_resolver.hpp"
#include "mca/sd/sd_contract_parser.hpp"
#include "mca/sd/sd_image_io.hpp"

namespace mca {
namespace sd {

struct DitRuntimeCapabilities {
    bool available = false;
    bool hexagon_built = false;
    bool hexagon_available = false;
    int32_t dsp_arch = 0;
    bool opencl_built = false;
    bool opencl_available = false;
    bool kleidiai_built = false;
    bool supports_convrot = false;
    bool supports_flux3 = false;
    bool supports_krea2 = false;
    bool supports_qwen21_edit = false;
    std::string devices;
    std::string probe_note;
    std::string load_error;
};

[[nodiscard]] DitRuntimeCapabilities probe_dit_runtime() noexcept;

[[nodiscard]] bool should_use_dit_runtime(
        const StableDiffusionExecutionContract &contract,
        const ComponentPaths &paths) noexcept;

[[nodiscard]] std::string execute_dit_generation(
        const StableDiffusionExecutionContract &contract,
        const ComponentPaths &paths,
        const LoadedInputImage &input_image,
        const LoadedInputImage &mask_image,
        const LoadedInputImage &control_image,
        const std::vector<LoadedInputImage> &reference_images,
        const std::vector<std::string> &canonical_lora_paths,
        const std::vector<std::string> &output_paths,
        const std::string &ctx_key,
        uint64_t sequence,
        const std::atomic<bool> &cancel_requested);

void evict_dit_runtime_context() noexcept;

}  // namespace sd
}  // namespace mca

#endif  // MCA_SD_MCA_DIT_CLIENT_HPP
