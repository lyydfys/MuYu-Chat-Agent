#include "htp-repack.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <thread>
#include <vector>

// The shared scratch-size expressions use sizeof(__fp16) and never perform
// FP16 arithmetic. The host test also runs on x86 compilers without __fp16.
#if !defined(__arm__) && !defined(__aarch64__) && !defined(__clang__)
#define __fp16 uint16_t
#endif
#include "htp-mca-solver.h"

using mca_htp::Shape;

static bool compare(const Shape & s, bool & supported) {
    size_t mc = 0, nc = 0, bytes = 0;
    int workers = 0;
    supported = s.glu ?
        htp_mm_hmx_solve_2d_params_glu(s.kernel, s.weight, s.k, s.n, s.m, s.cost_rows, s.hvx,
            s.pipeline, s.tile, s.output, s.scale, s.norm, s.budget, &mc, &nc, &workers, &bytes) :
        htp_mm_hmx_solve_2d_params_ex_scaled(s.kernel, s.weight, s.k, s.id_rows, s.n, s.m,
            s.cost_rows, s.hvx, s.pipeline, s.indexed, s.tile, s.bias, s.scale, s.norm,
            s.input, s.output, s.budget, &mc, &nc, &workers, &bytes);
    for (int i = 0; i < 2; ++i) {
        size_t rm = 0, rn = 0, rb = 0;
        int rw = 0;
        const bool ok = mca_htp::solve(s, &rm, &rn, &rw, &rb);
        if (supported != ok || (ok && (rm != mc || rn != nc || rb != bytes || rw != workers))) return false;
    }
    return true;
}

static bool run(unsigned offset) {
    unsigned legal = 0, rejected = 0;
    const unsigned tile = htp_tensor_get_tile_padded_size(GGML_TYPE_Q4_K);
    for (unsigned i = 0; i < 320; ++i) {
        const unsigned id = (i + offset) % 320;
        const bool glu = id % 3 == 1;
        const bool indexed = !glu && id % 4 == 2;
        const bool pipeline = !indexed && (id & 1);
        const uint32_t k = id % 5 ? 2048 : 4096;
        const uint32_t n = id % 7 ? 12288 : 248320;
        const int type = id & 8 ? HTP_MM_KERNEL_HMX_W8A8_2D : HTP_MM_KERNEL_HMX_F16_2D;
        const Shape shape{type, GGML_TYPE_Q4_K, k, indexed ? 32u : 0u, n, id & 16 ? 64u : 32u,
            1 + id % 8, int(2 + id % 5), pipeline, indexed, tile, !glu && !pipeline ? 128u : 0u,
            id & 32 ? 128u : 0u, id & 64 ? htp_mm_fused_norm_vtcm_bytes(k) : 0u,
            pipeline && !glu ? 4u : 0u, id & 128 ? 2u : 4u, glu, 0};
        // All budgets for a given shape intentionally collide. Test a hit,
        // the VTCM guard, rollover, and the same key under different limits.
        for (auto budget : {4096u, 512u, 0u, 1024u, 2048u, 3072u, 4096u}) {
            Shape s = shape;
            s.budget = budget * 1024;
            bool ok = false;
            if (!compare(s, ok)) return false;
            if (ok) ++legal; else ++rejected;
        }
    }
    std::printf("HMX solver reference, legal=%u rejected=%u\n", legal, rejected);
    return legal > 300 && rejected >= 320;
}

static bool projection_cases() {
    unsigned ok[2]{};
    const unsigned tile = htp_tensor_get_tile_padded_size(GGML_TYPE_Q8_0);
    for (unsigned k : {8192u, 256u}) {
        for (unsigned rows = 1; rows <= 9; ++rows) {
            for (unsigned kib : {0u, 64u, 1024u, 2048u, 4096u, 8192u}) {
                for (unsigned hvx : {2u, 4u, 6u, 8u}) {
                    Shape s{HTP_MM_KERNEL_HMX_W8A8_2D, GGML_TYPE_Q8_0, k, 0, k == 8192 ? 288u : 8192u,
                        32, rows, int(hvx), true, false, tile, 0, 0, 0, 0, 4, false, kib * 1024u};
                    htp_mm_kernel_params plan{};
                    plan.n_chunk = 123;
                    if (!mca_htp::projection_pipeline(s, plan)) {
                        if (plan.n_chunk != 123 || plan.flags) return false;
                        continue;
                    }
                    if (rows < 5 || rows > 8 || plan.m_chunk != 64 || plan.n_chunk % 32 ||
                            !plan.n_chunk || !plan.n_act_hvx || plan.n_act_hvx > hvx ||
                            plan.vtcm_size > s.budget || plan.flags != HTP_MM_FLAG_PIPELINE ||
                            plan.n_chunk * 2 >= s.n) return false;
                    htp_mm_hmx_vtcm_layout layout{};
                    htp_mm_hmx_vtcm_layout_build_ex_scaled(&layout, s.kernel, s.weight, k, 64,
                            plan.n_chunk, 1, true, plan.n_act_hvx, tile, 0, 0, 0, 4, 0);
                    if (layout.total_bytes != plan.vtcm_size) return false;
                    ++ok[k == 256];
                }
            }
        }
    }
    std::printf("Q8 HMX layouts: 8192x260=%u 256x8192=%u\n", ok[0], ok[1]);
    return ok[0] && ok[1];
}

int main() {
    if (!projection_cases()) return 2;
    bool other = false;
    std::thread thread([&] { other = run(101); });
    const bool ok = run(0);
    thread.join();
    return ok && other ? 0 : 1;
}
