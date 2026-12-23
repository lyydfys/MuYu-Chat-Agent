// Offline lossless accelerator sidecar. Never modify, remove or truncate the GGUF.
#include "gguf.h"
#include "htp-repack.h"
#include "moe_tile_layout.hpp"
#include "moe_tile_index.hpp"
extern "C" {
#include "hash/sha256/sha256.h"
}

#include <algorithm>
#include <array>
#include <charconv>
#include <csignal>
#include <cstdio>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <memory>
#include <numeric>
#include <random>
#include <sstream>
#include <stdexcept>
#include <sys/stat.h>
#include <vector>
#ifdef _WIN32
#include <io.h>
#else
#include <unistd.h>
#endif

namespace {
using Layout = mca::llama::MoeTileLayout;
using Index = mca::llama::MoeTileIndex;
namespace fs = std::filesystem;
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
using Tensors = std::vector<std::array<Expert, Layout::parts>>;

struct SourceStamp {
    fs::path path;
    uint64_t length;
    fs::file_time_type modified;
    explicit SourceStamp(const char *name) :
            path(name), length(fs::file_size(path)), modified(fs::last_write_time(path)) {}
    void check() const {
        require(length == fs::file_size(path) && modified == fs::last_write_time(path), "source changed");
    }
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

// A row contains one absolute layer number and its ordered logical expert IDs.
// The selection only controls a cache file. The GGUF still holds every expert.
using Order = std::vector<std::vector<unsigned>>;
Order read_order(Layout layout, unsigned count, const char *path) {
    require(layout.valid() && count && count <= Layout::experts, "invalid range or expert count");
    Order rows(layout.count, std::vector<unsigned>(count));
    if (!path) {
        for (auto &row : rows) std::iota(row.begin(), row.end(), 0u);
        return rows;
    }
    std::ifstream input(path);
    std::string line, field;
    for (uint32_t i = 0; i < rows.size(); ++i) {
        require(bool(std::getline(input, line)) && line.size() <= 4096, "missing or oversized order row");
        std::istringstream row(line);
        require(bool(row >> field) && number(field) == layout.first + i, "wrong layer in order file");
        std::array<bool, Layout::experts> seen{};
        for (auto &expert : rows[i]) {
            require(bool(row >> field), "missing expert ID");
            expert = number(field);
            require(expert < Layout::experts && !seen[expert], "invalid or repeated expert ID");
            seen[expert] = true;
        }
        require(!(row >> field), "extra expert ID");
    }
    require(!std::getline(input, line) && input.eof(), "extra order row");
    return rows;
}

Index::Digest digest(std::ifstream &input, uint64_t length) {
    sha256_t context{};
    sha256_init(&context);
    std::vector<uint8_t> block(1 << 20);
    for (uint64_t pos = 0; pos < length;) {
        const auto bytes = std::min<uint64_t>(block.size(), length - pos);
        input.read(reinterpret_cast<char *>(block.data()), bytes);
        require(input.good(), "source digest read failed");
        sha256_update(&context, block.data(), size_t(bytes));
        pos += bytes;
    }
    Index::Digest result{};
    sha256_final(&context, result.data());
    return result;
}

// Keep the final path absent until the complete cache is durable and verified.
// A hard-link publication is atomic and cannot overwrite another file,
// including an aliased model, a symlink or a concurrently created output.
class Output {
public:
    explicit Output(const char *name) : target_(name) {
        require(!fs::exists(target_), "choose a new output file");
        temp_ = target_;
        temp_ += ".partial-" + std::to_string(std::random_device{}());
        file_ = std::fopen(temp_.string().c_str(), "wbx");
        require(file_ != nullptr, "cannot create temporary output");
    }
    Output(const Output &) = delete;
    Output &operator=(const Output &) = delete;
    ~Output() {
        if (file_) std::fclose(file_);
        std::error_code ec;
        fs::remove(temp_, ec);
    }
    void write(const void *bytes, size_t n) {
        require(std::fwrite(bytes, 1, n, file_) == n, "short write");
    }
    void rewind() { require(std::fseek(file_, 0, SEEK_SET) == 0, "output rewind failed"); }
    void seal(uint64_t expected) {
        require(std::fflush(file_) == 0, "flush failed");
#ifdef _WIN32
        require(_commit(_fileno(file_)) == 0, "output sync failed");
#else
        require(fsync(fileno(file_)) == 0, "output sync failed");
#endif
        auto *stream = file_;
        file_ = nullptr;
        require(std::fclose(stream) == 0 && fs::file_size(temp_) == expected, "incomplete output");
    }
    const fs::path &path() const { return temp_; }
    void publish() {
        fs::create_hard_link(temp_, target_);
#ifndef _WIN32
        const auto dir = target_.has_parent_path() ? target_.parent_path() : fs::path(".");
        const int fd = open(dir.c_str(), O_RDONLY | O_CLOEXEC | O_DIRECTORY);
        require(fd >= 0, "cannot open output directory for sync");
        const int status = fsync(fd);
        close(fd);
        require(status == 0, "directory sync failed");
#endif
    }
private:
    fs::path target_, temp_;
    FILE *file_ = nullptr;
};

void verify_published_bytes(const fs::path &path, const Index &expected, const Order &order) {
    Index index;
    std::ifstream input(path, std::ios::binary);
    const auto read = [&](uint64_t offset, void *dst, size_t length) {
        input.seekg(static_cast<std::streamoff>(offset));
        input.read(static_cast<char *>(dst), length);
        return input.good();
    };
    require(index.load(fs::file_size(path), read) && index.header() == expected.header(), "bad output index");
    std::vector<uint8_t> buf(Layout::stride);
    for (unsigned i = 0; i < order.size(); ++i) {
        for (const auto expert : order[i]) {
            for (unsigned p = 0; p < Layout::parts; ++p) {
                const auto key = (i * Layout::experts + expert) * Layout::parts + p;
                require(read(index.offset(key), buf.data(), buf.size()) &&
                        index.agrees(key, XXH3_128bits(buf.data(), buf.size())), "bad packed projection");
            }
        }
    }
}

// Stream mode never publishes a named file. A regular output would bypass
// the exclusive, verified hard-link protocol above. Keep all text on stderr.
void check_pipe() {
#ifdef _WIN32
    const int fd = _fileno(stdout);
    struct _stat64 st{};
    require(fd >= 0 && !_isatty(fd), "refusing binary output to a terminal");
    require(_fstat64(fd, &st) == 0 && (st.st_mode & _S_IFMT) == _S_IFIFO, "--stream needs a pipe");
    require(_setmode(fd, _O_BINARY) >= 0, "cannot set binary stdout");
#else
    struct stat st{}, err{};
    require(!isatty(STDOUT_FILENO), "refusing binary output to a terminal");
    require(fstat(STDOUT_FILENO, &st) == 0 && S_ISFIFO(st.st_mode), "--stream needs a pipe");
    require(fstat(STDERR_FILENO, &err) == 0 && (st.st_dev != err.st_dev || st.st_ino != err.st_ino),
            "keep stderr separate from the output pipe");
    require(std::signal(SIGPIPE, SIG_IGN) != SIG_ERR, "cannot handle broken pipes");
#endif
}

void read_packed(std::ifstream &input, const Expert &tensor, unsigned e,
                 std::vector<uint8_t> &raw, std::vector<uint8_t> &tiled) {
    input.seekg(static_cast<std::streamoff>(tensor.start + e * uint64_t(Layout::stride)));
    input.read(reinterpret_cast<char *>(raw.data()), raw.size());
    require(input.good(), "source read failed");
    htp_pack_expert_tiles(&tensor.bank, tiled.data(), raw.data(), raw.size());
}

// A pipe cannot seek back to its header. Pass one has already proved the
// inverse mapping for every projection and prepared the complete directory.
// Pass two checks each exact physical position and fingerprint before write.
void stream_index(std::ifstream &input, const SourceStamp &source, const Tensors &tensors,
                  const Index &index, const Order &order) {
    const auto header = index.header();
    uint64_t bytes = 0;
    auto emit = [&](const void *data, size_t n) {
        require(std::fwrite(data, 1, n, stdout) == n && !std::ferror(stdout), "stream write failed");
        bytes += n;
    };
    std::vector<uint8_t> raw(Layout::stride), tiled(raw.size());
    source.check();
    emit(header.data(), header.size());
    emit(index.pages(), index.directory_bytes());
    for (unsigned i = 0; i < order.size(); ++i) {
        source.check();
        for (const auto expert : order[i]) {
            for (unsigned p = 0; p < Layout::parts; ++p) {
                const auto key = (i * Layout::experts + expert) * Layout::parts + p;
                require(index.offset(key) == bytes, "stream projection position mismatch");
                read_packed(input, tensors[i][p], expert, raw, tiled);
                require(index.agrees(key, XXH3_128bits(tiled.data(), tiled.size())),
                        "stream projection changed between passes");
                emit(tiled.data(), tiled.size());
            }
        }
        std::cerr << "streamed layer=" << i + index.range().first << " experts=" << order[i].size() << '\n';
    }
    require(bytes == index.size() && std::fflush(stdout) == 0 && !std::ferror(stdout),
            "incomplete output stream");
    source.check();
}

void pack(const char *path, const char *out, const Layout &layout, const Order &order, bool indexed) {
    const bool stream = std::string(out) == "--stream";
    const bool verify_only = std::string(out) == "--verify-only";
    const SourceStamp source(path);
    std::unique_ptr<gguf_context, decltype(&gguf_free)> model(
            gguf_init_from_file(path, {true, nullptr}), gguf_free);
    require(bool(model), "cannot open GGUF");
    std::ifstream input(path, std::ios::binary);
    Tensors tensors(layout.count);
    for (uint32_t i = 0; i < layout.count; ++i) {
        for (uint32_t j = 0; j < Layout::parts; ++j) {
            tensors[i][j] = lookup(model.get(), i + layout.first, j, source.length);
        }
    }
    std::unique_ptr<Output> dest;
    if (!verify_only && !stream) dest.reset(new Output(out));
    Index index;
    if (indexed) {
        require(index.create(layout, uint32_t(order[0].size()), source.length, digest(input, source.length)),
                "invalid index shape");
        source.check();
        if (dest) {
            dest->write(Index::Header{}.data(), sizeof(Index::Header));
            dest->write(index.pages(), index.directory_bytes());
        }
    } else if (dest) {
        dest->write(layout.header().data(), Layout::header_bytes);
    }
    std::vector<uint8_t> raw(Layout::stride), tiled(raw.size()), restored(raw.size());
    for (uint32_t i = 0; i < layout.count; ++i) {
        for (uint32_t ordinal = 0; ordinal < order[i].size(); ++ordinal) {
            const auto e = order[i][ordinal];
            std::array<XXH128_hash_t, Layout::parts> hashes{};
            for (unsigned p = 0; p < Layout::parts; ++p) {
                const auto &tensor = tensors[i][p];
                read_packed(input, tensor, e, raw, tiled);
                auto view = tensor.bank;
                view.data = tiled.data();
                view.ne[2] = 1;
                view.nb[3] = view.nb[2];
                htp_unpack_tensor_tiled(restored.data(), &view, 0, restored.size());
                require(raw == restored, "Q2_K inverse mismatch");
                if (indexed) hashes[p] = XXH3_128bits(tiled.data(), tiled.size());
                if (dest) dest->write(tiled.data(), tiled.size());
            }
            if (indexed) require(index.record(i + layout.first, e, ordinal, hashes), "bad projection record");
        }
        std::cerr << "verified layer=" << i + layout.first << " experts=" << order[i].size() << '\n';
    }
    source.check();
    if (indexed) {
        require(index.complete(), "incomplete index");
        if (stream) stream_index(input, source, tensors, index, order);
        if (dest) {
            dest->rewind();
            dest->write(index.header().data(), sizeof(Index::Header));
            dest->write(index.pages(), index.directory_bytes());
        }
    }
    const auto length_out = indexed ? index.size() : layout.size();
    if (dest) {
        dest->seal(length_out);
        if (indexed) verify_published_bytes(dest->path(), index, order);
        source.check();
        dest->publish();
    }
    std::cerr << "verified bytes=" << length_out - (indexed ? index.payload() : Layout::header_bytes)
              << " published=" << (dest ? length_out : 0);
    if (stream) std::cerr << " streamed=" << length_out;
    std::cerr << '\n';
}
} // namespace

int main(int argc, char **argv) {
    if ((argc != 5 && argc != 7 && argc != 9) ||
            (argc == 5 && std::string(argv[2]) == "--stream") ||
            (argc >= 7 && std::string(argv[5]) != "--indexed") ||
            (argc == 9 && std::string(argv[7]) != "--order")) {
        std::cerr << "usage: mca_pack_experts SHARD1 NEW_OUTPUT|--verify-only FIRST_LAYER LAYER_COUNT"
                  << " [--indexed EXPERTS_PER_LAYER [--order ORDER_TXT]]\n"
                  << "       mca_pack_experts SHARD1 --stream FIRST_LAYER LAYER_COUNT"
                  << " --indexed EXPERTS_PER_LAYER [--order ORDER_TXT] | LOCAL_SINK\n";
        return 2;
    }
    try {
        if (std::string(argv[2]) == "--stream") check_pipe();
        const Layout layout{number(argv[3]), number(argv[4])};
        const auto count = argc >= 7 ? number(argv[6]) : Layout::experts;
        const auto order = read_order(layout, count, argc == 9 ? argv[8] : nullptr);
        pack(argv[1], argv[2], layout, order, argc >= 7);
        return 0;
    } catch (const std::exception &ex) {
        std::cerr << ex.what() << std::endl;
        return 1;
    }
}
