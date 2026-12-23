#include "mca/h3/mca_h3_sd_api.h"

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/stat.h>
#include <vector>

#include "json.hpp"
#define STB_IMAGE_STATIC
#define STB_IMAGE_IMPLEMENTATION
#include "stb_image.h"

namespace {

using json = nlohmann::json;
using Clock = std::chrono::steady_clock;

constexpr const char* kTag = "McaMiniMaxH3";
constexpr const char* kExpectedCommitPrefix = "abd08f8";

std::mutex g_h3_mutex;
std::mutex g_progress_mutex;
std::string g_progress = R"({"phase":"idle"})";
std::atomic<bool> g_cancel{false};
std::atomic<sd_ctx_t*> g_active_ctx{nullptr};

void set_progress(const char* phase, int step = 0, int steps = 0) {
    json j = {{"phase", phase}};
    if (steps > 0) {
        j["step"] = step;
        j["steps"] = steps;
    }
    std::lock_guard<std::mutex> lock(g_progress_mutex);
    g_progress = j.dump();
}

void log_info(const std::string& msg) {
    __android_log_print(ANDROID_LOG_INFO, kTag, "%s", msg.c_str());
}

json make_failure(const std::string& code, const std::string& detail) {
    log_info("FAILED code=" + code + " detail=" + detail);
    return json{{"status", "failed"}, {"code", code}, {"detail", detail}};
}

typedef struct upscaler_ctx_t upscaler_ctx_t;

struct H3Api {
    void (*ctx_params_init)(mca_h3_ctx_params_t*) = nullptr;
    void (*vid_gen_params_init)(mca_h3_vid_gen_params_t*) = nullptr;
    sd_ctx_t* (*new_ctx)(const mca_h3_ctx_params_t*) = nullptr;
    void (*free_ctx)(sd_ctx_t*) = nullptr;
    void (*free_audio)(mca_h3_audio_t*) = nullptr;
    void (*free_images)(mca_h3_image_t*, int) = nullptr;
    bool (*generate_video)(sd_ctx_t*,
                           const mca_h3_vid_gen_params_t*,
                           mca_h3_image_t**,
                           int*,
                           mca_h3_audio_t**) = nullptr;
    void (*cancel_generation)(sd_ctx_t*, int) = nullptr;
    void (*set_log_cb)(mca_h3_log_cb_t, void*) = nullptr;
    void (*set_progress_cb)(mca_h3_progress_cb_t, void*) = nullptr;
    const char* (*commit)(void) = nullptr;
    int (*str_to_sample_method)(const char*) = nullptr;
    int (*str_to_scheduler)(const char*) = nullptr;
    // Optional post-decode Real-ESRGAN upscaler symbols (identical mca_h3_image_t / sd_image_t layout).
    upscaler_ctx_t* (*new_upscaler_ctx)(const char*, bool, int, int, const char*, const char*) = nullptr;
    void (*free_upscaler_ctx)(upscaler_ctx_t*) = nullptr;
    bool (*upscale_image)(upscaler_ctx_t*, mca_h3_image_t, uint32_t, mca_h3_image_t**, int*) = nullptr;
    int (*get_upscale_factor)(upscaler_ctx_t*) = nullptr;
};

const H3Api* load_h3_api(std::string& error) {
    static H3Api api;
    static bool attempted = false;
    static bool loaded = false;
    static std::string cached_error;
    if (attempted) {
        if (!loaded) error = cached_error;
        return loaded ? &api : nullptr;
    }
    attempted = true;
    void* handle = dlopen("libstable-diffusion.so", RTLD_NOW | RTLD_LOCAL);
    if (handle == nullptr) {
        const char* dlerr = dlerror();
        cached_error = std::string("dlopen libstable-diffusion.so failed: ") + (dlerr ? dlerr : "unknown");
        error = cached_error;
        return nullptr;
    }
#define MCA_H3_SYM(field, sym)                                                    \
    api.field = reinterpret_cast<decltype(api.field)>(dlsym(handle, sym));        \
    if (api.field == nullptr) {                                                   \
        cached_error = std::string("missing symbol in libstable-diffusion.so: ") + sym; \
        error = cached_error;                                                     \
        return nullptr;                                                           \
    }
    MCA_H3_SYM(ctx_params_init, "sd_ctx_params_init");
    MCA_H3_SYM(vid_gen_params_init, "sd_vid_gen_params_init");
    MCA_H3_SYM(new_ctx, "new_sd_ctx");
    MCA_H3_SYM(free_ctx, "free_sd_ctx");
    MCA_H3_SYM(free_audio, "free_sd_audio");
    MCA_H3_SYM(free_images, "free_sd_images");
    MCA_H3_SYM(generate_video, "generate_video");
    MCA_H3_SYM(cancel_generation, "sd_cancel_generation");
    MCA_H3_SYM(set_log_cb, "sd_set_log_callback");
    MCA_H3_SYM(set_progress_cb, "sd_set_progress_callback");
    MCA_H3_SYM(commit, "sd_commit");
    MCA_H3_SYM(str_to_sample_method, "str_to_sample_method");
    MCA_H3_SYM(str_to_scheduler, "str_to_scheduler");
#undef MCA_H3_SYM
    api.new_upscaler_ctx = reinterpret_cast<decltype(api.new_upscaler_ctx)>(dlsym(handle, "new_upscaler_ctx"));
    api.free_upscaler_ctx = reinterpret_cast<decltype(api.free_upscaler_ctx)>(dlsym(handle, "free_upscaler_ctx"));
    api.upscale_image = reinterpret_cast<decltype(api.upscale_image)>(dlsym(handle, "upscale"));
    api.get_upscale_factor = reinterpret_cast<decltype(api.get_upscale_factor)>(dlsym(handle, "get_upscale_factor"));
    const char* got_commit = api.commit();
    if (got_commit == nullptr || std::strncmp(got_commit, kExpectedCommitPrefix, std::strlen(kExpectedCommitPrefix)) != 0) {
        cached_error = std::string("libstable-diffusion.so commit mismatch: got=") +
                       (got_commit ? got_commit : "null") + " expected=" + kExpectedCommitPrefix + "*";
        error = cached_error;
        return nullptr;
    }
    loaded = true;
    return &api;
}

struct ProgressCtx {
    const H3Api* api = nullptr;
    int requested_steps = 0;
};

void h3_log_cb(int level, const char* text, void*) {
    if (text == nullptr || text[0] == '\0') return;
    int prio = level >= MCA_H3_SD_LOG_ERROR ? ANDROID_LOG_ERROR
               : (level == MCA_H3_SD_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO);
    __android_log_print(prio, "McaWanEngine", "%s", text);
}

void h3_progress_cb(int step, int steps, float /*time*/, void* data) {
    auto* ctx = static_cast<ProgressCtx*>(data);
    if (ctx == nullptr) return;
    if (g_cancel.load(std::memory_order_relaxed)) {
        sd_ctx_t* sd = g_active_ctx.load(std::memory_order_acquire);
        if (sd != nullptr && ctx->api != nullptr) {
            ctx->api->cancel_generation(sd, MCA_H3_SD_CANCEL_ALL);
        }
    }
    if (ctx->requested_steps > 0 && steps == ctx->requested_steps) {
        set_progress("sampling", step, steps);
    }
}

bool write_ppm(const std::string& path, const mca_h3_image_t& frame, std::string& error) {
    if (frame.data == nullptr || frame.width == 0 || frame.height == 0 ||
        (frame.channel != 1 && frame.channel != 3 && frame.channel != 4)) {
        error = "invalid decoded frame";
        return false;
    }
    FILE* f = std::fopen(path.c_str(), "wb");
    if (f == nullptr) {
        error = "cannot open frame file for write";
        return false;
    }
    if (std::fprintf(f, "P6\n%u %u\n255\n", frame.width, frame.height) <= 0) {
        std::fclose(f);
        std::remove(path.c_str());
        error = "cannot write PPM header";
        return false;
    }
    const size_t row_bytes = static_cast<size_t>(frame.width) * 3u;
    std::vector<uint8_t> row(row_bytes);
    bool ok = true;
    for (uint32_t y = 0; ok && y < frame.height; ++y) {
        const uint8_t* src = frame.data + static_cast<size_t>(y) * frame.width * frame.channel;
        if (frame.channel == 3) {
            std::memcpy(row.data(), src, row_bytes);
        } else if (frame.channel == 4) {
            for (uint32_t x = 0; x < frame.width; ++x) {
                row[x * 3]     = src[x * 4];
                row[x * 3 + 1] = src[x * 4 + 1];
                row[x * 3 + 2] = src[x * 4 + 2];
            }
        } else {
            for (uint32_t x = 0; x < frame.width; ++x) {
                row[x * 3] = row[x * 3 + 1] = row[x * 3 + 2] = src[x];
            }
        }
        ok = std::fwrite(row.data(), 1, row_bytes, f) == row_bytes;
    }
    ok = ok && std::fflush(f) == 0;
    ok = (std::fclose(f) == 0) && ok;
    if (!ok) {
        std::remove(path.c_str());
        error = "failed writing PPM pixel data";
    }
    return ok;
}

bool write_rgb_ppm(const std::string& path,
                   uint32_t width,
                   uint32_t height,
                   const uint8_t* rgb,
                   std::string& error) {
    mca_h3_image_t wrapped{width, height, 3u, const_cast<uint8_t*>(rgb)};
    return write_ppm(path, wrapped, error);
}

void downsample_area_rgb(const mca_h3_image_t& src,
                         uint32_t dst_w,
                         uint32_t dst_h,
                         std::vector<uint8_t>& out_rgb) {
    out_rgb.resize(static_cast<size_t>(dst_w) * dst_h * 3u);
    const uint32_t ch = src.channel;
    for (uint32_t y = 0; y < dst_h; ++y) {
        const uint32_t sy0 = (y * src.height) / dst_h;
        const uint32_t sy1 = std::max(sy0 + 1u, ((y + 1u) * src.height) / dst_h);
        for (uint32_t x = 0; x < dst_w; ++x) {
            const uint32_t sx0 = (x * src.width) / dst_w;
            const uint32_t sx1 = std::max(sx0 + 1u, ((x + 1u) * src.width) / dst_w);
            uint32_t r = 0, g = 0, b = 0, cnt = 0;
            for (uint32_t sy = sy0; sy < sy1 && sy < src.height; ++sy) {
                for (uint32_t sx = sx0; sx < sx1 && sx < src.width; ++sx) {
                    const uint8_t* p = src.data + (static_cast<size_t>(sy) * src.width + sx) * ch;
                    if (ch >= 3) {
                        r += p[0];
                        g += p[1];
                        b += p[2];
                    } else {
                        r += p[0];
                        g += p[0];
                        b += p[0];
                    }
                    ++cnt;
                }
            }
            uint8_t* dst = out_rgb.data() + (static_cast<size_t>(y) * dst_w + x) * 3u;
            if (cnt > 0) {
                dst[0] = static_cast<uint8_t>((r + cnt / 2u) / cnt);
                dst[1] = static_cast<uint8_t>((g + cnt / 2u) / cnt);
                dst[2] = static_cast<uint8_t>((b + cnt / 2u) / cnt);
            } else {
                dst[0] = dst[1] = dst[2] = 0;
            }
        }
    }
}

void write_le32(FILE* f, uint32_t v) {
    uint8_t b[4] = {
        static_cast<uint8_t>(v & 0xFFu),
        static_cast<uint8_t>((v >> 8) & 0xFFu),
        static_cast<uint8_t>((v >> 16) & 0xFFu),
        static_cast<uint8_t>((v >> 24) & 0xFFu),
    };
    std::fwrite(b, 1, 4, f);
}

void write_le16(FILE* f, uint16_t v) {
    uint8_t b[2] = {static_cast<uint8_t>(v & 0xFFu), static_cast<uint8_t>((v >> 8) & 0xFFu)};
    std::fwrite(b, 1, 2, f);
}

bool write_pcm16_wav(const std::string& path, const mca_h3_audio_t& audio, std::string& error) {
    if (audio.data == nullptr || audio.sample_count == 0 || audio.channels == 0 || audio.sample_rate == 0) {
        error = "empty audio output";
        return false;
    }
    if (audio.channels > 2 || audio.sample_count > 100000000ULL) {
        error = "invalid audio dimensions";
        return false;
    }
    const uint64_t total_samples = audio.sample_count * static_cast<uint64_t>(audio.channels);
    const uint64_t data_bytes = total_samples * 2ULL;
    if (data_bytes > 0xFFFFFFFFULL - 36ULL) {
        error = "audio WAV too large";
        return false;
    }
    FILE* f = std::fopen(path.c_str(), "wb");
    if (f == nullptr) {
        error = "cannot open audio.wav for write";
        return false;
    }
    std::fwrite("RIFF", 1, 4, f);
    write_le32(f, static_cast<uint32_t>(36ULL + data_bytes));
    std::fwrite("WAVEfmt ", 1, 8, f);
    write_le32(f, 16u);
    write_le16(f, 1u);  // PCM
    write_le16(f, static_cast<uint16_t>(audio.channels));
    write_le32(f, audio.sample_rate);
    write_le32(f, audio.sample_rate * audio.channels * 2u);
    write_le16(f, static_cast<uint16_t>(audio.channels * 2u));
    write_le16(f, 16u);
    std::fwrite("data", 1, 4, f);
    write_le32(f, static_cast<uint32_t>(data_bytes));

    // Convert float [-1, 1] planar or interleaved? sd.cpp stores audio->data as interleaved PCM float.
    std::vector<int16_t> chunk(4096);
    uint64_t written = 0;
    while (written < total_samples) {
        const size_t n = static_cast<size_t>(std::min<uint64_t>(chunk.size(), total_samples - written));
        for (size_t i = 0; i < n; ++i) {
            float s = audio.data[written + i];
            if (!std::isfinite(s)) s = 0.0f;
            s = std::clamp(s, -1.0f, 1.0f);
            chunk[i] = static_cast<int16_t>(std::lround(s * 32767.0f));
        }
        if (std::fwrite(chunk.data(), sizeof(int16_t), n, f) != n) {
            std::fclose(f);
            std::remove(path.c_str());
            error = "failed writing WAV PCM samples";
            return false;
        }
        written += n;
    }
    const bool ok = std::fflush(f) == 0 && std::fclose(f) == 0;
    if (!ok) {
        std::remove(path.c_str());
        error = "failed closing audio.wav";
    }
    return ok;
}

bool ensure_dir(const std::string& path) {
    struct stat st{};
    if (stat(path.c_str(), &st) == 0) return S_ISDIR(st.st_mode);
    return mkdir(path.c_str(), 0700) == 0;
}

bool is_confined_regular_file(const std::string& root, const std::string& candidate) {
    if (root.empty() || candidate.empty()) return false;
    char real_root[PATH_MAX];
    char real_cand[PATH_MAX];
    if (realpath(root.c_str(), real_root) == nullptr) return false;
    if (realpath(candidate.c_str(), real_cand) == nullptr) return false;
    std::string r(real_root);
    std::string c(real_cand);
    if (!r.empty() && r.back() != '/') r.push_back('/');
    if (c.size() <= r.size() || c.compare(0, r.size(), r) != 0) return false;
    struct stat st{};
    return stat(real_cand, &st) == 0 && S_ISREG(st.st_mode);
}

struct StbiImageGuard {
    unsigned char* data = nullptr;
    int width = 0;
    int height = 0;
    ~StbiImageGuard() {
        if (data != nullptr) stbi_image_free(data);
    }
    bool load_rgb(const std::string& path, std::string& error) {
        int channels = 0;
        data = stbi_load(path.c_str(), &width, &height, &channels, 3);
        if (data == nullptr || width <= 0 || height <= 0) {
            error = "failed to decode image to RGB: " + path;
            return false;
        }
        return true;
    }
    mca_h3_image_t as_h3_image() const {
        return mca_h3_image_t{
            static_cast<uint32_t>(width),
            static_cast<uint32_t>(height),
            3u,
            data,
        };
    }
};

struct CallbackGuard {
    const H3Api* api = nullptr;
    ~CallbackGuard() {
        if (api != nullptr) {
            api->set_progress_cb(nullptr, nullptr);
            api->set_log_cb(nullptr, nullptr);
        }
        g_active_ctx.store(nullptr, std::memory_order_release);
    }
};

json execute_h3(const std::string& req_str) {
    g_cancel.store(false, std::memory_order_relaxed);
    set_progress("loading");

    json req;
    try {
        req = json::parse(req_str);
    } catch (const std::exception& e) {
        return make_failure("INPUT_INVALID", std::string("invalid JSON: ") + e.what());
    }

    const std::string run_dir = req.value("runDir", "");
    const std::string dit_path = req.value("ditPath", "");
    const std::string te_path = req.value("textEncoderPath", "");
    const std::string vae_path = req.value("vaePath", "");
    const std::string audio_vae_path = req.value("audioVaePath", "");
    const std::string prompt = req.value("prompt", "");
    const std::string negative_prompt = req.value("negativePrompt", "");
    const int width = req.value("width", 480);
    const int height = req.value("height", 288);
    const int frames = req.value("frames", 22);
    const int fps = req.value("fps", 24);
    const int steps = req.value("steps", 4);
    const int64_t seed = req.value("seed", static_cast<int64_t>(42));
    const float guidance = req.value("guidance", 1.0f);
    const float flow_shift = req.value("flowShift", 0.0f);
    const std::string sampler = req.value("sampler", "euler");
    const std::string scheduler = req.value("scheduler", "discrete");
    const int threads = std::clamp(req.value("threads", 6), 1, 16);
    const bool vae_tiling = req.value("vaeTiling", true);
    const std::string backend = req.value("backend", "cpu");
    const std::string params_backend = req.value("paramsBackend", "disk");
    const std::string htp_skel_dir = req.value("htpSkelDir", "");
    if (!htp_skel_dir.empty()) {
        if (chdir(htp_skel_dir.c_str()) == 0) {
            log_info("htp skeleton cwd=" + htp_skel_dir);
        }
        if (getenv("MCA_HTP_SKEL_DIR") == nullptr) {
            setenv("MCA_HTP_SKEL_DIR", htp_skel_dir.c_str(), 1);
        }
        if (getenv("ADSP_LIBRARY_PATH") == nullptr) {
            setenv("ADSP_LIBRARY_PATH", htp_skel_dir.c_str(), 1);
        }
    }
    // Cap active segment residency so Android OEM memory sentinels (e.g. HyperOS 6 GiB PSS limit
    // on third_party_app processes) never kill the :local_video worker while streaming DiT/TE/VAE.
    std::string max_vram = req.value("maxVram", "");
    if (max_vram.empty()) {
        const bool uses_ocl = backend.find("OpenCL") != std::string::npos ||
                              backend.find("opencl") != std::string::npos ||
                              backend.find("gpu") != std::string::npos;
        const bool uses_htp = backend.find("HTP") != std::string::npos ||
                              backend.find("htp") != std::string::npos ||
                              backend.find("Hexagon") != std::string::npos;
        if (uses_ocl || uses_htp) {
            max_vram = "cpu=3.0";
            if (uses_ocl) max_vram += ",GPUOpenCL=2.0";
            if (uses_htp) max_vram += ",HTP0=1.5";
        } else {
            max_vram = "3.0";
        }
    }
    const bool disable_prefetch = req.value("disablePrefetch", true);
    const bool enable_mmap = req.value("enableMmap", false);
    const std::string upscale_model_path = req.value("upscaleModelPath", "");
    const int upscale_factor = req.value("upscaleFactor", 0);
    const std::string upscale_backend_pref = req.value("upscaleBackend", "htp");
    const int upscale_tile_size = std::clamp(req.value("upscaleTileSize", 256), 32, 512);
    const std::string init_image_path = req.value("initImagePath", "");
    const std::string end_image_path = req.value("endImagePath", "");

    if (run_dir.empty() || dit_path.empty() || te_path.empty() || vae_path.empty() || prompt.empty()) {
        return make_failure("INPUT_INVALID", "missing required MiniMax-H3 paths or prompt");
    }
    if (width <= 0 || height <= 0 || frames <= 0 || fps <= 0 || steps <= 0) {
        return make_failure("INPUT_INVALID", "geometry/steps/fps must be positive");
    }

    StbiImageGuard init_img;
    if (!init_image_path.empty()) {
        if (!is_confined_regular_file(run_dir, init_image_path)) {
            return make_failure("INPUT_INVALID", "initImagePath must be a regular file inside runDir");
        }
        std::string ierr;
        if (!init_img.load_rgb(init_image_path, ierr)) {
            return make_failure("INPUT_INVALID", ierr);
        }
    }
    StbiImageGuard end_img;
    if (!end_image_path.empty()) {
        if (!is_confined_regular_file(run_dir, end_image_path)) {
            return make_failure("INPUT_INVALID", "endImagePath must be a regular file inside runDir");
        }
        std::string eerr;
        if (!end_img.load_rgb(end_image_path, eerr)) {
            return make_failure("INPUT_INVALID", eerr);
        }
    }

    std::vector<std::string> lora_paths;
    std::vector<mca_h3_lora_t> loras;
    if (req.contains("loras") && req["loras"].is_array()) {
        for (const auto& entry : req["loras"]) {
            const std::string lp = entry.value("path", "");
            const float lw = entry.value("weight", 1.0f);
            if (!lp.empty()) lora_paths.push_back(lp);
            (void)lw;
        }
        size_t idx = 0;
        for (const auto& entry : req["loras"]) {
            const std::string lp = entry.value("path", "");
            if (lp.empty()) continue;
            mca_h3_lora_t l{};
            l.is_high_noise = false;
            l.multiplier = entry.value("weight", 1.0f);
            l.path = lora_paths[idx++].c_str();
            loras.push_back(l);
        }
    }

    std::vector<float> custom_sigmas;
    if (req.contains("customSigmas") && req["customSigmas"].is_array()) {
        for (const auto& v : req["customSigmas"]) {
            if (v.is_number()) custom_sigmas.push_back(v.get<float>());
        }
    }

    std::string api_err;
    const H3Api* api = load_h3_api(api_err);
    if (api == nullptr) {
        return make_failure("BACKEND_UNAVAILABLE", api_err);
    }

    const auto start = Clock::now();
    CallbackGuard guard{api};
    ProgressCtx pctx{api, steps};
    api->set_log_cb(&h3_log_cb, nullptr);
    api->set_progress_cb(&h3_progress_cb, &pctx);

    mca_h3_ctx_params_t ctx_params{};
    api->ctx_params_init(&ctx_params);
    ctx_params.diffusion_model_path = dit_path.c_str();
    ctx_params.llm_path = te_path.c_str();
    ctx_params.vae_path = vae_path.c_str();
    if (!audio_vae_path.empty()) ctx_params.audio_vae_path = audio_vae_path.c_str();
    ctx_params.n_threads = threads;
    ctx_params.diffusion_flash_attn = true;
    std::string effective_backend = backend;
    std::string effective_max_vram = max_vram;
    std::string backend_fallback;
    ctx_params.backend = effective_backend.c_str();
    ctx_params.params_backend = params_backend.c_str();
    if (!effective_max_vram.empty()) ctx_params.max_vram = effective_max_vram.c_str();
    ctx_params.disable_prefetch = disable_prefetch;
    ctx_params.enable_mmap = enable_mmap;

    log_info("creating MiniMax-H3 ctx w=" + std::to_string(width) + " h=" + std::to_string(height) +
             " f=" + std::to_string(frames) + " steps=" + std::to_string(steps) +
             " flowShift=" + std::to_string(flow_shift) +
             " loras=" + std::to_string(loras.size()) + " sigmas=" + std::to_string(custom_sigmas.size()) +
             " initImg=" + (init_img.data != nullptr ? std::to_string(init_img.width) + "x" + std::to_string(init_img.height) : "off") +
             " endImg=" + (end_img.data != nullptr ? std::to_string(end_img.width) + "x" + std::to_string(end_img.height) : "off") +
             " audio=" + (audio_vae_path.empty() ? "off" : "on") +
             " backend=" + effective_backend + " params=" + params_backend +
             " maxVram=" + effective_max_vram + " disablePrefetch=" + (disable_prefetch ? "1" : "0"));

    auto try_create_ctx = [&](const std::string& be, const std::string& mv) -> sd_ctx_t* {
        ctx_params.backend = be.c_str();
        ctx_params.max_vram = mv.empty() ? nullptr : mv.c_str();
        try {
            return api->new_ctx(&ctx_params);
        } catch (const std::exception& e) {
            log_info("new_sd_ctx threw for backend=" + be + ": " + e.what());
            return nullptr;
        } catch (...) {
            log_info("new_sd_ctx threw unknown error for backend=" + be);
            return nullptr;
        }
    };

    sd_ctx_t* sd = try_create_ctx(effective_backend, effective_max_vram);
    if (sd == nullptr && effective_backend != "cpu") {
        // Universal device admission: if hardware acceleration fails to open a real runtime session,
        // fall back cleanly to the generic CPU streaming path instead of failing the user's run.
        backend_fallback = effective_backend + "->cpu";
        effective_backend = "cpu";
        effective_max_vram = "3.0";
        log_info("MiniMax-H3 fallback=" + backend_fallback + " retrying on CPU");
        sd = try_create_ctx(effective_backend, effective_max_vram);
    }
    if (sd == nullptr) {
        return make_failure("NATIVE_EXECUTION_FAILED", "new_sd_ctx failed for MiniMax-H3");
    }
    g_active_ctx.store(sd, std::memory_order_release);

    mca_h3_vid_gen_params_t gen{};
    api->vid_gen_params_init(&gen);
    gen.prompt = prompt.c_str();
    if (!negative_prompt.empty()) gen.negative_prompt = negative_prompt.c_str();
    if (init_img.data != nullptr) gen.init_image = init_img.as_h3_image();
    if (end_img.data != nullptr) gen.end_image = end_img.as_h3_image();
    gen.width = width;
    gen.height = height;
    gen.video_frames = frames;
    gen.fps = fps;
    gen.seed = seed;
    gen.sample_params.guidance.txt_cfg = guidance;
    gen.sample_params.sample_steps = steps;
    if (flow_shift > 0.0f) gen.sample_params.flow_shift = flow_shift;
    const int sm = api->str_to_sample_method(sampler.c_str());
    gen.sample_params.sample_method = (sm >= 0 && sm < MCA_H3_SAMPLE_METHOD_COUNT) ? sm : MCA_H3_EULER_SAMPLE_METHOD;
    const int sc = api->str_to_scheduler(scheduler.c_str());
    gen.sample_params.scheduler = (sc >= 0 && sc < MCA_H3_SCHEDULER_COUNT) ? sc : MCA_H3_DISCRETE_SCHEDULER;
    if (custom_sigmas.size() >= 2) {
        gen.sample_params.custom_sigmas = custom_sigmas.data();
        gen.sample_params.custom_sigmas_count = static_cast<int>(custom_sigmas.size());
    }
    if (!loras.empty()) {
        gen.loras = loras.data();
        gen.lora_count = static_cast<uint32_t>(loras.size());
    }
    gen.vae_tiling_params.enabled = vae_tiling;
    gen.vae_tiling_params.target_overlap = 0.5f;

    mca_h3_image_t* out_frames = nullptr;
    int out_count = 0;
    mca_h3_audio_t* out_audio = nullptr;

    set_progress("sampling", 0, steps);
    const bool ok = api->generate_video(sd, &gen, &out_frames, &out_count, &out_audio);
    api->free_ctx(sd);
    g_active_ctx.store(nullptr, std::memory_order_release);

    if (g_cancel.load(std::memory_order_relaxed)) {
        if (out_frames != nullptr && out_count > 0) api->free_images(out_frames, out_count);
        if (out_audio != nullptr) api->free_audio(out_audio);
        return json{{"status", "cancelled"}};
    }
    if (!ok || out_frames == nullptr || out_count <= 0) {
        if (out_frames != nullptr && out_count > 0) api->free_images(out_frames, out_count);
        if (out_audio != nullptr) api->free_audio(out_audio);
        return make_failure("NATIVE_EXECUTION_FAILED", "MiniMax-H3 generate_video returned no frames");
    }

    set_progress("decoding", out_count, out_count);
    const std::string frame_dir = run_dir + "/frames";
    if (!ensure_dir(frame_dir)) {
        api->free_images(out_frames, out_count);
        if (out_audio != nullptr) api->free_audio(out_audio);
        return make_failure("MEDIA_VERIFY_FAILED", "cannot create frame spool directory");
    }

    int actual_w = static_cast<int>(out_frames[0].width);
    int actual_h = static_cast<int>(out_frames[0].height);
    std::vector<std::string> native_names;
    native_names.reserve(static_cast<size_t>(out_count));
    uint64_t native_bytes = 0;
    for (int i = 0; i < out_count; ++i) {
        char buf[64];
        std::snprintf(buf, sizeof(buf), "frame_%05d.ppm", i);
        std::string ferr;
        if (!write_ppm(frame_dir + "/" + buf, out_frames[i], ferr)) {
            api->free_images(out_frames, out_count);
            if (out_audio != nullptr) api->free_audio(out_audio);
            return make_failure("MEDIA_VERIFY_FAILED", ferr);
        }
        native_names.emplace_back(buf);
        native_bytes += static_cast<uint64_t>(out_frames[i].width) * out_frames[i].height * 3ULL;
    }

    // Persist native audio immediately before invoking the optional upscaler so a late
    // upscaler failure or interruption can never discard a completed render.
    std::string audio_path;
    uint32_t audio_sr = 0;
    uint32_t audio_ch = 0;
    uint64_t audio_samples = 0;
    if (out_audio != nullptr) {
        if (!audio_vae_path.empty() && out_audio->sample_count > 0 && out_audio->data != nullptr) {
            const std::string wav = run_dir + "/audio.wav";
            std::string aerr;
            if (write_pcm16_wav(wav, *out_audio, aerr)) {
                audio_path = wav;
                audio_sr = out_audio->sample_rate;
                audio_ch = out_audio->channels;
                audio_samples = out_audio->sample_count;
                log_info("wrote audio.wav sr=" + std::to_string(audio_sr) +
                         " ch=" + std::to_string(audio_ch) + " samples=" + std::to_string(audio_samples));
            } else {
                log_info("audio WAV write skipped: " + aerr);
            }
        }
        api->free_audio(out_audio);
        out_audio = nullptr;
    }

    const bool want_upscale = !upscale_model_path.empty() && (upscale_factor == 2 || upscale_factor == 4);
    bool upscaled_ok = false;
    std::string effective_upscale_backend;
    int64_t upscale_ms = 0;
    std::vector<std::string> names = native_names;
    uint64_t total_bytes = native_bytes;

    if (want_upscale && api->new_upscaler_ctx != nullptr && api->upscale_image != nullptr &&
        api->free_upscaler_ctx != nullptr) {
        const auto up_t0 = Clock::now();
        set_progress("upscaling", 0, out_count);
        std::vector<std::string> candidates;
        if (upscale_backend_pref == "cpu") {
            candidates.push_back("cpu");
        } else if (upscale_backend_pref == "opencl" || upscale_backend_pref == "GPUOpenCL") {
            // Opt-in OpenCL path with HTP0/CPU fallback; default stays HTP0->CPU because
            // ggml-opencl lacks LEAKY_RELU kernels used by RRDBNet/Real-ESRGAN.
            candidates.push_back("GPUOpenCL");
            candidates.push_back("HTP0");
            candidates.push_back("cpu");
        } else {
            // Prefer HTP0 NPU (7.9x faster than CPU, 40.35 dB PSNR vs FP32) with CPU fallback.
            candidates.push_back("HTP0");
            candidates.push_back("cpu");
        }
        upscaler_ctx_t* uctx = nullptr;
        for (const auto& cand : candidates) {
            log_info("initializing post-decode ESRGAN upscaler backend=" + cand +
                     " tile=" + std::to_string(upscale_tile_size) + " factor=" + std::to_string(upscale_factor));
            try {
                uctx = api->new_upscaler_ctx(
                    upscale_model_path.c_str(), false, threads, upscale_tile_size, cand.c_str(), "cpu");
            } catch (...) {
                uctx = nullptr;
            }
            if (uctx != nullptr) {
                effective_upscale_backend = cand;
                break;
            }
            log_info("ESRGAN upscaler init failed on backend=" + cand + "; trying next");
        }
        if (uctx != nullptr) {
            const uint32_t target_w = static_cast<uint32_t>(out_frames[0].width) * static_cast<uint32_t>(upscale_factor);
            const uint32_t target_h = static_cast<uint32_t>(out_frames[0].height) * static_cast<uint32_t>(upscale_factor);
            std::vector<uint8_t> resized_rgb;
            std::vector<std::string> sr_names;
            sr_names.reserve(static_cast<size_t>(out_count));
            uint64_t sr_bytes = 0;
            bool all_ok = true;
            for (int i = 0; i < out_count; ++i) {
                if (g_cancel.load(std::memory_order_relaxed)) {
                    all_ok = false;
                    break;
                }
                set_progress("upscaling", i, out_count);
                mca_h3_image_t* sr_imgs = nullptr;
                int sr_count = 0;
                bool frame_ok = false;
                try {
                    frame_ok = api->upscale_image(uctx, out_frames[i], static_cast<uint32_t>(upscale_factor), &sr_imgs, &sr_count);
                } catch (...) {
                    frame_ok = false;
                }
                if (!frame_ok || sr_imgs == nullptr || sr_count <= 0 || sr_imgs[0].data == nullptr) {
                    if (sr_imgs != nullptr && sr_count > 0) api->free_images(sr_imgs, sr_count);
                    log_info("ESRGAN upscale failed at frame " + std::to_string(i) + " on backend=" + effective_upscale_backend);
                    all_ok = false;
                    break;
                }
                char buf[64];
                std::snprintf(buf, sizeof(buf), "frame_sr_%05d.ppm", i);
                std::string ferr;
                bool wrote = false;
                if (sr_imgs[0].width == target_w && sr_imgs[0].height == target_h) {
                    wrote = write_ppm(frame_dir + "/" + buf, sr_imgs[0], ferr);
                } else {
                    downsample_area_rgb(sr_imgs[0], target_w, target_h, resized_rgb);
                    wrote = write_rgb_ppm(frame_dir + "/" + buf, target_w, target_h, resized_rgb.data(), ferr);
                }
                api->free_images(sr_imgs, sr_count);
                if (!wrote) {
                    log_info("ESRGAN write_ppm failed: " + ferr);
                    all_ok = false;
                    break;
                }
                sr_names.emplace_back(buf);
                sr_bytes += static_cast<uint64_t>(target_w) * target_h * 3ULL;
                set_progress("upscaling", i + 1, out_count);
            }
            api->free_upscaler_ctx(uctx);
            if (all_ok && static_cast<int>(sr_names.size()) == out_count) {
                for (const auto& native_name : native_names) {
                    std::remove((frame_dir + "/" + native_name).c_str());
                }
                names = std::move(sr_names);
                total_bytes = sr_bytes;
                upscaled_ok = true;
                actual_w = static_cast<int>(target_w);
                actual_h = static_cast<int>(target_h);
                upscale_ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - up_t0).count();
                log_info("ESRGAN upscaled " + std::to_string(out_count) + " frames to " +
                         std::to_string(actual_w) + "x" + std::to_string(actual_h) +
                         " backend=" + effective_upscale_backend + " elapsedMs=" + std::to_string(upscale_ms));
            } else {
                for (const auto& sr_name : sr_names) {
                    std::remove((frame_dir + "/" + sr_name).c_str());
                }
                effective_upscale_backend.clear();
            }
        }
    } else if (want_upscale) {
        log_info("ESRGAN upscaler symbols unavailable in libstable-diffusion.so; keeping native frames");
    }

    api->free_images(out_frames, out_count);
    if (g_cancel.load(std::memory_order_relaxed)) {
        return json{{"status", "cancelled"}};
    }

    const int64_t elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count();
    set_progress("done", out_count, out_count);
    log_info("MiniMax-H3 completed frames=" + std::to_string(out_count) + " " +
             std::to_string(actual_w) + "x" + std::to_string(actual_h) +
             " elapsedMs=" + std::to_string(elapsed_ms));

    return json{
        {"status", "succeeded"},
        {"frameCount", out_count},
        {"width", actual_w},
        {"height", actual_h},
        {"fps", fps},
        {"frames", names},
        {"frameDir", frame_dir},
        {"frameBytes", total_bytes},
        {"audioPath", audio_path},
        {"audioSampleRate", audio_sr},
        {"audioChannels", audio_ch},
        {"audioSamples", audio_samples},
        {"elapsedMs", elapsed_ms},
        {"effective",
         {
             {"steps", steps},
             {"sampler", sampler},
             {"guidance", guidance},
             {"flowShift", flow_shift},
             {"seed", seed},
             {"scheduler", custom_sigmas.size() >= 2 ? "custom_sigmas" : scheduler},
             {"width", actual_w},
             {"height", actual_h},
             {"frames", out_count},
             {"fps", fps},
             {"externalBackend", effective_backend},
             {"backendFallback", backend_fallback},
             {"hasAudio", !audio_path.empty()},
             {"upscaled", upscaled_ok},
             {"upscaleFactor", upscaled_ok ? upscale_factor : 1},
             {"upscaleBackend", effective_upscale_backend},
             {"upscaleMs", upscale_ms},
         }},
    };
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_muyuchat_core_sdnative_NativeMiniMaxH3Bridge_generate(
        JNIEnv* env,
        jobject,
        jstring request_json) {
    if (env == nullptr || request_json == nullptr) return nullptr;
    std::lock_guard<std::mutex> lock(g_h3_mutex);
    const char* chars = env->GetStringUTFChars(request_json, nullptr);
    if (chars == nullptr) return nullptr;
    std::string req(chars);
    env->ReleaseStringUTFChars(request_json, chars);
    json res;
    try {
        res = execute_h3(req);
    } catch (const std::exception& e) {
        res = make_failure("NATIVE_EXECUTION_FAILED", std::string("uncaught MiniMax-H3 error: ") + e.what());
    } catch (...) {
        res = make_failure("NATIVE_EXECUTION_FAILED", "uncaught MiniMax-H3 error");
    }
    const std::string payload = res.dump();
    return env->NewStringUTF(payload.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_muyuchat_core_sdnative_NativeMiniMaxH3Bridge_getProgress(
        JNIEnv* env,
        jobject) {
    if (env == nullptr) return nullptr;
    std::string p;
    {
        std::lock_guard<std::mutex> lock(g_progress_mutex);
        p = g_progress;
    }
    return env->NewStringUTF(p.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_muyuchat_core_sdnative_NativeMiniMaxH3Bridge_cancel(
        JNIEnv*,
        jobject) {
    g_cancel.store(true, std::memory_order_relaxed);
    sd_ctx_t* sd = g_active_ctx.load(std::memory_order_acquire);
    if (sd != nullptr) {
        std::string ignored;
        if (const H3Api* api = load_h3_api(ignored)) {
            api->cancel_generation(sd, MCA_H3_SD_CANCEL_ALL);
        }
    }
    set_progress("cancelling");
}
