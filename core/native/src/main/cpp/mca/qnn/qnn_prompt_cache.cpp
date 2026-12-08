#include "mca/qnn/qnn_prompt_cache.hpp"

#include <dirent.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

#include "qnn_controlnet_execution.hpp"

namespace mca {
namespace qnn {
namespace prompt_cache {

namespace {

constexpr char kMagic[4] = {'M', 'C', 'P', 'C'};
constexpr uint32_t kVersion = 1u;
constexpr size_t kMaxCacheEntries = 32u;
constexpr uint64_t kMaxCacheTotalBytes = 64ULL * 1024ULL * 1024ULL;

struct CacheHeader {
    char magic[4];
    uint32_t version;
    uint32_t mode;
    uint32_t seq_len;
    uint32_t hidden_dim;
    uint32_t pooled_dim;
    char fingerprint_prefix[16];
};

std::string build_cache_file_path(
        const std::string& cache_dir,
        const std::string& prompt_key,
        const std::string& encoder_fingerprint_hex,
        uint32_t mode,
        uint32_t seq_len) {
    if (cache_dir.empty()) return "";
    const std::string combined = std::to_string(mode) + ":" +
            std::to_string(seq_len) + ":" +
            encoder_fingerprint_hex + ":" +
            prompt_key;
    const std::string digest = mca::qnn::controlnet::sha256_hex_bytes(
            reinterpret_cast<const uint8_t*>(combined.data()),
            combined.size());
    if (digest.size() < 32u) return "";
    return cache_dir + "/prompt_" + digest.substr(0, 32u) + ".bin";
}

bool ensure_directory_exists(const std::string& path) {
    struct stat st {};
    if (stat(path.c_str(), &st) == 0) {
        return S_ISDIR(st.st_mode);
    }
#if defined(_WIN32)
    return false;
#else
    return ::mkdir(path.c_str(), 0700) == 0;
#endif
}

struct CacheEntryMeta {
    std::string path;
    uint64_t size = 0;
    time_t mtime = 0;
};

void enforce_cache_bounds(const std::string& cache_dir) {
#if !defined(_WIN32)
    DIR* dir = ::opendir(cache_dir.c_str());
    if (dir == nullptr) return;
    std::vector<CacheEntryMeta> entries;
    uint64_t total_bytes = 0;
    while (struct dirent* ent = ::readdir(dir)) {
        const std::string name(ent->d_name);
        if (name.rfind("prompt_", 0) != 0 || name.size() < 12 ||
            name.compare(name.size() - 4, 4, ".bin") != 0) {
            continue;
        }
        const std::string full = cache_dir + "/" + name;
        struct stat st {};
        if (stat(full.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) continue;
        const uint64_t size = static_cast<uint64_t>(std::max<off_t>(0, st.st_size));
        total_bytes += size;
        entries.push_back({full, size, st.st_mtime});
    }
    ::closedir(dir);

    if (entries.size() <= kMaxCacheEntries && total_bytes <= kMaxCacheTotalBytes) {
        return;
    }
    std::sort(entries.begin(), entries.end(), [](const CacheEntryMeta& a, const CacheEntryMeta& b) {
        return a.mtime < b.mtime;
    });
    size_t remaining = entries.size();
    for (const auto& entry : entries) {
        if (remaining <= kMaxCacheEntries && total_bytes <= kMaxCacheTotalBytes) break;
        if (::unlink(entry.path.c_str()) == 0) {
            total_bytes = total_bytes >= entry.size ? total_bytes - entry.size : 0;
            --remaining;
        }
    }
#else
    (void)cache_dir;
#endif
}

void fill_fingerprint_prefix(char dest[16], const std::string& hex) {
    std::memset(dest, 0, 16);
    const size_t copy_len = std::min<size_t>(16u, hex.size());
    if (copy_len > 0) {
        std::memcpy(dest, hex.data(), copy_len);
    }
}

}  // namespace

std::string cache_directory_for_bundle(const std::string& bundle_root) {
    if (bundle_root.empty()) return "";
    if (bundle_root.back() == '/' || bundle_root.back() == '\\') {
        return bundle_root + "cache";
    }
    return bundle_root + "/cache";
}

bool load_prompt_cache(
        const std::string& bundle_root,
        const std::string& prompt_key,
        const std::string& encoder_fingerprint_hex,
        uint32_t mode,
        uint32_t seq_len,
        uint32_t hidden_dim,
        uint32_t pooled_dim,
        float* hidden_dst,
        float* pooled_dst) {
    if (hidden_dst == nullptr || seq_len == 0 || hidden_dim == 0) return false;
    if (pooled_dim > 0 && pooled_dst == nullptr) return false;

    const std::string cache_dir = cache_directory_for_bundle(bundle_root);
    const std::string path = build_cache_file_path(
            cache_dir, prompt_key, encoder_fingerprint_hex, mode, seq_len);
    if (path.empty()) return false;

    std::ifstream ifs(path, std::ios::binary);
    if (!ifs.is_open()) return false;

    CacheHeader h{};
    ifs.read(reinterpret_cast<char*>(&h), sizeof(h));
    if (!ifs) return false;
    if (std::memcmp(h.magic, kMagic, 4) != 0) return false;
    if (h.version != kVersion) return false;
    if (h.mode != mode || h.seq_len != seq_len ||
        h.hidden_dim != hidden_dim || h.pooled_dim != pooled_dim) {
        return false;
    }
    char expected_fp[16];
    fill_fingerprint_prefix(expected_fp, encoder_fingerprint_hex);
    if (std::memcmp(h.fingerprint_prefix, expected_fp, 16) != 0) return false;

    const size_t hidden_bytes = static_cast<size_t>(seq_len) * static_cast<size_t>(hidden_dim) * sizeof(float);
    ifs.read(reinterpret_cast<char*>(hidden_dst), static_cast<std::streamsize>(hidden_bytes));
    if (!ifs) return false;
    if (pooled_dim > 0) {
        const size_t pooled_bytes = static_cast<size_t>(pooled_dim) * sizeof(float);
        ifs.read(reinterpret_cast<char*>(pooled_dst), static_cast<std::streamsize>(pooled_bytes));
        if (!ifs) return false;
    }
    return true;
}

bool save_prompt_cache(
        const std::string& bundle_root,
        const std::string& prompt_key,
        const std::string& encoder_fingerprint_hex,
        uint32_t mode,
        uint32_t seq_len,
        uint32_t hidden_dim,
        uint32_t pooled_dim,
        const float* hidden_src,
        const float* pooled_src) {
    if (hidden_src == nullptr || seq_len == 0 || hidden_dim == 0) return false;
    if (pooled_dim > 0 && pooled_src == nullptr) return false;

    const std::string cache_dir = cache_directory_for_bundle(bundle_root);
    if (!ensure_directory_exists(cache_dir)) return false;

    const std::string path = build_cache_file_path(
            cache_dir, prompt_key, encoder_fingerprint_hex, mode, seq_len);
    if (path.empty()) return false;

    const std::string tmp_path = path + ".tmp";
    {
        std::ofstream ofs(tmp_path, std::ios::binary | std::ios::trunc);
        if (!ofs.is_open()) return false;

        CacheHeader h{};
        std::memcpy(h.magic, kMagic, 4);
        h.version = kVersion;
        h.mode = mode;
        h.seq_len = seq_len;
        h.hidden_dim = hidden_dim;
        h.pooled_dim = pooled_dim;
        fill_fingerprint_prefix(h.fingerprint_prefix, encoder_fingerprint_hex);

        ofs.write(reinterpret_cast<const char*>(&h), sizeof(h));
        const size_t hidden_bytes =
                static_cast<size_t>(seq_len) * static_cast<size_t>(hidden_dim) * sizeof(float);
        ofs.write(reinterpret_cast<const char*>(hidden_src), static_cast<std::streamsize>(hidden_bytes));
        if (pooled_dim > 0) {
            const size_t pooled_bytes = static_cast<size_t>(pooled_dim) * sizeof(float);
            ofs.write(reinterpret_cast<const char*>(pooled_src), static_cast<std::streamsize>(pooled_bytes));
        }
        if (!ofs.good()) {
            std::remove(tmp_path.c_str());
            return false;
        }
    }
    if (std::rename(tmp_path.c_str(), path.c_str()) != 0) {
        std::remove(tmp_path.c_str());
        return false;
    }
    enforce_cache_bounds(cache_dir);
    return true;
}

}  // namespace prompt_cache
}  // namespace qnn
}  // namespace mca
