#include "mca/llm/moe_draft_history.hpp"

// One owner per benchmark process. Output excludes all prompt tokens.
static mca::llm::DraftHistory history;

extern "C" void history_begin() { history.begin(0); }
extern "C" void history_accept(int n) { history.accept(n); }
extern "C" int history_copy(const int *output,int count,int width,int vocab,int *tokens) {
    if(count<2 || width<1 || width>7) return 0;
    std::vector<int32_t> committed(output,output+count-1),next;
    if(!history.propose(committed,output[count-1],width,vocab,next)) return 0;
    std::copy(next.begin(),next.end(),tokens);
    return int(next.size());
}
