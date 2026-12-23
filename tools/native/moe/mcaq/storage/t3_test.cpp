// Linux C++17. Use -D__ANDROID__ -Wl,--wrap=madvise to record the actual hint ranges.
#include "t3_prompt.hpp"
#include <atomic>
#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <vector>

using Pool=mca::llama::MoeTransferPool;
using Layout=mca::llama::MoeTileLayout;
using T3=mca::llama::T3Prompt;
static constexpr size_t stride=Layout::stride;
static constexpr size_t bound=Layout::experts*3;
static std::atomic<unsigned> hints[bound],copies;
static unsigned char *src;
static size_t prefix;
static int banks[3]={13,27,48};

extern "C" int __wrap_madvise(void *ptr,size_t bytes,int mode) {
    assert(mode==MADV_WILLNEED && bytes>prefix);
    bytes-=prefix;
    assert(bytes%stride==0 && bytes<=4*stride);
    auto offset=static_cast<unsigned char *>(ptr)+prefix-src;
    assert(offset>=0 && offset%stride==0 && offset+bytes<=bound*stride);
    for (size_t i=0;i<bytes;i+=stride) ++hints[(offset+i)/stride];
    return -1; // A declined hint must not change the result.
}

static void pack(const void *layout,void *dst,const void *data,size_t n) {
    auto *out=static_cast<unsigned char *>(dst);
    auto *in=static_cast<const unsigned char *>(data);
    auto salt=*static_cast<const int *>(layout);
    for (size_t i=0;i<n;++i) out[i]=in[n-1-i]^salt;
    ++copies;
}

static void check(T3 &t,Pool &pool,size_t experts) {
    auto n=experts*3;
    std::vector<unsigned char> output(n*stride),reference(n*stride);
    std::vector<Pool::Segment> jobs;
    bool requested[bound]={};
    for (size_t i=0;i<bound;++i) hints[i]=0;
    for (size_t k=0;k<n;++k) {
        size_t part=k/experts;
        size_t id=part*256+((k%experts)*151+73)%256;
        size_t slot=n-1-k;
        requested[id]=true;
        auto *input=src+id*stride;
        jobs.push_back({output.data()+slot*stride,input,stride,banks+part,pack});
        pack(banks+part,reference.data()+slot*stride,input,stride);
    }
    copies=0;
    auto count=t.pieces;
    assert(t.submit(pool,jobs.data(),n));
    assert(output==reference && copies==n && t.pieces-count==n);
    for (size_t i=0;i<bound;++i) assert(hints[i]==unsigned(requested[i]));
    for (const auto &job:jobs) assert(!job.key && !job.source);
}

int main() {
    T3 t;
    Pool empty(0),pool(5);
    auto *base=static_cast<unsigned char *>(std::aligned_alloc(16384,bound*stride+16384));
    src=base;
    assert(src);
    for (size_t i=0;i<bound*stride;++i) src[i]=static_cast<unsigned char>(i*31+i/stride);
    Pool::Segment job{src+stride,src,stride,banks,pack};
    Pool::Segment bad[]={job,job,job};
    assert(!t.submit(empty,bad,3) && !t.submit(pool,bad,2) && !t.submit(pool,bad,bound+3));
    bad[2].retain=src;
    assert(!t.submit(pool,bad,3));
    bad[2]=job;
    bad[1].bytes--;
    assert(!t.submit(pool,bad,3) && copies==0 && !bad[0].source);
    for (unsigned n:{1,10,11,16,17,32,103,256,9}) check(t,pool,n);
    assert(t.batches==9 && t.bytes==t.pieces*stride);
    // A normal ticket can immediately reuse the same pool.
    auto ticket=pool.begin();
    assert(ticket.active());
    ticket.append(&job,1);
    ticket.wait();
    // Original HEXQ2K projections start at byte 359859296, inside a page.
    // Check the same edge-page prefix with a single available worker.
    Pool small(1);
    prefix=359859296u%sysconf(_SC_PAGESIZE);
    assert(prefix<16384);
    src=base+prefix;
    for (size_t i=0;i<bound*stride;++i) src[i]=static_cast<unsigned char>(i*19+i/stride);
    for (unsigned n:{1,10,11,16,17,32,103,256,9}) check(t,small,n);
    assert(t.batches==18 && t.bytes==t.pieces*stride);
    std::free(base);
    std::puts("PASS: 18 sparse/full batches, aligned and original offsets, packed bytes, hint coverage, fallback, ticket reuse");
}
