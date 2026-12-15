#include "mca/llm/llm_backend_loader.hpp"

#include <dirent.h>
#include <dlfcn.h>
#include <sys/stat.h>

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <algorithm>
#include <vector>

#if defined(__ANDROID__)
#include <android/log.h>
#endif

#include "ggml-backend.h"
#include "mca_opencl_driver.hpp"

namespace mca {
namespace llm {

bool file_exists(const std::string &path) {
    struct stat st{};
    return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

std::string join_path(const std::string &dir, const std::string &name) {
    if (dir.empty()) return name;
    return dir.back() == '/' ? dir + name : dir + "/" + name;
}

std::string list_ggml_backend_files(const std::string &dir) {
    if (dir.empty()) return "nativeLibDir is empty";
    DIR *handle = opendir(dir.c_str());
    if (handle == nullptr) {
        return "nativeLibDir is not readable or native libs are not extracted: " + dir;
    }

    std::string result;
    int count = 0;
    while (dirent *entry = readdir(handle)) {
        const std::string name = entry->d_name;
        if (name.find("libggml") == 0 && name.size() >= 3 && name.rfind(".so") == name.size() - 3) {
            if (!result.empty()) result += ", ";
            result += name;
            count++;
            if (count >= 24) {
                result += ", ...";
                break;
            }
        }
    }
    closedir(handle);
    return result.empty() ? "no libggml*.so files found in " + dir : result;
}

void load_baseline_cpu_backend_if_needed(
        const std::string &native_lib_dir,
        std::string &last_error) {
    if (ggml_backend_dev_count() > 0 || native_lib_dir.empty()) return;

    const char *candidates[] = {
            "libggml-cpu-android_armv8.0_1.so",
            "libggml-cpu-x64.so",
            "libggml-cpu-sse42.so",
            "libggml-cpu.so",
    };

    for (const char *candidate: candidates) {
        const std::string path = join_path(native_lib_dir, candidate);
        if (!file_exists(path)) continue;
        if (ggml_backend_load(path.c_str()) != nullptr) {
            last_error += "\nLoaded fallback backend: " + path;
            return;
        }
    }
}

namespace {

// ISA rank of an MCA ggml-cpu variant file name (e.g. libmca_ggml-cpu-android_armv8.6_1.so).
// Higher is better: ISA level first (armv9.2 > armv9.0 > armv8.6 > armv8.2 > armv8.0), then
// the variant suffix (_2 > _1).
int mca_cpu_variant_rank(const std::string &name) {
    const size_t pos = name.find("armv");
    if (pos == std::string::npos) return 0;
    int major = 0;
    int minor = 0;
    int suffix = 0;
    char tail = 0;
    const int parsed = std::sscanf(
            name.c_str() + pos, "armv%d.%d_%d%c", &major, &minor, &suffix, &tail);
    if (parsed < 2) return 0;
    return major * 10000 + minor * 1000 + (parsed >= 3 ? suffix : 0);
}

}  // namespace

// Load only the best-supported MCA CPU backend variant. llama.cpp uses the first registered
// CPU device for every CPU op; the directory lists the variants in filesystem order, so
// loading them all made the baseline armv8.0 build the active CPU backend even on armv8.6+
// hardware. Variants whose ISA the device does not support fail to load and fall through.
void load_mca_ggml_backends(
        const std::string &native_lib_dir,
        std::string &diagnostic) {
    if (native_lib_dir.empty()) return;
    DIR *handle = opendir(native_lib_dir.c_str());
    if (handle == nullptr) {
        diagnostic += "MCA backend directory unreadable: " + native_lib_dir + ". ";
        return;
    }
    std::vector<std::string> cpu_variants;
    while (dirent *entry = readdir(handle)) {
        const std::string name = entry->d_name;
        if (name.rfind("libmca_ggml-cpu", 0) != 0) continue;
        if (name.size() < 3 || name.rfind(".so") != name.size() - 3) continue;
        cpu_variants.push_back(name);
    }
    closedir(handle);
    std::sort(cpu_variants.begin(), cpu_variants.end(),
              [](const std::string &a, const std::string &b) {
                  const int ra = mca_cpu_variant_rank(a);
                  const int rb = mca_cpu_variant_rank(b);
                  return ra != rb ? ra > rb : a > b;
              });
    for (const std::string &name : cpu_variants) {
        const std::string path = join_path(native_lib_dir, name);
        if (ggml_backend_load(path.c_str()) != nullptr) {
            diagnostic += "Loaded MCA CPU backend: " + path + ". ";
            return;
        }
        diagnostic += "MCA CPU backend failed: " + path + ". ";
    }
}

namespace {

bool g_hexagon_registered = false;

std::string resolve_native_library_dir(const std::string &provided) {
    if (!provided.empty()) return provided;
    Dl_info info{};
    if (dladdr(reinterpret_cast<void *>(&resolve_native_library_dir), &info) == 0 ||
        info.dli_fname == nullptr) {
        return {};
    }
    const std::string path = info.dli_fname;
    const auto slash = path.find_last_of('/');
    return slash == std::string::npos ? std::string{} : path.substr(0, slash);
}

void hexagon_log(const std::string &message) {
#if defined(__ANDROID__)
    __android_log_print(ANDROID_LOG_INFO, "MCA-LLM", "hexagon: %s", message.c_str());
#endif
}

// Temporary MCA diagnostic: apply GGML_HEXAGON_* options from a KEY=VALUE file
// in the app files dir before the Hexagon backend registers. Without the file
// this is a no-op. Used to bisect which HTP kernel/op breaks MiniCPM5 numerics.
void apply_hexagon_diagnostic_env() {
    const char * path = "/sdcard/Android/data/com.muyuchat.mca/files/mc5-hex-env.txt";
    FILE * file = fopen(path, "r");
    if (file == nullptr) return;
    char line[512];
    while (fgets(line, sizeof(line), file) != nullptr) {
        char * eq = strchr(line, '=');
        if (eq == nullptr) continue;
        *eq = '\0';
        std::string key(line);
        std::string value(eq + 1);
        while (!value.empty() && (value.back() == '\n' || value.back() == '\r')) value.pop_back();
        if (key.rfind("GGML_HEXAGON_", 0) != 0) continue;
        setenv(key.c_str(), value.c_str(), 1);
        hexagon_log("diagnostic env " + key + "=" + value);
    }
    fclose(file);
}

}  // namespace

bool hexagon_backend_registered() {
    return g_hexagon_registered;
}

bool load_mca_hexagon_backend(
        const std::string &native_lib_dir,
        std::string &diagnostic) {
#if defined(__ANDROID__) && defined(__aarch64__)
    apply_hexagon_diagnostic_env();
    const std::string dir = resolve_native_library_dir(native_lib_dir);
    if (dir.empty()) {
        hexagon_log("skipped: native library directory is unknown");
        return false;
    }
    const std::string path = join_path(dir, "libggml-hexagon-mca.so");
    if (!file_exists(path)) {
        hexagon_log("skipped: missing " + path);
        return false;
    }
    // adsprpc resolves the DSP skeleton by bare name through this path list.
    // Android's adsprpc parses ADSP_LIBRARY_PATH with ';' separators; a ':' is
    // treated as part of the last directory and the skeleton lookup fails.
    const char *previous = getenv("ADSP_LIBRARY_PATH");
    const std::string value = previous != nullptr && previous[0] != '\0'
            ? std::string(previous) + ";" + dir
            : dir;
    setenv("ADSP_LIBRARY_PATH", value.c_str(), 1);
    if (ggml_backend_load(path.c_str()) != nullptr) {
        g_hexagon_registered = true;
        diagnostic += "MCA Hexagon backend registered: " + path + ". ";
        hexagon_log("registered " + path + " (ADSP_LIBRARY_PATH=" + value + ")");
        return true;
    }
    diagnostic += "MCA Hexagon backend failed to register: " + path + ". ";
    hexagon_log("registration failed for " + path);
#else
    (void) native_lib_dir;
    (void) diagnostic;
#endif
    return false;
}

bool load_android_opencl_runtime_if_available_locked(
        void *&android_opencl_handle,
        std::string &backend_load_diagnostic) {
#if defined(__ANDROID__) && defined(__aarch64__)
    if (android_opencl_handle != nullptr) {
        using get_platform_ids_fn = int (*)(std::uint32_t, void **, std::uint32_t *);
        auto get_platform_ids = reinterpret_cast<get_platform_ids_fn>(
                mca::opencl::driver_symbol(android_opencl_handle, "clGetPlatformIDs"));
        if (get_platform_ids == nullptr) {
            backend_load_diagnostic += "Android OpenCL runtime loaded but clGetPlatformIDs is not exported.";
            return false;
        }
        std::uint32_t count = 0;
        const int status = get_platform_ids(0, nullptr, &count);
        if (status != 0 || count == 0) {
            backend_load_diagnostic += "Android OpenCL runtime loaded but reports no usable platform (clGetPlatformIDs status=";
            backend_load_diagnostic += std::to_string(status) + ", count=" + std::to_string(count) + ").";
            return false;
        }
        return true;
    }
    // libOpenCL.so is an optional platform native library on supported
    // devices. Keep CPU-only devices installable by treating dlopen failure as
    // a normal accelerator miss. RTLD_LOCAL avoids leaking vendor symbols into
    // unrelated JNI libraries; mca_opencl_dispatch resolves its own symbols.
    for (const char * candidate : mca::opencl::driver_paths) {
        void * driver = dlopen(candidate, RTLD_NOW | RTLD_LOCAL);
        if (driver == nullptr) continue;
        const char * missing = mca::opencl::missing_required_symbol(driver);
        if (missing != nullptr) {
            backend_load_diagnostic += std::string(candidate) + " missing driver symbol " + missing + ". ";
            dlclose(driver);
            continue;
        }
        android_opencl_handle = driver;
        backend_load_diagnostic += std::string("OpenCL driver loaded: ") + candidate + ". ";
        break;
    }
    if (android_opencl_handle == nullptr) {
        const char *diagnostic = dlerror();
        backend_load_diagnostic += "Android OpenCL runtime unavailable: ";
        backend_load_diagnostic += diagnostic == nullptr ? "dlopen(libOpenCL.so) failed." : diagnostic;
        return false;
    }
    using get_platform_ids_fn = int (*)(std::uint32_t, void **, std::uint32_t *);
    auto get_platform_ids = reinterpret_cast<get_platform_ids_fn>(
            mca::opencl::driver_symbol(android_opencl_handle, "clGetPlatformIDs"));
    if (get_platform_ids == nullptr) {
        backend_load_diagnostic += "Android OpenCL runtime loaded from libOpenCL.so but clGetPlatformIDs is not exported.";
        return false;
    }
    std::uint32_t count = 0;
    const int status = get_platform_ids(0, nullptr, &count);
    if (status != 0 || count == 0) {
        backend_load_diagnostic += "Android OpenCL runtime loaded but reports no usable platform (clGetPlatformIDs status=";
        backend_load_diagnostic += std::to_string(status) + ", count=" + std::to_string(count) + ").";
        return false;
    }
    backend_load_diagnostic += "Android OpenCL runtime loaded from libOpenCL.so; platform count=" + std::to_string(count) + ".";
    return true;
#else
    return true;
#endif
}

}  // namespace llm
}  // namespace mca
