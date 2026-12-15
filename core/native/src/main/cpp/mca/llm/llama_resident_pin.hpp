#ifndef MCA_LLM_RESIDENT_PIN_HPP
#define MCA_LLM_RESIDENT_PIN_HPP

#include <string>

struct llama_model;

namespace mca {
namespace llama {

// Experimental, off by default. Android caps RLIMIT_MEMLOCK at 64 KiB for app
// uids, so mlock cannot pin GiB-scale weights. Instead copy the every-token
// dense weights into anonymous process memory (unevictable without swap) and
// repoint the tensor data, leaving the sparse experts to the page cache.
// Returns true when at least one tensor was pinned.
bool pin_dense_weights(const llama_model * model, const std::string & model_path);

// Restores original data pointers and frees the anonymous copies. Call before
// llama_model_free.
void release_resident_pin(const llama_model * model);

} // namespace llama
} // namespace mca

#endif // MCA_LLM_RESIDENT_PIN_HPP
