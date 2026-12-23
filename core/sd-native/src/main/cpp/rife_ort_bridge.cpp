// Lightweight on-device RIFE frame interpolation via the APK's bundled libonnxruntime.so.
//
// Zero link-time coupling to sherpa-onnx or ONNX Runtime: libonnxruntime.so is loaded lazily with
// dlopen() and resolved via OrtGetApiBase(). Only the official MIT-licensed ORT v1.28.2 C headers
// are included here. If libonnxruntime.so or the model file is unavailable, creation returns null
// cleanly without crashing or gating by chipset/device model.
//
// Tested model: square-zero-labs/rife-onnx rife422lite_fp16.onnx (MIT Practical-RIFE v4.22 lite)
// Inputs:
//   img0             float32 [1, 3, H_pad, W_pad] RGB in [0, 1]
//   img1             float32 [1, 3, H_pad, W_pad] RGB in [0, 1]
//   timestep         float32 [1, 1, 1, 1]         t in (0, 1)
//   tenFlow_div      float32 [2]                  [(W_pad - 1) / 2, (H_pad - 1) / 2]
//   backwarp_tenGrid float32 [1, 2, H_pad, W_pad] linspace(-1, 1) X/Y grid
// Output:
//   frame            float32 [1, 3, H_pad, W_pad] RGB in [0, 1]

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <memory>
#include <string>
#include <vector>

#include "third_party/onnxruntime/onnxruntime_c_api.h"

namespace {

constexpr const char* kTag = "McaRifeOrt";
constexpr int64_t kAlign = 64;
constexpr int64_t kMaxSide = 2048;

struct RifeSession {
    void* ort_lib = nullptr;
    const OrtApi* api = nullptr;
    OrtEnv* env = nullptr;
    OrtSessionOptions* opts = nullptr;
    OrtSession* session = nullptr;
    OrtMemoryInfo* mem_info = nullptr;

    int32_t width = 0;
    int32_t height = 0;
    int32_t pad_w = 0;
    int32_t pad_h = 0;
    std::vector<float> img0_chw;
    std::vector<float> img1_chw;
    std::vector<float> grid_chw;
    std::vector<float> out_chw;
    OrtValue* cached_div_val = nullptr;
    OrtValue* cached_grid_val = nullptr;
    OrtValue* cached_out_val = nullptr;
    int64_t cached_id0 = -1;
    int64_t cached_id1 = -1;
    float u8_to_f32[256] = {};
    float flow_div[2] = {0.0f, 0.0f};

    RifeSession() {
        for (int i = 0; i < 256; ++i) {
            u8_to_f32[i] = static_cast<float>(i) * (1.0f / 255.0f);
        }
    }

    void release_geometry_values() {
        if (api != nullptr) {
            if (cached_out_val != nullptr) api->ReleaseValue(cached_out_val);
            if (cached_grid_val != nullptr) api->ReleaseValue(cached_grid_val);
            if (cached_div_val != nullptr) api->ReleaseValue(cached_div_val);
        }
        cached_out_val = nullptr;
        cached_grid_val = nullptr;
        cached_div_val = nullptr;
    }

    ~RifeSession() {
        release_geometry_values();
        if (api != nullptr) {
            if (mem_info != nullptr) api->ReleaseMemoryInfo(mem_info);
            if (session != nullptr) api->ReleaseSession(session);
            if (opts != nullptr) api->ReleaseSessionOptions(opts);
            if (env != nullptr) api->ReleaseEnv(env);
        }
        // Keep libonnxruntime.so loaded for process lifetime; unloading ORT DSO is unsafe.
    }

    void prepare_geometry(int32_t w, int32_t h) {
        if (w == width && h == height && !grid_chw.empty() && cached_out_val != nullptr) return;
        release_geometry_values();
        width = w;
        height = h;
        cached_id0 = -1;
        cached_id1 = -1;
        pad_w = static_cast<int32_t>(((w + kAlign - 1) / kAlign) * kAlign);
        pad_h = static_cast<int32_t>(((h + kAlign - 1) / kAlign) * kAlign);
        const size_t plane = static_cast<size_t>(pad_w) * static_cast<size_t>(pad_h);
        img0_chw.assign(plane * 3u, 0.0f);
        img1_chw.assign(plane * 3u, 0.0f);
        grid_chw.assign(plane * 2u, 0.0f);
        out_chw.assign(plane * 3u, 0.0f);
        flow_div[0] = (static_cast<float>(pad_w) - 1.0f) * 0.5f;
        flow_div[1] = (static_cast<float>(pad_h) - 1.0f) * 0.5f;

        const float inv_w = pad_w > 1 ? 2.0f / static_cast<float>(pad_w - 1) : 0.0f;
        const float inv_h = pad_h > 1 ? 2.0f / static_cast<float>(pad_h - 1) : 0.0f;
        float* gx = grid_chw.data();
        float* gy = grid_chw.data() + plane;
        for (int32_t y = 0; y < pad_h; ++y) {
            const float yv = -1.0f + static_cast<float>(y) * inv_h;
            const size_t row = static_cast<size_t>(y) * static_cast<size_t>(pad_w);
            for (int32_t x = 0; x < pad_w; ++x) {
                gx[row + x] = -1.0f + static_cast<float>(x) * inv_w;
                gy[row + x] = yv;
            }
        }
        const int64_t div_shape[1] = {2};
        const int64_t grid_shape[4] = {1, 2, pad_h, pad_w};
        const int64_t img_shape[4] = {1, 3, pad_h, pad_w};
        if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
                mem_info, flow_div, sizeof(flow_div), div_shape, 1,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &cached_div_val)) {
            api->ReleaseStatus(st);
            cached_div_val = nullptr;
        }
        if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
                mem_info, grid_chw.data(), grid_chw.size() * sizeof(float), grid_shape, 4,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &cached_grid_val)) {
            api->ReleaseStatus(st);
            cached_grid_val = nullptr;
        }
        if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
                mem_info, out_chw.data(), out_chw.size() * sizeof(float), img_shape, 4,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &cached_out_val)) {
            api->ReleaseStatus(st);
            cached_out_val = nullptr;
        }
    }

    void rgb_to_padded_chw(const uint8_t* rgb, std::vector<float>& dst) const {
        const size_t plane = static_cast<size_t>(pad_w) * static_cast<size_t>(pad_h);
        float* c0 = dst.data();
        float* c1 = c0 + plane;
        float* c2 = c1 + plane;
        const float* lut = u8_to_f32;
        for (int32_t y = 0; y < height; ++y) {
            const uint8_t* src_row = rgb + static_cast<size_t>(y) * static_cast<size_t>(width) * 3u;
            const size_t dst_row = static_cast<size_t>(y) * static_cast<size_t>(pad_w);
            for (int32_t x = 0; x < width; ++x) {
                const uint8_t* p = src_row + static_cast<size_t>(x) * 3u;
                c0[dst_row + x] = lut[p[0]];
                c1[dst_row + x] = lut[p[1]];
                c2[dst_row + x] = lut[p[2]];
            }
            if (pad_w > width) {
                const float r_edge = c0[dst_row + width - 1];
                const float g_edge = c1[dst_row + width - 1];
                const float b_edge = c2[dst_row + width - 1];
                std::fill(c0 + dst_row + width, c0 + dst_row + pad_w, r_edge);
                std::fill(c1 + dst_row + width, c1 + dst_row + pad_w, g_edge);
                std::fill(c2 + dst_row + width, c2 + dst_row + pad_w, b_edge);
            }
        }
        if (pad_h > height) {
            const size_t src_last = static_cast<size_t>(height - 1) * static_cast<size_t>(pad_w);
            for (int32_t y = height; y < pad_h; ++y) {
                const size_t dst_row = static_cast<size_t>(y) * static_cast<size_t>(pad_w);
                std::memcpy(c0 + dst_row, c0 + src_last, static_cast<size_t>(pad_w) * sizeof(float));
                std::memcpy(c1 + dst_row, c1 + src_last, static_cast<size_t>(pad_w) * sizeof(float));
                std::memcpy(c2 + dst_row, c2 + src_last, static_cast<size_t>(pad_w) * sizeof(float));
            }
        }
    }

    void chw_to_rgb(const float* src, uint8_t* dst) const {
        const size_t plane = static_cast<size_t>(pad_w) * static_cast<size_t>(pad_h);
        const float* c0 = src;
        const float* c1 = c0 + plane;
        const float* c2 = c1 + plane;
        auto to_u8 = [](float v) -> uint8_t {
            if (!std::isfinite(v)) return 0u;
            const float scaled = v * 255.0f + 0.5f;
            if (scaled <= 0.0f) return 0u;
            if (scaled >= 255.0f) return 255u;
            return static_cast<uint8_t>(scaled);
        };
        for (int32_t y = 0; y < height; ++y) {
            const size_t src_row = static_cast<size_t>(y) * static_cast<size_t>(pad_w);
            uint8_t* dst_row = dst + static_cast<size_t>(y) * static_cast<size_t>(width) * 3u;
            for (int32_t x = 0; x < width; ++x) {
                dst_row[x * 3u] = to_u8(c0[src_row + x]);
                dst_row[x * 3u + 1u] = to_u8(c1[src_row + x]);
                dst_row[x * 3u + 2u] = to_u8(c2[src_row + x]);
            }
        }
    }
};

void log_ort_status(const OrtApi* api, OrtStatus* status, const char* where) {
    if (status == nullptr) return;
    __android_log_print(ANDROID_LOG_WARN, kTag, "%s failed: %s", where, api->GetErrorMessage(status));
    api->ReleaseStatus(status);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_muyuchat_core_sdnative_NativeRifeInterpolator_nativeCreate(
    JNIEnv* env,
    jobject,
    jstring model_path_j,
    jint threads) {
    if (model_path_j == nullptr) return 0L;
    const char* model_path = env->GetStringUTFChars(model_path_j, nullptr);
    if (model_path == nullptr) return 0L;
    std::string path_copy(model_path);
    env->ReleaseStringUTFChars(model_path_j, model_path);

    auto state = std::make_unique<RifeSession>();
    state->ort_lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
    if (state->ort_lib == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "dlopen(libonnxruntime.so) failed: %s", dlerror());
        return 0L;
    }
    using OrtGetApiBaseFn = const OrtApiBase* (*)(void);
    auto get_base = reinterpret_cast<OrtGetApiBaseFn>(dlsym(state->ort_lib, "OrtGetApiBase"));
    if (get_base == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "missing symbol OrtGetApiBase");
        return 0L;
    }
    const OrtApiBase* base = get_base();
    if (base == nullptr) return 0L;
    state->api = base->GetApi(ORT_API_VERSION);
    if (state->api == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "ORT API version %d unavailable", ORT_API_VERSION);
        return 0L;
    }

    OrtApi const* api = state->api;
    if (OrtStatus* st = api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "mca_rife", &state->env)) {
        log_ort_status(api, st, "CreateEnv");
        return 0L;
    }
    if (OrtStatus* st = api->CreateSessionOptions(&state->opts)) {
        log_ort_status(api, st, "CreateSessionOptions");
        return 0L;
    }
    const int clamped_threads = std::max(1, std::min(8, static_cast<int>(threads)));
    if (OrtStatus* st = api->SetIntraOpNumThreads(state->opts, clamped_threads)) {
        log_ort_status(api, st, "SetIntraOpNumThreads");
    }
    if (OrtStatus* st = api->SetSessionExecutionMode(state->opts, ORT_SEQUENTIAL)) {
        log_ort_status(api, st, "SetSessionExecutionMode");
    }
    if (OrtStatus* st = api->SetSessionGraphOptimizationLevel(state->opts, ORT_ENABLE_ALL)) {
        log_ort_status(api, st, "SetSessionGraphOptimizationLevel");
    }
    if (OrtStatus* st = api->CreateSession(state->env, path_copy.c_str(), state->opts, &state->session)) {
        log_ort_status(api, st, "CreateSession");
        return 0L;
    }
    if (OrtStatus* st = api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &state->mem_info)) {
        log_ort_status(api, st, "CreateCpuMemoryInfo");
        return 0L;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "initialized RIFE session threads=%d model=%s",
                        clamped_threads, path_copy.c_str());
    return reinterpret_cast<jlong>(state.release());
}

jboolean run_interpolate_pair(
    JNIEnv* env,
    jlong handle,
    jbyteArray frame0_j,
    jbyteArray frame1_j,
    jint width,
    jint height,
    jfloat timestep,
    jbyteArray out_rgb_j,
    jlong frame0_id,
    jlong frame1_id) {
    auto* state = reinterpret_cast<RifeSession*>(handle);
    if (state == nullptr || state->session == nullptr || frame0_j == nullptr ||
        frame1_j == nullptr || out_rgb_j == nullptr) {
        return JNI_FALSE;
    }
    if (width <= 0 || height <= 0 || width > kMaxSide || height > kMaxSide) {
        return JNI_FALSE;
    }
    const jsize expected = width * height * 3;
    if (env->GetArrayLength(frame0_j) < expected ||
        env->GetArrayLength(frame1_j) < expected ||
        env->GetArrayLength(out_rgb_j) < expected) {
        return JNI_FALSE;
    }
    if (!std::isfinite(timestep) || timestep < 0.0f || timestep > 1.0f) {
        return JNI_FALSE;
    }

    state->prepare_geometry(width, height);
    const bool use_cache = frame0_id >= 0 && frame1_id >= 0;
    bool need_load0 = true;
    bool need_load1 = true;
    if (use_cache) {
        if (state->cached_id0 == frame0_id) {
            need_load0 = false;
        } else if (state->cached_id1 == frame0_id) {
            state->img0_chw.swap(state->img1_chw);
            std::swap(state->cached_id0, state->cached_id1);
            need_load0 = false;
        }
        if (state->cached_id1 == frame1_id) {
            need_load1 = false;
        }
    }
    if (need_load0) {
        jbyte* f0_ptr = env->GetByteArrayElements(frame0_j, nullptr);
        if (f0_ptr == nullptr) return JNI_FALSE;
        state->rgb_to_padded_chw(reinterpret_cast<const uint8_t*>(f0_ptr), state->img0_chw);
        env->ReleaseByteArrayElements(frame0_j, f0_ptr, JNI_ABORT);
        state->cached_id0 = use_cache ? frame0_id : -1;
    }
    if (need_load1) {
        jbyte* f1_ptr = env->GetByteArrayElements(frame1_j, nullptr);
        if (f1_ptr == nullptr) return JNI_FALSE;
        state->rgb_to_padded_chw(reinterpret_cast<const uint8_t*>(f1_ptr), state->img1_chw);
        env->ReleaseByteArrayElements(frame1_j, f1_ptr, JNI_ABORT);
        state->cached_id1 = use_cache ? frame1_id : -1;
    }

    const OrtApi* api = state->api;
    if (state->cached_div_val == nullptr || state->cached_grid_val == nullptr || state->cached_out_val == nullptr) {
        return JNI_FALSE;
    }
    const int64_t img_shape[4] = {1, 3, state->pad_h, state->pad_w};
    const int64_t t_shape[4] = {1, 1, 1, 1};
    float t_val = timestep;

    OrtValue* owned_in[3] = {nullptr, nullptr, nullptr};
    auto cleanup = [&]() {
        for (OrtValue* v : owned_in) {
            if (v != nullptr) api->ReleaseValue(v);
        }
    };

    const size_t img_bytes = state->img0_chw.size() * sizeof(float);
    if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
            state->mem_info, state->img0_chw.data(), img_bytes, img_shape, 4,
            ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &owned_in[0])) {
        log_ort_status(api, st, "CreateTensor(img0)");
        cleanup();
        return JNI_FALSE;
    }
    if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
            state->mem_info, state->img1_chw.data(), img_bytes, img_shape, 4,
            ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &owned_in[1])) {
        log_ort_status(api, st, "CreateTensor(img1)");
        cleanup();
        return JNI_FALSE;
    }
    if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
            state->mem_info, &t_val, sizeof(float), t_shape, 4,
            ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &owned_in[2])) {
        log_ort_status(api, st, "CreateTensor(timestep)");
        cleanup();
        return JNI_FALSE;
    }

    const OrtValue* in_vals[5] = {
        owned_in[0],
        owned_in[1],
        owned_in[2],
        state->cached_div_val,
        state->cached_grid_val,
    };
    OrtValue* out_val = state->cached_out_val;
    const char* input_names[5] = {"img0", "img1", "timestep", "tenFlow_div", "backwarp_tenGrid"};
    const char* output_names[1] = {"frame"};
    if (OrtStatus* st = api->Run(state->session, nullptr, input_names, in_vals, 5, output_names, 1, &out_val)) {
        log_ort_status(api, st, "Run");
        cleanup();
        return JNI_FALSE;
    }

    jbyte* out_ptr = env->GetByteArrayElements(out_rgb_j, nullptr);
    if (out_ptr == nullptr) {
        cleanup();
        return JNI_FALSE;
    }
    state->chw_to_rgb(state->out_chw.data(), reinterpret_cast<uint8_t*>(out_ptr));
    env->ReleaseByteArrayElements(out_rgb_j, out_ptr, 0);
    cleanup();
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_muyuchat_core_sdnative_NativeRifeInterpolator_nativeInterpolate(
    JNIEnv* env,
    jobject,
    jlong handle,
    jbyteArray frame0_j,
    jbyteArray frame1_j,
    jint width,
    jint height,
    jfloat timestep,
    jbyteArray out_rgb_j) {
    return run_interpolate_pair(env, handle, frame0_j, frame1_j, width, height, timestep, out_rgb_j, -1, -1);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_muyuchat_core_sdnative_NativeRifeInterpolator_nativeInterpolateCached(
    JNIEnv* env,
    jobject,
    jlong handle,
    jbyteArray frame0_j,
    jbyteArray frame1_j,
    jint width,
    jint height,
    jfloat timestep,
    jbyteArray out_rgb_j,
    jlong frame0_id,
    jlong frame1_id) {
    return run_interpolate_pair(env, handle, frame0_j, frame1_j, width, height, timestep, out_rgb_j, frame0_id, frame1_id);
}

extern "C" JNIEXPORT void JNICALL
Java_com_muyuchat_core_sdnative_NativeRifeInterpolator_nativeDestroy(
    JNIEnv*,
    jobject,
    jlong handle) {
    delete reinterpret_cast<RifeSession*>(handle);
}
