#if !defined(__clang__)
#define __fp16 uint16_t
#endif
#include "htp/mmid-sparse.h"
#include "htp-mca-partition.h"
#include "moe_transfer_pool.hpp"

#include <array>
#include <cstdio>
#include <cstdlib>

using Pool = mca::llama::MoeTransferPool;

static void check(bool ok) {
    if (!ok) std::abort();
}

// The second submission is the only event that unblocks the down reads.
// A final join before it would deadlock. No timing or sleep assumptions.
struct DownSource final : Pool::PackedSource {
    std::mutex mutex;
    std::condition_variable cv;
    bool released = false;
    bool read(std::size_t, const Pool::Segment & job) noexcept override {
        std::unique_lock<std::mutex> lock(mutex);
        cv.wait(lock, [&]{ return released; });
        std::memcpy(job.dst, job.src, job.bytes);
        return true;
    }
    void release() {
        std::lock_guard<std::mutex> lock(mutex);
        released = true;
        cv.notify_all();
    }
};

struct Layer {
    Pool::Ticket ticket;
    DownSource source;
    unsigned joins = 0;
    explicit Layer(Pool & pool) : ticket(pool.begin()) {}
    static uint32_t ready(void * p, bool assist) {
        check(!assist);
        return static_cast<Layer *>(p)->ticket.ready();
    }
    static uint32_t front(void * p) {
        return static_cast<Layer *>(p)->ticket.pending_down();
    }
    static void join(void * p, bool launched) {
        auto & layer = *static_cast<Layer *>(p);
        check(launched && ++layer.joins == 1 && layer.source.released);
        layer.ticket.wait();
    }
};

// Use the production DSP slot decoder and a scalar projection oracle.
// Repeated IDs across rows must preserve their original reduction positions.
struct Session {
    Layer & layer;
    int * bank;
    uint32_t last_error = HTP_STATUS_OK;
    unsigned flushes = 0;
    std::array<int32_t, 64> ids{};
    std::array<int, 64> product{};
    bool can_probe() const { return true; }
    bool prefix_finished() const { return true; }
    void enqueue_op(const htp_opnode & node) {
        htp_mmid_mapping map{};
        htp_mmid_sparse scratch{};
        check(htp_mmid_sparse_map(&map, &scratch, ids.data(), 8, 8, node.params));
        for (unsigned j = 0; j < map.n_active; ++j) {
            const unsigned slot = map.active[j];
            check((slot < 4) == (flushes == 0));
            for (unsigned r = 0; r < map.matrix_row_counts[j]; ++r) {
                const auto & row = map.matrix_rows[j * map.mapping_stride + r];
                auto & dst = product[8 * row.i2 + row.i1];
                check(!dst);
                dst = bank[slot] * bank[8 + slot];
            }
        }
    }
    void flush_async() {
        check(!layer.joins);
        if (++flushes == 2) layer.source.release();
    }
};

int main() {
    ggml_init_params params{};
    params.mem_size = 1024 * 1024;
    auto * ctx = ggml_init(params);
    check(ctx != nullptr);
    auto tensor = [&]{ return ggml_new_tensor_1d(ctx, GGML_TYPE_I32, 8); };
    ggml_tensor * banks[] = {tensor(), tensor(), tensor()};
    htp_opnode pair{};
    pair.opcode = HTP_OP_MUL_MAT_ID_NX;
    pair.inputs = {ggml_view_1d(ctx, banks[0], 8, 0), ggml_view_1d(ctx, banks[1], 8, 0), tensor(), tensor()};
    pair.outputs = {tensor(), tensor()};
    pair.kparams<htp_mm_kernel_params>()->n_weights = 2;
    pair.kparams<htp_mm_kernel_params>()->flags = HTP_MM_FLAG_Q2K_SPARSE;
    const uint16_t slots[] = {4, 5, 6, 7};
    ggml_cgraph graph{};
    graph.uid = 1;
    mca_htp::ReadyState stats{};
    for (unsigned workers : {1u, 2u, 5u}) {
        Pool pool(workers);
        for (int pass = 0; pass < 64; ++pass) {
            int weights[24]{}, cache[24]{};
            Pool::Segment jobs[12]{};
            Layer layer(pool);
            for (int i = 0; i < 24; ++i) {
                weights[i] = 1 + i + pass;
                if (i % 8 < 4) cache[i] = weights[i];
                else {
                    auto & job = jobs[4 * (i / 8) + i % 8 - 4];
                    job = {cache + i, weights + i, sizeof(int)};
                    if (i >= 16) job.source = &layer.source;
                }
            }
            check(layer.ticket.publish_gate_up_first(jobs, 4));
            Session queue{layer, cache};
            for (int i = 0; i < 64; ++i) queue.ids[i] = (i + pass + i / 8) % 8;
            mca_htp::ExpertFence fence;
            check(fence.bind_staged(&graph, Layer::join, &layer, slots, 4, Layer::ready, Layer::front, banks));
            int64_t us = 0;
            check(mca_htp_submit_experts(queue, fence, stats, pair, nullptr, [&]{ return ++us; }));
            check(queue.flushes == 2 && layer.joins == 1 && !layer.ticket.active());
            for (int i = 0; i < 64; ++i) {
                const int id = queue.ids[i];
                check(queue.product[i] * cache[16 + id] == weights[id] * weights[8 + id] * weights[16 + id]);
            }
        }
    }
    check(stats.gate_checks == 192 && stats.gate_flushes == 192);
    ggml_free(ctx);
    std::puts("192 projection pipelines, 12288 exact rows, down blocked until second submit");
}
