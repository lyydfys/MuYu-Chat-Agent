#pragma once

#include "ggml-cpp.h"
#include "moe_cache_budget.hpp"
#include "moe_page_plan.hpp"

#include <array>
#include <memory>
#include <new>

namespace mca::llama {

// All pages belong to a single llama_moe_cache. The normal ggml tensors,
// graph views and slot-map backing never move. The HTP extension borrows
// only a single layer's planes, ending at the next synchronized readback.
class MoeExpertPages {
    using L = MoeTileLayout;
    using Plan = MoePagePlan;
    struct Page {
        std::array<ggml_tensor, L::parts> planes{};
        ggml_backend_buffer_ptr buffer;
        bool allocate(ggml_backend_buffer_type_t type, ggml_tensor *const *banks) {
            // The HTP allocator adds a 4 KiB guard then rounds up to 2 MiB
            // for DMA64. The complete backing therefore costs exactly 44 MiB.
            buffer.reset(ggml_backend_buft_alloc_buffer(type, Plan::page_bytes - 4096));
            if (!buffer) return false;
            ggml_backend_buffer_set_usage(buffer.get(), GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
            auto *start = static_cast<uint8_t *>(ggml_backend_buffer_get_base(buffer.get()));
            const size_t span = Plan::slots * L::stride;
            const size_t offset = (128 - reinterpret_cast<uintptr_t>(start) % 128) % 128;
            if (!start || ggml_backend_buffer_get_size(buffer.get()) < offset + 3 * span) return false;
            start += offset;
            for (unsigned p = 0; p < L::parts; ++p) {
                auto &t = planes[p];
                const auto &b = *banks[p];
                t.type = b.type;
                for (int d = 0; d < 4; ++d) {
                    t.ne[d] = b.ne[d];
                    t.nb[d] = b.nb[d];
                }
                t.ne[2] = Plan::slots;
                t.nb[3] = span;
                ggml_format_name(&t, "moe_cache.page.%u", p);
                if (ggml_nbytes(&t) != span || ggml_backend_buffer_get_alloc_size(buffer.get(), &t) > span ||
                    ggml_backend_tensor_alloc(buffer.get(), &t, start + p * span) != GGML_STATUS_SUCCESS) return false;
            }
            return true;
        }
    };
public:
    using Bind = bool (*)(ggml_backend_t, ggml_tensor *const *, ggml_tensor *const *, unsigned, uint64_t *);
    using ReadMemory = int64_t (*)();
    struct Stats {
        uint64_t grows = 0, shrinks = 0, rebalances = 0, failures = 0, peak = 0;
        uint64_t hits = 0, fills = 0, samples = 0, attempts = 0, min_mib = 0, max_mib = 0;
    };

    MoeExpertPages(ggml_backend_t backend, ggml_backend_buffer_type_t type, Bind bind, size_t spare,
                   ReadMemory read_memory = available_memory_mib)
        : backend_(backend), type_(type), bind_(bind), read_memory_(read_memory) {
        plan_.configure(spare);
    }
    ~MoeExpertPages() { unbind(); }
    MoeExpertPages(const MoeExpertPages &) = delete;
    MoeExpertPages &operator=(const MoeExpertPages &) = delete;

    const Stats &stats() const { return stats_; }
    bool disabled() const { return disabled_; }
    bool prefetch_allowed() const {
        return negotiated_ && !disabled_ && !plan_.constrained() && (plan_.count() || plan_.target());
    }
    const Plan &plan() const { return plan_; }
    const Plan::Route &route() const { return route_; }
    size_t bytes() const { return size_t(plan_.count()) * Plan::page_bytes; }
    uint64_t submissions() const {
        uint64_t count = 0;
        bind_(backend_, nullptr, nullptr, 0, &count);
        return count;
    }

    void unbind() { bind_(backend_, nullptr, nullptr, 0, nullptr); }

    // Called once per selected layer, *after* the previous device fence.
    // Failure of an optional allocation never publishes a new logical ID.
    bool prepare(unsigned il, ggml_tensor *const *banks, const int32_t *ids, size_t n,
                 const int32_t *base, int32_t base_slots, int thermal) {
        unbind();
        const bool supported = n >= 8 && n <= Plan::routes && n % 8 == 0;
        if (!plan_.limit() || disabled_ || il >= L::layers || !banks || !ids || !base || base_slots < 256 ||
            base_slots > int32_t(L::layers * L::experts)) return false;
        for (unsigned p = 0; p < L::parts; ++p) {
            const auto *b = banks[p];
            if (!b || b->type != GGML_TYPE_Q2_K || b->ne[0] != L::width(p) || b->ne[1] != L::rows(p) ||
                b->ne[2] != base_slots + 1 || b->ne[3] != 1 || b->nb[2] != L::stride) return false;
        }
        if (!negotiated_) {
            // The protocol marker arrives with the first reply, after
            // context construction. Never commit pages before observing it.
            if (!bind_(backend_, banks, nullptr, 0, nullptr)) {
                if (++probes_ >= L::layers) {
                    ++stats_.failures;
                    disabled_ = true;
                }
                return false;
            }
            negotiated_ = true;
        }
        if (!ticks_ || (ticks_ % 128 == 0) || added_since_read_ >= 4) {
            sample(thermal);
        }
        ++ticks_;
        if (!supported) {
            plan_.bypass(il, ids, n);
            return false;
        }
        // Pre-fill from actual routing demand, not a full-window allocation.
        // Bound one router callback to two new slabs, or one on decode.
        const unsigned allowance = n > 64 ? 2u : 1u;
        for (unsigned i = 0; i < allowance && thermal < 2; ++i) {
            if (added_since_read_ >= 4) sample(thermal);
            if (!plan_.needs_page(il, ids, n, base, base_slots)) break;
            const unsigned before = plan_.pages(il);
            grow(il, banks, thermal);
            if (plan_.pages(il) <= before) break;
        }

        const unsigned count = plan_.pages(il);
        if (count) {
            std::array<ggml_tensor *, Plan::max_pages * L::parts> planes{};
            for (unsigned k = 0; k < count; ++k) {
                for (unsigned p = 0; p < L::parts; ++p)
                    planes[k * L::parts + p] = &storage_[il][k]->planes[p];
            }
            if (!bind_(backend_, banks, planes.data(), count, nullptr)) {
                ++stats_.failures;
                unbind();
                // Mapping refusal or a session reset. Invalidate the whole
                // optional directory before returning to shared-only IDs.
                disabled_ = true;
                plan_.pressure(0, thermal);
                reclaim();
                return false;
            }
        }
        if (!plan_.plan(il, ids, n, base, base_slots, count != 0, route_)) {
            unbind();
            return false;
        }
        stats_.hits += route_.n_hit;
        stats_.fills += route_.n_fill;
        if (!route_.extended()) {
            if (count) unbind();
            return false;
        }
        return true;
    }

    // Combine only at upload time. The shared LRU's miss sentinel equals
    // the first local slot, so it must never be used to detect page hits.
    const int32_t *publish(const int32_t *base) {
        for (unsigned e = 0; e < L::experts; ++e) {
            if (route_.map[e] < 0) route_.map[e] = base[e];
        }
        return route_.map.data();
    }

    void *destination(unsigned il, unsigned part, unsigned local_slot) const {
        auto &plane = storage_[il][local_slot / Plan::slots]->planes[part];
        return static_cast<uint8_t *>(plane.data) + size_t(local_slot % Plan::slots) * L::stride;
    }

private:
    void grow(unsigned il, ggml_tensor *const *banks, int thermal) {
        const unsigned k = plan_.pages(il);
        if (plan_.count() >= plan_.target()) {
            const int victim = plan_.donor(il);
            if (victim < 0) return;
            plan_.remove_last(victim);
            auto &last = storage_[victim][plan_.pages(victim)];
            if (plan_.added(il)) {
                storage_[il][k] = std::move(last);
                ++stats_.rebalances;
            } else {
                last.reset();
                ++stats_.shrinks;
            }
            return;
        }
        auto candidate = std::unique_ptr<Page>(new (std::nothrow) Page);
        ++stats_.attempts;
        if (!candidate || !candidate->allocate(type_, banks)) {
            ++stats_.failures;
            sample(thermal, true);
            return;
        }
        if (plan_.added(il)) {
            storage_[il][k] = std::move(candidate);
            ++stats_.grows;
            stats_.peak = std::max<uint64_t>(stats_.peak, bytes());
            ++added_since_read_;
        }
    }

    void sample(int thermal, bool failure = false) {
        const auto available = std::max<int64_t>(0, read_memory_());
        if (!stats_.samples++ || uint64_t(available) < stats_.min_mib) stats_.min_mib = available;
        stats_.max_mib = std::max(stats_.max_mib, uint64_t(available));
        added_since_read_ = 0;
        plan_.pressure(available, thermal, failure);
        reclaim();
    }
    void reclaim() {
        for (int il = plan_.reclaim_layer(); il >= 0; il = plan_.reclaim_layer()) {
            plan_.remove_last(il);
            storage_[il][plan_.pages(il)].reset();
            ++stats_.shrinks;
        }
    }

    ggml_backend_t backend_;
    ggml_backend_buffer_type_t type_;
    Bind bind_;
    ReadMemory read_memory_;
    bool disabled_ = false, negotiated_ = false;
    unsigned probes_ = 0;
    uint64_t ticks_ = 0;
    unsigned added_since_read_ = 0;
    Plan plan_;
    Plan::Route route_;
    Stats stats_;
    std::array<std::array<std::unique_ptr<Page>, Plan::max_pages>, L::layers> storage_;
};

} // namespace mca::llama
