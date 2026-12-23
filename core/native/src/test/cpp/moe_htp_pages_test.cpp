#include "htp-mca-pages.h"
#include "htp/mmap-index.h"
#include "htp/mmid-page-map.h"

#include <array>
#include <cstdio>
#include <cstdlib>
#include <cstring>

static void check(bool ok, const char *message) {
    if (ok) return;
    std::fprintf(stderr, "Page descriptor: %s\n", message);
    std::abort();
}

static void mappings() {
    htp_mmap_index index{};
    htp_mmap table[HTP_MAX_MMAPS]{};
    htp_mmap_reuse reuse{};
    // Deliberate worst-case collision chain, including high-bit slots.
    unsigned fd = 0;
    for (unsigned i = 0; i < HTP_MAX_MMAPS; ++i) {
        while (htp_map_bucket(++fd) != 0) {}
        auto &m = table[i];
        m.size = 100 + i;
        m.base = 0x100000000ull + 4096 * i;
        m.fd = fd;
        m.flags = i % 2;
        htp_map_publish(&index, fd, i);
        if (i & 1) htp_map_pin(&reuse, i);
    }
    for (unsigned i = 0; i < HTP_MAX_MMAPS; ++i) {
        const auto &m = table[i];
        check(htp_map_lookup(&index, table, m.fd, m.flags, m.size) == int(i), "collision lookup");
        check(htp_map_lookup(&index, table, m.fd, m.flags, m.size + 1) == -1 &&
              htp_map_lookup(&index, table, m.fd, m.flags ^ 1, m.size) == -1, "mapping identity");
        check(htp_map_in_use(&reuse, i) == int(i & 1), "reuse bitmap");
        if (!(i & 1)) htp_map_remove(&index, m.fd, i);
    }
    for (unsigned i = HTP_MAX_MMAPS; i--;) {
        auto &m = table[i];
        check(htp_map_lookup(&index, table, m.fd, m.flags, 1) == ((i & 1) ? int(i) : -1), "chain after removal");
        if (i & 1) htp_map_remove(&index, m.fd, i);
        m.fd += 77;
        htp_map_publish(&index, m.fd, i);
        check(htp_map_lookup(&index, table, m.fd, m.flags, 1) == int(i), "FD reuse");
    }
}

static htp_mm_kernel_params kernel() {
    htp_mm_kernel_params k{};
    k.flags = HTP_MM_FLAG_Q2K_PAGES | HTP_MM_FLAG_Q2K_COMPACT | HTP_MM_FLAG_Q2K_STREAM | HTP_MM_FLAG_Q2K_SPARSE;
    k.kernel_type = HTP_MM_KERNEL_HVX_QUANT_ROW;
    k.tile_size = HTP_TENSOR_TILE_SIZE_Q2_K;
    k.n_weights = 2;
    return k;
}

static void full_mapping() {
    static_assert(sizeof(htp_mmid_page_scratch) + 1024 <= HTP_DDR_SPAD_SIZE);
    alignas(128) htp_mmid_page_scratch scratch{};
    std::array<int32_t, 256> ids{};
    htp_mmid_mapping map{};
    constexpr unsigned slots = 1760 + 132;
    // Exercise every token count, both a repeated hot set and 256 unique
    // routes. Use a non-monotonic walk through all three physical pages.
    for (unsigned nt = 1; nt <= 32; ++nt) {
        for (bool hot : {false, true}) {
            for (unsigned i = 0; i < nt * 8; ++i) {
                ids[i] = int32_t(slots - 1 - (hot ? ((i + i / 8) % 8) * 23 : (i * 191 % 256)));
            }
            check(htp_mmid_page_map(&map, &scratch, sizeof scratch, ids.data(), nt, slots), "full map");
            check(map.n_active == (hot ? 8 : nt * 8) && map.mapping_stride == nt &&
                  map.ids_data == ids.data() && !map.selected_rows && !map.n_selected && !map.n_skipped, "full shape");
            std::array<unsigned, 256> seen{};
            for (unsigned a = 0; a < map.n_active; ++a) {
                check(map.matrix_row_counts[a] == (hot ? nt : 1), "slot count");
                for (unsigned r = 0; r < map.matrix_row_counts[a]; ++r) {
                    const auto &row = map.matrix_rows[a * map.mapping_stride + r];
                    const unsigned index = row.i1 + 8 * row.i2;
                    check(row.i1 < 8 && row.i2 < nt && map.active[a] == unsigned(ids[index]), "scatter row");
                    ++seen[index];
                }
            }
            for (unsigned i = 0; i < nt * 8; ++i) check(seen[i] == 1, "scatter coverage");
            for (int invalid : {-1, int(slots), ids[nt * 8 - 2]}) {
                ids[nt * 8 - 1] = invalid;
                check(!htp_mmid_page_map(&map, &scratch, sizeof scratch, ids.data(), nt, slots), "invalid full route");
            }
        }
    }
    for (int i = 0; i < 256; ++i) ids[i] = i;
    check(!htp_mmid_page_map(&map, &scratch, sizeof scratch - 1, ids.data(), 32, slots), "short scratch");
    check(!htp_mmid_page_map(&map, nullptr, sizeof scratch, ids.data(), 32, slots), "no scratch");
    check(!htp_mmid_page_map(&map, &scratch, sizeof scratch, ids.data(), 0, slots), "empty route");
    check(!htp_mmid_page_map(&map, &scratch, sizeof scratch, ids.data(), 33, slots), "too many rows");
}

static void wire() {
    constexpr unsigned stride = HTP_MM_Q2K_STRIDE;
    for (unsigned cols = 1; cols <= 2; ++cols) for (unsigned count = 1; count <= 3; ++count) {
        htp_tensor all[HTP_OP_MAX_INPUTS]{};
        const htp_tensor *src[HTP_OP_MAX_INPUTS]{};
        auto kp = kernel();
        auto &ids = all[cols + 1];
        auto &act = all[cols];
        act.type = HTP_TYPE_F32;
        act.ne[0] = cols == 1 ? 512 : 2048;
        act.ne[1] = cols == 1 ? 8 : 1;
        act.ne[3] = 1;
        src[cols] = &act;
        ids.type = HTP_TYPE_I32;
        ids.data = 0x20000;
        ids.ne[0] = 8; ids.ne[2] = ids.ne[3] = 1;
        ids.nb[0] = 4; ids.nb[1] = 32;
        auto shape = [&](unsigned n) {
            ids.ne[1] = act.ne[2] = n;
            ids.size = 32 * n;
        };
        shape(8);
        src[cols + 1] = &ids;
        for (unsigned p = 0; p < cols; ++p) {
            for (unsigned j = 0; j <= count; ++j) {
                const unsigned i = j ? htp_mmid_page_input(p, j - 1) : p;
                auto &w = all[i];
                w.data = uint64_t(i + 1) << 33;
                w.type = HTP_TYPE_Q2_K;
                w.flags = HTP_TENSOR_WEIGHT;
                w.ne[0] = cols == 1 ? 512 : 2048;
                w.ne[1] = cols == 1 ? 2048 : 512;
                w.ne[2] = j ? 44 : 1760;
                w.ne[3] = 1;
                w.nb[2] = stride;
                w.size = w.ne[2] * stride;
                src[i] = &w;
            }
        }
        const unsigned total = 1760 + count * 44;
        auto valid = [&] { return htp_mmid_slot_count(src, cols, &kp); };
        check(valid() == total, "descriptor slots");
        for (unsigned p = 0; p < cols; ++p) {
            for (unsigned s = 0; s < total; ++s) {
                const auto *w = s < 1760 ? src[p] : src[4 + p * 3 + (s - 1760) / 44];
                check(htp_mmid_page_address(src, p, s) == w->data + stride * (s < 1760 ? s : (s - 1760) % 44),
                      "64 bit plane address");
            }
            check(!htp_mmid_page_address(src, p, total), "next page absent");
        }
        int32_t rows[64]{};
        for (unsigned i = 0; i < 64; ++i) rows[i] = int32_t(total - i - 1);
        htp_mmid_sparse store{};
        htp_mmid_mapping map{};
        check(htp_mmid_sparse_map(&map, &store, rows, 8, valid(), nullptr) && map.n_active == 64, "last slots");
        rows[63] = int(total);
        check(!htp_mmid_sparse_map(&map, &store, rows, 8, valid(), nullptr), "slot beyond page");
        auto reject = [&](const char *reason) { check(valid() == 0, reason); };
        kp.flags |= HTP_MM_FLAG_FWHT; reject("FWHT"); kp = kernel();
        kp.n_hmx = 1; reject("HMX"); kp = kernel();
        kp.tile_size = 0; reject("unpacked"); kp = kernel();
        kp.kernel_type = HTP_MM_KERNEL_HVX_F16_F16_VTCM; reject("floating point"); kp = kernel();
        kp.flags &= ~HTP_MM_FLAG_Q2K_SPARSE; reject("not sparse"); kp = kernel();
        kp.scale_mask = 1; reject("scales"); kp = kernel();
        ids.ne[1] = 1; reject("inconsistent anchor"); ids.ne[1] = 9; reject("inconsistent prefill"); ids.ne[1] = 8;
        for (unsigned nt : {1u, 9u, 16u, 31u, 32u}) {
            shape(nt);
            if (nt != 1 || cols == 2) kp.flags = HTP_MM_FLAG_Q2K_PAGES;
            if (nt == 1 && cols == 2) kp.kernel_type = HTP_MM_KERNEL_HVX_QUANT_BLOCK;
            check(valid() == total, "full HVX");
            kp.flags |= HTP_MM_FLAG_Q2K_PARTIAL;
            reject("full partial");
            kp.flags = HTP_MM_FLAG_Q2K_PAGES;
            kp.n_hmx = 1;
            for (auto k : {HTP_MM_KERNEL_HMX_F16_2D, HTP_MM_KERNEL_HMX_W8A8_2D}) {
                kp.kernel_type = k;
                check(valid() == (nt == 1 ? 0 : total), "actual HMX threshold");
                kp.flags |= HTP_MM_FLAG_Q2K_PARTIAL;
                reject("partial HMX");
                kp.flags = HTP_MM_FLAG_Q2K_PAGES;
            }
            kp = kernel();
        }
        shape(0); reject("zero tokens");
        shape(33); reject("large prefill");
        shape(8);
        ids.size--; reject("short ID data"); shape(8);
        ids.nb[1] = 64; reject("ID stride"); ids.nb[1] = 32;
        check(htp_mmid_slot_count(src, 255, &kp) == 0, "unbounded projection count");
        const auto orig = all[4];
        all[4].size -= 1; reject("short plane"); all[4] = orig;
        all[4].data++; reject("misaligned plane"); all[4] = orig;
        all[4].data = UINT64_MAX - 127; reject("address overflow"); all[4] = orig;
        all[4].ne[0] ^= 1; reject("inconsistent shape"); all[4] = orig;
        src[4] = nullptr; reject("missing first page");
        kp.flags = 0;
        check(valid() == 1760, "ordinary mode");
    }
}

struct Session {
    int last_error = 1;
    bool fits = true;
    unsigned submitted = 0, ordinary = 0;
    htp_opnode captured;
    void enqueue_op(const htp_opnode &node, bool plain = true) {
        captured = node;
        if (plain) ++ordinary;
        else ++submitted;
    }
    bool can_submit_pages(const htp_opnode &) const { return fits; }
};

static void queue() {
    ggml_context *ctx = ggml_init({40 * ggml_tensor_overhead(), nullptr, true});
    mca_htp::ExpertPlanes pages;
    const ggml_tensor *views[3];
    for (unsigned p = 0; p < 3; ++p) {
        const int k = p == 2 ? 512 : 2048, n = p == 2 ? 2048 : 512;
        auto *b = ggml_new_tensor_3d(ctx, GGML_TYPE_Q2_K, k, n, 1761);
        ggml_format_name(b, "moe_cache.hvx5.%u", p);
        auto *v = ggml_view_3d(ctx, b, k, n, 1760, b->nb[1], b->nb[2], 0);
        ggml_format_name(v, "moe_cache.view.%u", p);
        ggml_hexagon_tensor_set_flags(v, HTP_TENSOR_WEIGHT | HTP_TENSOR_TILED);
        pages.base[p] = b;
        views[p] = v;
        for (unsigned j = 0; j < 3; ++j) pages.planes[j][p] = ggml_new_tensor_3d(ctx, GGML_TYPE_Q2_K, k, n, 44);
    }
    auto *ids = ggml_new_tensor_2d(ctx, GGML_TYPE_I32, 8, 6);
    auto *act = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 2048, 1, 6);
    auto *hidden = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, 512, 8, 6);
    htp_opnode pair(HTP_OP_MUL_MAT_ID_NX);
    pair.inputs = {views[1], views[0], act, ids};
    auto kp = kernel();
    kp.flags &= ~HTP_MM_FLAG_Q2K_PAGES;
    pair.set_kparams(kp);
    Session sess;
    uint64_t count = 0;
    auto q = mca_htp::PageQueue<Session>(sess, pages, count);
    q.enqueue_op(pair);
    check(sess.ordinary == 1 && count == 0, "unbound graph preserved");
    for (pages.count = 1; pages.count <= 3; ++pages.count) {
        q.enqueue_op(pair);
        check(!q.invalid && count == pages.count && pair.inputs.size() == 4 &&
              !(pair.kparams<htp_mm_kernel_params>()->flags & HTP_MM_FLAG_Q2K_PAGES), "plan immutable");
        for (unsigned j = 0; j < 3; ++j) {
            check(sess.captured.inputs[4+j] == (j < pages.count ? pages.planes[j][1] : nullptr), "up plane");
            check(sess.captured.inputs[7+j] == (j < pages.count ? pages.planes[j][0] : nullptr), "gate plane");
        }
    }
    pages.count = 3;
    htp_opnode down(HTP_OP_MUL_MAT_ID);
    kp.glu_op = HTP_OP_GLU_SWIGLU;
    down.inputs = {views[2], hidden, ids, hidden};
    down.set_kparams(kp);
    q.enqueue_op(down);
    check(!q.invalid && count == 4 && sess.captured.inputs[6] == pages.planes[2][2], "fused down");
    auto bad = down;
    auto detached = *views[2];
    detached.view_src = nullptr;
    bad.inputs[0] = &detached;
    q.enqueue_op(bad);
    check(q.invalid && count == 4 && sess.ordinary == 1, "missing view cannot enter ordinary path");
    auto retry = mca_htp::PageQueue<Session>(sess, pages, count);
    sess.fits = false;
    retry.enqueue_op(pair);
    check(retry.invalid && count == 4 && sess.submitted == 4, "address window checked before submit");
    ggml_free(ctx);
}

int main() {
    constexpr unsigned stream = HTP_MM_FLAG_Q2K_STREAM | HTP_MM_FLAG_Q2K_COMPACT | HTP_MM_FLAG_Q2K_SPARSE;
    for (unsigned flags : {stream, stream | HTP_MM_FLAG_Q2K_PARTIAL}) {
        check(!htp_mmid_packet_flags(flags), "fixed banks retain the vector-splat kernel");
        check(htp_mmid_packet_flags(flags | HTP_MM_FLAG_Q2K_PAGES), "paged packets remain eligible");
        check(!htp_mmid_packet_flags((flags | HTP_MM_FLAG_Q2K_PAGES) & ~HTP_MM_FLAG_Q2K_COMPACT),
              "paged packets require compact layout");
    }
    mappings();
    full_mapping();
    wire();
    queue();
    std::puts("MMID paging, sparse ID boundaries, 256 colliding FD entries and queue checks passed");
}
