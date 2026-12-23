#pragma once
#include "moe_transfer_pool.hpp"
#include <atomic>
#include <cmath>
#include <numeric>
#ifdef __aarch64__
#include <arm_neon.h>
#endif

namespace mca::llama {

// The worker only reads immutable mmap data and writes private packed tiles.
// It never touches a live slot or calls the backend. A late result expires
// at the next router boundary, without delaying the mandatory copy.
class MoeLcoPrefetch final {
    using Pool = MoeTransferPool;
    static constexpr int dim = 2048, count = 160, limit = 3;
    static constexpr size_t plane = 450560;
    using Input = std::array<float, dim>;
    struct Request {
        int target = 0;
        uint64_t epoch = 0;
        Input now{}, prev{};
        std::array<bool, count> missing{};
    };
    struct Tile {
        alignas(128) uint8_t data[3 * plane];
        std::atomic<uint64_t> epoch{0};
        int expert = -1;
    };
    struct Source {
        const float * pred = nullptr;
        const float * prev = nullptr;
        const uint8_t * base = nullptr;
        std::array<float, count> bias{};
    };
    std::array<Source, 28> layers_{};
    std::array<Input, 28> history_{};
    std::array<const void *, 3> banks_{};
    Pool::Pack pack_;
    std::unique_ptr<Tile[]> tiles_{new Tile[2 * limit]};
    std::mutex mutex_;
    std::condition_variable cv_;
    Request pending_{};
    bool stop_ = false, ready_ = false;
    std::atomic<uint64_t> generation_{1};
    std::thread worker_;
    int expected_ = -1;
    uint64_t active_ = 0;

    static float dot(const float * a, const float * b, const Request & r) {
#ifdef __aarch64__
        auto x = vdupq_n_f32(0), y = x;
        for (int j = 0; j < dim; j += 4) {
            x = vfmaq_f32(x, vld1q_f32(a+j), vld1q_f32(r.now.data()+j));
            y = vfmaq_f32(y, vld1q_f32(b+j), vld1q_f32(r.prev.data()+j));
        }
        return vaddvq_f32(vaddq_f32(x,y));
#else
        return std::inner_product(a, a+dim, r.now.begin(), 0.f) +
               std::inner_product(b, b+dim, r.prev.begin(), 0.f);
#endif
    }

    void run() {
        for (;;) {
            Request r;
            {
                std::unique_lock<std::mutex> lock(mutex_);
                cv_.wait(lock, [&]{ return ready_ || stop_; });
                if (stop_) return;
                r = pending_;
                ready_ = false;
            }
            const auto & s = layers_[r.target];
            std::array<float,count> scores;
            std::array<int,count> rank;
            for (int e = 0; e < count; ++e) {
                const float v = dot(s.pred + e*dim, s.prev + e*dim, r);
                const float score = 1.f / (1.f + std::exp(-v)) + s.bias[e];
                scores[e] = std::isfinite(score) ? score : -INFINITY;
                rank[e] = e;
            }
            std::partial_sort(rank.begin(), rank.begin()+12, rank.end(),
                    [&](int a,int b){ return scores[a] > scores[b]; });
            int n = 0;
            for (int i = 0; i < 12 && n < limit; ++i) {
                const int e = rank[i];
                if (!r.missing[e]) continue;
                if (generation_.load() != r.epoch) break;
                ++started;
                auto & tile = tiles_[(r.epoch % 2)*limit + n++];
                for (int k = 0; k < 3; ++k) {
                    if (generation_.load() != r.epoch) break;
                    pack_(banks_[k], tile.data + k*plane, s.base + (3*e+k)*plane, plane);
                    ++pieces;
                }
                if (generation_.load() != r.epoch) break;
                tile.expert = e;
                tile.epoch.store(r.epoch, std::memory_order_release);
                ++completed;
            }
        }
    }

public:
    uint64_t issued = 0, hits = 0;
    std::atomic<uint64_t> started{0}, completed{0}, pieces{0};

    template<typename Layers, typename Banks, typename Read>
    MoeLcoPrefetch(const Layers & layers, const Banks & banks, Pool::Pack pack, Read read) : pack_(pack) {
        for (int k = 0; k < 3; ++k) banks_[k] = banks[k];
        for (int i = 1; i < 28; ++i) {
            auto & s = layers_[i];
            s.pred = static_cast<const float *>(layers[i].lco_pred->data);
            s.prev = static_cast<const float *>(layers[i].lco_prev->data);
            s.base = static_cast<const uint8_t *>(layers[i].lco_packed->data);
            read(layers[i].ffn_exp_probs_b, s.bias.data(), 0, sizeof(s.bias));
        }
        worker_ = std::thread([this]{ run(); });
    }
    ~MoeLcoPrefetch() {
        ++generation_;
        {
            std::lock_guard<std::mutex> lock(mutex_);
            stop_ = true;
        }
        cv_.notify_one();
        worker_.join();
    }

    // Owner has joined the previous transfer before rotating the two banks.
    void route(int layer, const float * input, const int32_t * slots, int capacity) {
        const auto epoch = generation_.fetch_add(1);
        active_ = expected_ == layer && input ? epoch : 0;
        expected_ = -1;
        if (!input) { history_[layer].fill(0); return; }
        std::copy_n(input, dim, history_[layer].begin());
        if (!slots || layer >= 27) return;
        {
            std::lock_guard<std::mutex> lock(mutex_);
            pending_.now = history_[layer];
            pending_.prev = history_[layer+1];
            pending_.target = expected_ = layer+1;
            pending_.epoch = epoch+1;
            for (int e = 0; e < count; ++e) pending_.missing[e] = slots[e] >= capacity;
            ready_ = true;
            ++issued;
        }
        cv_.notify_one();
    }

    bool assign(Pool::Segment & job, int e, size_t k) {
        if (!active_ || k >= 3 || job.bytes != plane) return false;
        for (int i = 0; i < limit; ++i) {
            auto & t = tiles_[(active_%2)*limit+i];
            if (t.epoch.load(std::memory_order_acquire) != active_ || t.expert != e) continue;
            job.src = t.data + k*plane;
            job.pack = nullptr;
            if (k == 2) ++hits;
            return true;
        }
        return false;
    }
};
} // namespace mca::llama
