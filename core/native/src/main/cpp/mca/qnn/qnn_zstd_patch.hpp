#ifndef MCA_QNN_ZSTD_PATCH_HPP
#define MCA_QNN_ZSTD_PATCH_HPP

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>

namespace mca {
namespace qnn {

struct PatchedQnnContextBuffer {
    std::unique_ptr<uint8_t[]> data;
    size_t size = 0;

    bool empty() const { return data == nullptr || size == 0; }
    void reset() {
        data.reset();
        size = 0;
    }
};

/**
 * Applies a Zstandard dictionary-compressed `.patch` file against a read-only
 * base QNN context binary buffer (`base_data`, `base_size`) strictly in memory.
 */
bool apply_zstd_patch_to_buffer(
        const uint8_t* base_data,
        size_t base_size,
        const std::string& patch_path,
        PatchedQnnContextBuffer* out,
        std::string* error);

/**
 * Low-level in-memory variant taking both dictionary and compressed patch bytes
 * directly (used by both file loader and host unit tests).
 */
bool apply_zstd_patch_bytes(
        const uint8_t* base_data,
        size_t base_size,
        const uint8_t* patch_data,
        size_t patch_size,
        PatchedQnnContextBuffer* out,
        std::string* error);

}  // namespace qnn
}  // namespace mca

#endif  // MCA_QNN_ZSTD_PATCH_HPP
