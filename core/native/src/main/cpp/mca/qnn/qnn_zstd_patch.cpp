#include "mca/qnn/qnn_zstd_patch.hpp"

#include <fstream>
#include <limits>
#include <new>
#include <sstream>
#include <vector>

#include "zstd.h"

namespace mca {
namespace qnn {

namespace {

constexpr uint64_t kMaxPatchFileBytes = 512ULL * 1024ULL * 1024ULL;
constexpr uint64_t kMaxPatchedOutputBytes = 4ULL * 1024ULL * 1024ULL * 1024ULL;

bool fail_patch(std::string* error, const std::string& msg) {
    if (error != nullptr) *error = msg;
    return false;
}

}  // namespace

bool apply_zstd_patch_bytes(
        const uint8_t* base_data,
        size_t base_size,
        const uint8_t* patch_data,
        size_t patch_size,
        PatchedQnnContextBuffer* out,
        std::string* error) {
    if (out == nullptr) {
        return fail_patch(error, "Patched QNN context output buffer is null.");
    }
    out->reset();
    if (base_data == nullptr || base_size == 0) {
        return fail_patch(error, "Base QNN context binary dictionary is empty.");
    }
    if (patch_data == nullptr || patch_size == 0) {
        return fail_patch(error, "QNN Zstd patch payload is empty.");
    }

    const unsigned long long content_size = ZSTD_getFrameContentSize(patch_data, patch_size);
    if (content_size == ZSTD_CONTENTSIZE_ERROR) {
        return fail_patch(error, "QNN patch file is not a valid Zstandard frame.");
    }
    if (content_size == ZSTD_CONTENTSIZE_UNKNOWN) {
        return fail_patch(error, "QNN patch frame omits content size; bounded allocation requires explicit frame size.");
    }
    if (content_size == 0 || content_size > kMaxPatchedOutputBytes ||
        content_size > static_cast<unsigned long long>(std::numeric_limits<size_t>::max())) {
        std::ostringstream oss;
        oss << "QNN patch decompressed size is outside safe bounds (" << content_size << " bytes).";
        return fail_patch(error, oss.str());
    }

    const size_t expected_size = static_cast<size_t>(content_size);
    std::unique_ptr<uint8_t[]> buffer(new (std::nothrow) uint8_t[expected_size]);
    if (!buffer) {
        return fail_patch(error, "Failed to allocate in-memory buffer for patched QNN context binary.");
    }

    ZSTD_DCtx* const dctx = ZSTD_createDCtx();
    if (dctx == nullptr) {
        return fail_patch(error, "ZSTD_createDCtx failed while applying QNN patch.");
    }

    const size_t actual_size = ZSTD_decompress_usingDict(
            dctx,
            buffer.get(),
            expected_size,
            patch_data,
            patch_size,
            base_data,
            base_size);
    ZSTD_freeDCtx(dctx);

    if (ZSTD_isError(actual_size)) {
        return fail_patch(
                error,
                std::string("ZSTD_decompress_usingDict failed: ") + ZSTD_getErrorName(actual_size));
    }
    if (actual_size != expected_size) {
        std::ostringstream oss;
        oss << "QNN patch decompressed " << actual_size
            << " bytes, expected " << expected_size << " bytes.";
        return fail_patch(error, oss.str());
    }

    out->data = std::move(buffer);
    out->size = actual_size;
    if (error != nullptr) error->clear();
    return true;
}

bool apply_zstd_patch_to_buffer(
        const uint8_t* base_data,
        size_t base_size,
        const std::string& patch_path,
        PatchedQnnContextBuffer* out,
        std::string* error) {
    if (out == nullptr) {
        return fail_patch(error, "Patched QNN context output buffer is null.");
    }
    out->reset();
    if (patch_path.empty()) {
        return fail_patch(error, "QNN patch path is empty.");
    }

    std::ifstream input(patch_path, std::ios::binary | std::ios::ate);
    if (!input.is_open()) {
        return fail_patch(error, "Failed to open QNN patch file: " + patch_path);
    }
    const std::streamoff raw_size = input.tellg();
    if (raw_size <= 0 || static_cast<uint64_t>(raw_size) > kMaxPatchFileBytes) {
        return fail_patch(error, "QNN patch file size is empty or exceeds the 512 MB safety bound.");
    }
    input.seekg(0, std::ios::beg);
    std::vector<uint8_t> patch_bytes(static_cast<size_t>(raw_size));
    if (!input.read(reinterpret_cast<char*>(patch_bytes.data()), raw_size)) {
        return fail_patch(error, "Failed to read QNN patch file: " + patch_path);
    }
    return apply_zstd_patch_bytes(
            base_data,
            base_size,
            patch_bytes.data(),
            patch_bytes.size(),
            out,
            error);
}

}  // namespace qnn
}  // namespace mca
