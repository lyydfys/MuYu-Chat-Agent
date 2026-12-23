#include "moe_lco_prefetch.hpp"
#include <cassert>
#include <chrono>

namespace {
using namespace mca::llama;
constexpr size_t plane = 450560;
struct Tensor { const void * data; };
struct Layer { Tensor * lco_pred, * lco_prev, * lco_packed, * ffn_exp_probs_b; };

void pack(const void * layout, void * dst, const void * src, size_t bytes) {
    assert(bytes == plane);
    *static_cast<uint8_t *>(dst) = *static_cast<const uint8_t *>(src) + *static_cast<const int *>(layout);
}

void check_prefetch() {
    std::vector<float> w(160*2048), prev(w.size()), bias(160);
    std::vector<uint8_t> source(3*plane*4);
    for (int i=0; i<12; ++i) source[i*plane] = i;
    w[2048] = 2.f;
    prev[4096] = 5.f;
    bias[3] = 0.6f;
    Tensor p{w.data()}, q{prev.data()}, s{source.data()}, b{bias.data()};
    std::array<Layer,28> layers;
    layers.fill({&p,&q,&s,&b});
    int layouts[3] = {10,20,30};
    const int * banks[] = {layouts,layouts+1,layouts+2};
    MoeLcoPrefetch worker(layers, banks, pack, [](Tensor * t, void * out, size_t, size_t bytes){
        std::memcpy(out, t->data, bytes);
    });
    std::array<float,2048> input{};
    input[0] = 1;
    int32_t slots[160]{};
    slots[1] = slots[2] = slots[3] = 160;
    worker.route(2, input.data(), nullptr, 160);
    worker.route(1, input.data(), slots, 160);
    const auto end = std::chrono::steady_clock::now() + std::chrono::seconds(3);
    while (worker.completed.load() < 3 && std::chrono::steady_clock::now() < end)
        std::this_thread::yield();
    assert(worker.completed.load() == 3 && worker.pieces.load() == 9);
    worker.route(2, input.data(), nullptr, 160);
    MoeTransferPool::Segment job{nullptr,nullptr,plane,nullptr,pack};
    assert(!worker.assign(job,0,0));
    for (int e=1; e<=3; ++e) for (int k=0; k<3; ++k) {
        assert(worker.assign(job,e,k) && !job.pack);
        assert(*static_cast<const uint8_t *>(job.src) == 3*e+k+layouts[k]);
    }
    assert(worker.hits == 3);
    worker.route(3,nullptr,nullptr,160);
    assert(!worker.assign(job,1,0));
    // A cancelled graph or replaced request must not publish into the next layer.
    for (int i=0;i<100;++i) {
        worker.route(1,input.data(),slots,160);
        worker.route(4,input.data(),nullptr,160);
        assert(!worker.assign(job,1,0));
    }
    worker.route(1,input.data(),slots,160);
}
}

int main() { check_prefetch(); }
