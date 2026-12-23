// Lightweight on-device CodeFormer + YuNet face restoration bridge via the APK's bundled
// libonnxruntime.so (loaded lazily with dlopen, zero link-time coupling to sherpa-onnx or sd.cpp).
//
// Self-contained: no OpenCV dependency. Implements YuNet (640x640) anchor decoding + NMS,
// closed-form 2D Umeyama similarity alignment against FFHQ 5-point landmarks, EMA temporal
// landmark smoothing, bilinear warpAffine (reflect-101 forward / constant inverse), feathered
// elliptical mask blending, and CodeFormer ONNX inference (input [1,3,512,512] f32, weight f64).
//
// Zero chipset/device-model gating: returns null/false cleanly if ORT or model files are absent.

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <memory>
#include <string>
#include <vector>

#include "third_party/onnxruntime/onnxruntime_c_api.h"

namespace {

constexpr const char* kTag = "McaCodeFormerOrt";
constexpr int kDetSize = 640;
constexpr int kCfSize = 512;
constexpr float kDetScoreThresh = 0.60f;
constexpr float kDetNmsThresh = 0.30f;

constexpr std::array<std::array<float, 2>, 5> kFfhq5pt = {{
    {192.98138f, 239.94708f},
    {318.90277f, 240.19360f},
    {256.63416f, 314.01935f},
    {201.26117f, 371.41043f},
    {313.08905f, 371.15118f},
}};

struct FaceDet {
    float x1, y1, x2, y2, score;
    float lm[5][2];
};

struct Affine2x3 {
    float m[6];  // [a, b, tx, c, d, ty] -> x' = a*x + b*y + tx, y' = c*x + d*y + ty
};

inline float clampf(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}

inline int reflect101(int p, int len) {
    if (len <= 1) return 0;
    while (p < 0 || p >= len) {
        if (p < 0) p = -p;
        if (p >= len) p = 2 * len - 2 - p;
    }
    return p;
}

inline float sample_bilinear_u8_reflect(const uint8_t* rgb, int w, int h, float fx, float fy, int c) {
    const int x0 = static_cast<int>(std::floor(fx));
    const int y0 = static_cast<int>(std::floor(fy));
    const float dx = fx - static_cast<float>(x0);
    const float dy = fy - static_cast<float>(y0);
    const int rx0 = reflect101(x0, w);
    const int rx1 = reflect101(x0 + 1, w);
    const int ry0 = reflect101(y0, h);
    const int ry1 = reflect101(y0 + 1, h);
    const float v00 = rgb[(ry0 * w + rx0) * 3 + c];
    const float v10 = rgb[(ry0 * w + rx1) * 3 + c];
    const float v01 = rgb[(ry1 * w + rx0) * 3 + c];
    const float v11 = rgb[(ry1 * w + rx1) * 3 + c];
    return (v00 * (1.0f - dx) + v10 * dx) * (1.0f - dy) + (v01 * (1.0f - dx) + v11 * dx) * dy;
}

inline bool invert_affine(const Affine2x3& a, Affine2x3& inv) {
    const float det = a.m[0] * a.m[4] - a.m[1] * a.m[3];
    if (std::fabs(det) < 1e-8f || !std::isfinite(det)) return false;
    const float id = 1.0f / det;
    inv.m[0] = a.m[4] * id;
    inv.m[1] = -a.m[1] * id;
    inv.m[3] = -a.m[3] * id;
    inv.m[4] = a.m[0] * id;
    inv.m[2] = -(inv.m[0] * a.m[2] + inv.m[1] * a.m[5]);
    inv.m[5] = -(inv.m[3] * a.m[2] + inv.m[4] * a.m[5]);
    return true;
}

// Closed-form 2D similarity transform (Umeyama without reflection) mapping src 5 pts -> dst 5 pts.
bool estimate_similarity_5pt(const float src[5][2], Affine2x3& out) {
    double mx = 0.0, my = 0.0, dx_m = 0.0, dy_m = 0.0;
    for (int i = 0; i < 5; ++i) {
        mx += src[i][0];
        my += src[i][1];
        dx_m += kFfhq5pt[i][0];
        dy_m += kFfhq5pt[i][1];
    }
    mx *= 0.2;
    my *= 0.2;
    dx_m *= 0.2;
    dy_m *= 0.2;

    double var_s = 0.0;
    double a_sum = 0.0;
    double b_sum = 0.0;
    for (int i = 0; i < 5; ++i) {
        const double sx = src[i][0] - mx;
        const double sy = src[i][1] - my;
        const double tx = kFfhq5pt[i][0] - dx_m;
        const double ty = kFfhq5pt[i][1] - dy_m;
        var_s += sx * sx + sy * sy;
        // Minimize sum || s*R*s_i - t_i ||^2 where R = [[cos, -sin], [sin, cos]].
        a_sum += sx * tx + sy * ty;
        b_sum += sx * ty - sy * tx;
    }
    if (var_s < 1e-6 || (std::fabs(a_sum) < 1e-9 && std::fabs(b_sum) < 1e-9)) return false;
    const double a = a_sum / var_s;  // s * cos
    const double b = b_sum / var_s;  // s * sin
    const double scale = std::hypot(a, b);
    if (!std::isfinite(scale) || scale < 0.05 || scale > 40.0) return false;
    out.m[0] = static_cast<float>(a);
    out.m[1] = static_cast<float>(-b);
    out.m[2] = static_cast<float>(dx_m - (a * mx - b * my));
    out.m[3] = static_cast<float>(b);
    out.m[4] = static_cast<float>(a);
    out.m[5] = static_cast<float>(dy_m - (b * mx + a * my));
    return true;
}

float iou(const FaceDet& a, const FaceDet& b) {
    const float xx1 = std::max(a.x1, b.x1);
    const float yy1 = std::max(a.y1, b.y1);
    const float xx2 = std::min(a.x2, b.x2);
    const float yy2 = std::min(a.y2, b.y2);
    const float iw = std::max(0.0f, xx2 - xx1);
    const float ih = std::max(0.0f, yy2 - yy1);
    const float inter = iw * ih;
    const float ua = (a.x2 - a.x1) * (a.y2 - a.y1) + (b.x2 - b.x1) * (b.y2 - b.y1) - inter;
    return ua > 0.0f ? inter / ua : 0.0f;
}

void build_feathered_mask(std::vector<float>& mask) {
    // Smooth elliptical mask matching the PC B-pipeline (center 256,268; axes 195,225; feather ~24px).
    mask.assign(kCfSize * kCfSize, 0.0f);
    for (int y = 0; y < kCfSize; ++y) {
        const float dy = (static_cast<float>(y) - 268.0f) / 225.0f;
        for (int x = 0; x < kCfSize; ++x) {
            const float dx = (static_cast<float>(x) - 256.0f) / 195.0f;
            const float d = std::sqrt(dx * dx + dy * dy);
            // Smoothstep transition between r=0.80 (fully restored) and r=1.08 (original).
            const float t = clampf((1.08f - d) / (1.08f - 0.80f), 0.0f, 1.0f);
            mask[y * kCfSize + x] = t * t * (3.0f - 2.0f * t);
        }
    }
}

void log_ort_status(const OrtApi* api, OrtStatus* status, const char* where) {
    if (status == nullptr) return;
    __android_log_print(ANDROID_LOG_WARN, kTag, "%s failed: %s", where, api->GetErrorMessage(status));
    api->ReleaseStatus(status);
}

struct CodeFormerSession {
    void* ort_lib = nullptr;
    const OrtApi* api = nullptr;
    OrtEnv* env = nullptr;
    OrtSessionOptions* opts = nullptr;
    OrtSession* det_sess = nullptr;
    OrtSession* cf_sess = nullptr;
    OrtMemoryInfo* mem_info = nullptr;

    std::vector<float> det_in_chw;
    std::vector<float> cf_in_chw;
    std::vector<float> cf_out_rgb;  // [512*512*3] in [0..255]
    std::vector<float> base_mask;
    bool has_ema = false;
    float ema_lm[5][2] = {};

    ~CodeFormerSession() {
        if (api != nullptr) {
            if (mem_info != nullptr) api->ReleaseMemoryInfo(mem_info);
            if (det_sess != nullptr) api->ReleaseSession(det_sess);
            if (cf_sess != nullptr) api->ReleaseSession(cf_sess);
            if (opts != nullptr) api->ReleaseSessionOptions(opts);
            if (env != nullptr) api->ReleaseEnv(env);
        }
    }

    // Detects the largest face in an RGB image using YuNet (BGR [0..255] 640x640 input).
    bool detect_largest_face(const uint8_t* rgb, int w, int h, FaceDet& best) {
        det_in_chw.assign(3u * kDetSize * kDetSize, 0.0f);
        const size_t plane = static_cast<size_t>(kDetSize) * kDetSize;
        float* cb = det_in_chw.data();
        float* cg = cb + plane;
        float* cr = cg + plane;
        const float sx = static_cast<float>(w) / static_cast<float>(kDetSize);
        const float sy = static_cast<float>(h) / static_cast<float>(kDetSize);
        for (int y = 0; y < kDetSize; ++y) {
            const float fy = std::min(static_cast<float>(h - 1), (static_cast<float>(y) + 0.5f) * sy - 0.5f);
            for (int x = 0; x < kDetSize; ++x) {
                const float fx = std::min(static_cast<float>(w - 1), (static_cast<float>(x) + 0.5f) * sx - 0.5f);
                const size_t idx = static_cast<size_t>(y) * kDetSize + x;
                // OpenCV YuNet expects BGR channel order in [0, 255].
                cr[idx] = sample_bilinear_u8_reflect(rgb, w, h, fx, fy, 0);
                cg[idx] = sample_bilinear_u8_reflect(rgb, w, h, fx, fy, 1);
                cb[idx] = sample_bilinear_u8_reflect(rgb, w, h, fx, fy, 2);
            }
        }
        const int64_t in_shape[4] = {1, 3, kDetSize, kDetSize};
        OrtValue* in_val = nullptr;
        if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
                mem_info, det_in_chw.data(), det_in_chw.size() * sizeof(float), in_shape, 4,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in_val)) {
            log_ort_status(api, st, "det CreateTensor");
            return false;
        }
        const char* in_names[1] = {"input"};
        const char* out_names[12] = {
            "cls_8", "cls_16", "cls_32",
            "obj_8", "obj_16", "obj_32",
            "bbox_8", "bbox_16", "bbox_32",
            "kps_8", "kps_16", "kps_32",
        };
        OrtValue* outs[12] = {};
        OrtStatus* st = api->Run(det_sess, nullptr, in_names, &in_val, 1, out_names, 12, outs);
        api->ReleaseValue(in_val);
        if (st != nullptr) {
            log_ort_status(api, st, "det Run");
            for (OrtValue* v : outs) if (v != nullptr) api->ReleaseValue(v);
            return false;
        }

        std::vector<FaceDet> cands;
        const int strides[3] = {8, 16, 32};
        for (int s_idx = 0; s_idx < 3; ++s_idx) {
            const int stride = strides[s_idx];
            const int cols = kDetSize / stride;
            const int rows = kDetSize / stride;
            float* cls_p = nullptr;
            float* obj_p = nullptr;
            float* box_p = nullptr;
            float* kps_p = nullptr;
            api->GetTensorMutableData(outs[s_idx], reinterpret_cast<void**>(&cls_p));
            api->GetTensorMutableData(outs[s_idx + 3], reinterpret_cast<void**>(&obj_p));
            api->GetTensorMutableData(outs[s_idx + 6], reinterpret_cast<void**>(&box_p));
            api->GetTensorMutableData(outs[s_idx + 9], reinterpret_cast<void**>(&kps_p));
            for (int r = 0; r < rows; ++r) {
                for (int c = 0; c < cols; ++c) {
                    const int idx = r * cols + c;
                    const float cs = clampf(cls_p[idx], 0.0f, 1.0f);
                    const float os = clampf(obj_p[idx], 0.0f, 1.0f);
                    const float score = std::sqrt(cs * os);
                    if (score < kDetScoreThresh) continue;
                    const float cx = (static_cast<float>(c) + box_p[idx * 4 + 0]) * stride * sx;
                    const float cy = (static_cast<float>(r) + box_p[idx * 4 + 1]) * stride * sy;
                    const float bw = std::exp(clampf(box_p[idx * 4 + 2], -8.0f, 8.0f)) * stride * sx;
                    const float bh = std::exp(clampf(box_p[idx * 4 + 3], -8.0f, 8.0f)) * stride * sy;
                    FaceDet det{};
                    det.x1 = cx - bw * 0.5f;
                    det.y1 = cy - bh * 0.5f;
                    det.x2 = cx + bw * 0.5f;
                    det.y2 = cy + bh * 0.5f;
                    det.score = score;
                    for (int k = 0; k < 5; ++k) {
                        det.lm[k][0] = (static_cast<float>(c) + kps_p[idx * 10 + k * 2 + 0]) * stride * sx;
                        det.lm[k][1] = (static_cast<float>(r) + kps_p[idx * 10 + k * 2 + 1]) * stride * sy;
                    }
                    cands.push_back(det);
                }
            }
        }
        for (OrtValue* v : outs) if (v != nullptr) api->ReleaseValue(v);
        if (cands.empty()) return false;

        std::sort(cands.begin(), cands.end(), [](const FaceDet& a, const FaceDet& b) {
            return a.score > b.score;
        });
        std::vector<FaceDet> kept;
        for (const auto& d : cands) {
            bool suppress = false;
            for (const auto& k : kept) {
                if (iou(d, k) > kDetNmsThresh) { suppress = true; break; }
            }
            if (!suppress) kept.push_back(d);
        }
        if (kept.empty()) return false;
        best = *std::max_element(kept.begin(), kept.end(), [](const FaceDet& a, const FaceDet& b) {
            return (a.x2 - a.x1) * (a.y2 - a.y1) < (b.x2 - b.x1) * (b.y2 - b.y1);
        });
        return true;
    }

    bool restore_frame(uint8_t* rgb, int w, int h, float fidelity_w, float blend) {
        FaceDet det{};
        float lm[5][2];
        if (detect_largest_face(rgb, w, h, det)) {
            if (!has_ema) {
                std::memcpy(ema_lm, det.lm, sizeof(ema_lm));
                has_ema = true;
            } else {
                for (int k = 0; k < 5; ++k) {
                    ema_lm[k][0] = 0.60f * det.lm[k][0] + 0.40f * ema_lm[k][0];
                    ema_lm[k][1] = 0.60f * det.lm[k][1] + 0.40f * ema_lm[k][1];
                }
            }
            std::memcpy(lm, ema_lm, sizeof(lm));
        } else if (has_ema) {
            std::memcpy(lm, ema_lm, sizeof(lm));
        } else {
            return false;
        }

        Affine2x3 m_fwd{}, m_inv{};
        if (!estimate_similarity_5pt(lm, m_fwd) || !invert_affine(m_fwd, m_inv)) return false;

        cf_in_chw.assign(3u * kCfSize * kCfSize, 0.0f);
        const size_t plane = static_cast<size_t>(kCfSize) * kCfSize;
        float* c0 = cf_in_chw.data();
        float* c1 = c0 + plane;
        float* c2 = c1 + plane;
        for (int dy = 0; dy < kCfSize; ++dy) {
            for (int dx = 0; dx < kCfSize; ++dx) {
                const float sx = m_inv.m[0] * dx + m_inv.m[1] * dy + m_inv.m[2];
                const float sy = m_inv.m[3] * dx + m_inv.m[4] * dy + m_inv.m[5];
                const size_t idx = static_cast<size_t>(dy) * kCfSize + dx;
                c0[idx] = (sample_bilinear_u8_reflect(rgb, w, h, sx, sy, 0) / 255.0f - 0.5f) * 2.0f;
                c1[idx] = (sample_bilinear_u8_reflect(rgb, w, h, sx, sy, 1) / 255.0f - 0.5f) * 2.0f;
                c2[idx] = (sample_bilinear_u8_reflect(rgb, w, h, sx, sy, 2) / 255.0f - 0.5f) * 2.0f;
            }
        }

        const int64_t img_shape[4] = {1, 3, kCfSize, kCfSize};
        double weight_d = static_cast<double>(clampf(fidelity_w, 0.0f, 1.0f));
        OrtValue* in_vals[2] = {nullptr, nullptr};
        if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
                mem_info, cf_in_chw.data(), cf_in_chw.size() * sizeof(float), img_shape, 4,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in_vals[0])) {
            log_ort_status(api, st, "cf CreateTensor(input)");
            return false;
        }
        if (OrtStatus* st = api->CreateTensorWithDataAsOrtValue(
                mem_info, &weight_d, sizeof(double), nullptr, 0,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_DOUBLE, &in_vals[1])) {
            api->ReleaseValue(in_vals[0]);
            log_ort_status(api, st, "cf CreateTensor(weight)");
            return false;
        }
        const char* in_names[2] = {"input", "weight"};
        const char* out_names[1] = {"output"};
        OrtValue* out_val = nullptr;
        OrtStatus* st = api->Run(cf_sess, nullptr, in_names, in_vals, 2, out_names, 1, &out_val);
        api->ReleaseValue(in_vals[0]);
        api->ReleaseValue(in_vals[1]);
        if (st != nullptr || out_val == nullptr) {
            log_ort_status(api, st, "cf Run");
            if (out_val != nullptr) api->ReleaseValue(out_val);
            return false;
        }
        float* pred = nullptr;
        api->GetTensorMutableData(out_val, reinterpret_cast<void**>(&pred));
        cf_out_rgb.resize(3u * plane);
        for (size_t i = 0; i < plane; ++i) {
            cf_out_rgb[i * 3 + 0] = clampf((pred[i] * 0.5f + 0.5f) * 255.0f, 0.0f, 255.0f);
            cf_out_rgb[i * 3 + 1] = clampf((pred[plane + i] * 0.5f + 0.5f) * 255.0f, 0.0f, 255.0f);
            cf_out_rgb[i * 3 + 2] = clampf((pred[2 * plane + i] * 0.5f + 0.5f) * 255.0f, 0.0f, 255.0f);
        }
        api->ReleaseValue(out_val);

        // Inverse warp restored face + feathered mask back onto original RGB frame.
        const float eff_blend = clampf(blend, 0.0f, 1.0f);
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                const float fx = m_fwd.m[0] * x + m_fwd.m[1] * y + m_fwd.m[2];
                const float fy = m_fwd.m[3] * x + m_fwd.m[4] * y + m_fwd.m[5];
                if (fx < 0.0f || fy < 0.0f || fx >= static_cast<float>(kCfSize - 1) ||
                    fy >= static_cast<float>(kCfSize - 1)) {
                    continue;
                }
                const int ix = static_cast<int>(fx);
                const int iy = static_cast<int>(fy);
                const float dx = fx - static_cast<float>(ix);
                const float dy = fy - static_cast<float>(iy);
                const float m00 = base_mask[iy * kCfSize + ix];
                const float m10 = base_mask[iy * kCfSize + ix + 1];
                const float m01 = base_mask[(iy + 1) * kCfSize + ix];
                const float m11 = base_mask[(iy + 1) * kCfSize + ix + 1];
                const float alpha = eff_blend * ((m00 * (1.0f - dx) + m10 * dx) * (1.0f - dy) +
                                                 (m01 * (1.0f - dx) + m11 * dx) * dy);
                if (alpha <= 1e-4f) continue;
                uint8_t* dst = rgb + (static_cast<size_t>(y) * w + x) * 3u;
                for (int c = 0; c < 3; ++c) {
                    const float v00 = cf_out_rgb[(iy * kCfSize + ix) * 3 + c];
                    const float v10 = cf_out_rgb[(iy * kCfSize + ix + 1) * 3 + c];
                    const float v01 = cf_out_rgb[((iy + 1) * kCfSize + ix) * 3 + c];
                    const float v11 = cf_out_rgb[((iy + 1) * kCfSize + ix + 1) * 3 + c];
                    const float rv = (v00 * (1.0f - dx) + v10 * dx) * (1.0f - dy) +
                                     (v01 * (1.0f - dx) + v11 * dx) * dy;
                    const float out_v = rv * alpha + static_cast<float>(dst[c]) * (1.0f - alpha);
                    dst[c] = static_cast<uint8_t>(clampf(out_v + 0.5f, 0.0f, 255.0f));
                }
            }
        }
        return true;
    }
};

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_muyuchat_core_sdnative_NativeCodeFormerRestorer_nativeCreate(
    JNIEnv* env,
    jobject,
    jstring detector_path_j,
    jstring codeformer_path_j,
    jint threads) {
    if (detector_path_j == nullptr || codeformer_path_j == nullptr) return 0L;
    const char* det_p = env->GetStringUTFChars(detector_path_j, nullptr);
    const char* cf_p = env->GetStringUTFChars(codeformer_path_j, nullptr);
    if (det_p == nullptr || cf_p == nullptr) {
        if (det_p != nullptr) env->ReleaseStringUTFChars(detector_path_j, det_p);
        if (cf_p != nullptr) env->ReleaseStringUTFChars(codeformer_path_j, cf_p);
        return 0L;
    }
    std::string det_path(det_p);
    std::string cf_path(cf_p);
    env->ReleaseStringUTFChars(detector_path_j, det_p);
    env->ReleaseStringUTFChars(codeformer_path_j, cf_p);

    auto state = std::make_unique<CodeFormerSession>();
    state->ort_lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
    if (state->ort_lib == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "dlopen(libonnxruntime.so) failed: %s", dlerror());
        return 0L;
    }
    using OrtGetApiBaseFn = const OrtApiBase* (*)(void);
    auto get_base = reinterpret_cast<OrtGetApiBaseFn>(dlsym(state->ort_lib, "OrtGetApiBase"));
    if (get_base == nullptr || get_base() == nullptr) return 0L;
    state->api = get_base()->GetApi(ORT_API_VERSION);
    if (state->api == nullptr) return 0L;

    const OrtApi* api = state->api;
    if (OrtStatus* st = api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "mca_codeformer", &state->env)) {
        log_ort_status(api, st, "CreateEnv");
        return 0L;
    }
    if (OrtStatus* st = api->CreateSessionOptions(&state->opts)) {
        log_ort_status(api, st, "CreateSessionOptions");
        return 0L;
    }
    const int clamped_threads = std::max(1, std::min(8, static_cast<int>(threads)));
    if (OrtStatus* st = api->SetIntraOpNumThreads(state->opts, clamped_threads)) log_ort_status(api, st, "SetThreads");
    if (OrtStatus* st = api->SetSessionExecutionMode(state->opts, ORT_SEQUENTIAL)) log_ort_status(api, st, "SetExecMode");
    if (OrtStatus* st = api->SetSessionGraphOptimizationLevel(state->opts, ORT_ENABLE_ALL)) log_ort_status(api, st, "SetOpt");
    if (OrtStatus* st = api->CreateSession(state->env, det_path.c_str(), state->opts, &state->det_sess)) {
        log_ort_status(api, st, "CreateSession(yunet)");
        return 0L;
    }
    if (OrtStatus* st = api->CreateSession(state->env, cf_path.c_str(), state->opts, &state->cf_sess)) {
        log_ort_status(api, st, "CreateSession(codeformer)");
        return 0L;
    }
    if (OrtStatus* st = api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &state->mem_info)) {
        log_ort_status(api, st, "CreateCpuMemoryInfo");
        return 0L;
    }
    build_feathered_mask(state->base_mask);
    __android_log_print(ANDROID_LOG_INFO, kTag, "initialized CodeFormer+YuNet threads=%d", clamped_threads);
    return reinterpret_cast<jlong>(state.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_muyuchat_core_sdnative_NativeCodeFormerRestorer_nativeRestoreRgb(
    JNIEnv* env,
    jobject,
    jlong handle,
    jbyteArray rgb_j,
    jint width,
    jint height,
    jfloat fidelity_w,
    jfloat blend) {
    auto* state = reinterpret_cast<CodeFormerSession*>(handle);
    if (state == nullptr || state->cf_sess == nullptr || rgb_j == nullptr) return JNI_FALSE;
    if (width <= 0 || height <= 0 || width > 4096 || height > 4096) return JNI_FALSE;
    const jsize expected = width * height * 3;
    if (env->GetArrayLength(rgb_j) < expected) return JNI_FALSE;
    jbyte* ptr = env->GetByteArrayElements(rgb_j, nullptr);
    if (ptr == nullptr) return JNI_FALSE;
    const bool restored = state->restore_frame(
        reinterpret_cast<uint8_t*>(ptr), static_cast<int>(width), static_cast<int>(height), fidelity_w, blend);
    env->ReleaseByteArrayElements(rgb_j, ptr, restored ? 0 : JNI_ABORT);
    return restored ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_muyuchat_core_sdnative_NativeCodeFormerRestorer_nativeDestroy(
    JNIEnv*,
    jobject,
    jlong handle) {
    delete reinterpret_cast<CodeFormerSession*>(handle);
}
