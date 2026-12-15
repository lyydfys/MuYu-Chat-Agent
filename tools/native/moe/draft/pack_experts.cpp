// Offline lossless accelerator sidecar. Never modify, remove or truncate the GGUF.
#include "gguf.h"
#include "htp-repack.h"
#include "moe_tile_layout.hpp"

#include <algorithm>
#include <array>
#include <charconv>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <vector>

namespace {
using Layout = mca::llama::MoeTileLayout;
void require(bool ok, const char *message) { if (!ok) throw std::runtime_error(message); }

unsigned number(const std::string &str) {
    unsigned n = 0;
    const auto *end = str.data() + str.size();
    const auto result = std::from_chars(str.data(), end, n);
    require(result.ec == std::errc{} && result.ptr == end, "invalid layer range");
    return n;
}

struct Expert {
    ggml_tensor bank{};
    uint64_t start{};
};

Expert lookup(gguf_context *model, uint32_t layer, uint32_t part, uint64_t length) {
    const std::string name = Layout::name(layer, part);
    const auto id = gguf_find_tensor(model, name.c_str());
    require(id >= 0 && gguf_get_tensor_type(model, id) == GGML_TYPE_Q2_K, "need gate/up/down Q2_K");
    const auto *ne = gguf_get_tensor_ne(model, id);
    require(ne[0] == Layout::width(part) && ne[1] == Layout::rows(part) &&
            ne[2] == Layout::experts && ne[3] == 1, "wrong expert shape");
    const auto bytes = gguf_get_tensor_size(model, id);
    const auto offset = gguf_get_tensor_offset(model, id);
    const auto data = gguf_get_data_offset(model);
    require(bytes == Layout::stride * Layout::experts && data <= length &&
            offset <= length - data && bytes <= length - data - offset, "truncated tensor");
    Expert expert;
    expert.start = data + offset;
    auto &bank = expert.bank;
    bank.type = GGML_TYPE_Q2_K;
    std::copy_n(ne, 4, bank.ne);
    bank.nb[0] = ggml_type_size(bank.type);
    bank.nb[1] = ggml_row_size(bank.type, ne[0]);
    bank.nb[2] = Layout::stride;
    bank.nb[3] = bytes;
    ggml_set_name(&bank, ("moe_cache." + name).c_str());
    require(htp_expert_cache_bank(&bank), "unsupported tile layout");
    return expert;
}

void pack(const char *path, const char *out, const Layout &layout) {
    require(layout.valid(), "invalid range");
    std::unique_ptr<gguf_context, decltype(&gguf_free)> model(
            gguf_init_from_file(path, {true, nullptr}), gguf_free);
    require(bool(model), "cannot open GGUF");
    const auto length = std::filesystem::file_size(path);
    std::ifstream input(path, std::ios::binary);
    std::vector<std::array<Expert, Layout::parts>> tensors(layout.count);
    for (uint32_t i = 0; i < layout.count; ++i) {
        for (uint32_t j = 0; j < Layout::parts; ++j) {
            tensors[i][j] = lookup(model.get(), i + layout.first, j, length);
        }
    }
    // Exclusive creation also protects the input against an aliased output.
    std::unique_ptr<FILE, decltype(&std::fclose)> dest(std::fopen(out, "wbx"), std::fclose);
    require(bool(dest), "choose a new output file");
    const auto header = layout.header();
    auto write = [&](const auto &bytes) {
        require(std::fwrite(bytes.data(), 1, bytes.size(), dest.get()) == bytes.size(), "short write");
    };
    write(header);
    std::vector<uint8_t> raw(Layout::stride), tiled(raw.size()), restored(raw.size());
    for (uint32_t i = 0; i < layout.count; ++i) {
        for (uint32_t e = 0; e < Layout::experts; ++e) {
            for (const auto &tensor : tensors[i]) {
                input.seekg(static_cast<std::streamoff>(tensor.start + e * uint64_t(Layout::stride)));
                input.read(reinterpret_cast<char *>(raw.data()), raw.size());
                require(input.good(), "source read failed");
                htp_pack_expert_tiles(&tensor.bank, tiled.data(), raw.data(), raw.size());
                auto view = tensor.bank;
                view.data = tiled.data();
                view.ne[2] = 1;
                view.nb[3] = view.nb[2];
                htp_unpack_tensor_tiled(restored.data(), &view, 0, restored.size());
                require(raw == restored, "Q2_K inverse mismatch");
                write(tiled);
            }
        }
        std::cout << "verified layer=" << i + layout.first << " experts=" << Layout::experts << std::endl;
    }
    require(std::fclose(dest.release()) == 0 && std::filesystem::file_size(out) == layout.size(),
            "incomplete output");
    std::cout << "verified bytes=" << layout.size() - Layout::header_bytes << std::endl;
}
} // namespace

int main(int argc, char **argv) {
    if (argc != 5) {
        std::cerr << "usage: mca_pack_experts SHARD1 NEW_OUTPUT FIRST_LAYER LAYER_COUNT\n";
        return 2;
    }
    try {
        pack(argv[1], argv[2], {number(argv[3]), number(argv[4])});
        return 0;
    } catch (const std::exception &ex) {
        std::cerr << ex.what() << std::endl;
        return 1;
    }
}
