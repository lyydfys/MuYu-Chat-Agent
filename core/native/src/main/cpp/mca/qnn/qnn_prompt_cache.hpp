#ifndef MCA_QNN_PROMPT_CACHE_HPP
#define MCA_QNN_PROMPT_CACHE_HPP

#include <cstddef>
#include <cstdint>
#include <string>

namespace mca {
namespace qnn {

namespace prompt_cache {

constexpr uint32_t kModeSd15 = 0;
constexpr uint32_t kModeSdxl = 1;
constexpr uint32_t kModeAnima = 2;
constexpr uint32_t kModeSdxlChunked = 3;

std::string cache_directory_for_bundle(const std::string& bundle_root);

/**
 * Looks up a cached float32 prompt conditioning tensor for one prompt branch
 * (positive or negative independently). Returns true on valid magic/version/
 * shape/fingerprint match and fills `hidden_dst` (and `pooled_dst` if pooled_dim > 0).
 */
bool load_prompt_cache(
        const std::string& bundle_root,
        const std::string& prompt_key,
        const std::string& encoder_fingerprint_hex,
        uint32_t mode,
        uint32_t seq_len,
        uint32_t hidden_dim,
        uint32_t pooled_dim,
        float* hidden_dst,
        float* pooled_dst);

/**
 * Atomically writes one prompt conditioning branch to `{bundleRoot}/cache/` and
 * enforces bounded disk limits (max 32 entries / 64 MiB per bundle via oldest-mtime eviction).
 */
bool save_prompt_cache(
        const std::string& bundle_root,
        const std::string& prompt_key,
        const std::string& encoder_fingerprint_hex,
        uint32_t mode,
        uint32_t seq_len,
        uint32_t hidden_dim,
        uint32_t pooled_dim,
        const float* hidden_src,
        const float* pooled_src);

}  // namespace prompt_cache

}  // namespace qnn
}  // namespace mca

#endif  // MCA_QNN_PROMPT_CACHE_HPP
