#ifndef MCA_LLM_EXPERT_PREFETCH_HPP
#define MCA_LLM_EXPERT_PREFETCH_HPP

#include <cstdint>
#include <memory>
#include <string>

struct ggml_tensor;
struct llama_context;
struct llama_model;

namespace mca {
namespace llama {

using ExpertLayoutCheck = bool (*)(const ggml_tensor *);
// The optional HTP backend owns the layout predicate, MCA owns the retry policy.
std::string incompatible_expert_layout(const llama_model *model, ExpertLayoutCheck supported);

// Enabled on request or when the mapped expert cache falls back to CPU.
// llama.cpp picks the MoE experts with an argsort
// node inside the decode graph; the expert matmuls then fault their rows in one
// by one. This hook stops the scheduler right after that argsort, reads the
// selected ids and touches the matching expert slices so the reads overlap the
// remaining compute.
struct ExpertPrefetchState;

std::shared_ptr<ExpertPrefetchState> create_expert_prefetch_state(const llama_model * model, bool mapped = false);

// Installed through llama_context_params.cb_eval; the scheduler keeps the raw
// user_data pointer, so the state is owned by a context-keyed registry.
bool expert_prefetch_eval_callback(ggml_tensor * tensor, bool ask, void * user_data);

void install_expert_prefetch(llama_context * context, std::shared_ptr<ExpertPrefetchState> state);
void release_expert_prefetch(llama_context * context);

// The layer order inside one decode graph is stable, so restart the layer
// cursor before each decode call.
void expert_prefetch_begin_step(llama_context * context);

} // namespace llama
} // namespace mca

#endif // MCA_LLM_EXPERT_PREFETCH_HPP
