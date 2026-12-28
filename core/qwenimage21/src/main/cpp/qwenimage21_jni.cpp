// JNI bridge for com.scsonic.qwenimage21.QwenImage21 -> MNN QwenImage21Diffusion
// + native Hexagon HTP / Vulkan Compute / OpenCL layer-by-layer streaming DiT (DMD2 2-step Q4/Q8 .qi21),
// TAEQI2.1 tiny VAE, and optional Qwen3-VL-4B -> 8B Ridge projector.
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <exception>
#include <fstream>
#include <functional>
#include <memory>
#include <mutex>
#include <new>
#include <random>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>
#if !defined(_WIN32)
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <unistd.h>
#endif
#include <MNN/expr/Module.hpp>
#include <MNN/expr/Executor.hpp>
#include <MNN/expr/ExecutorScope.hpp>
#include <llm/llm.hpp>
#include <cv/cv.hpp>
#include "diffusion/qwen_image21_diffusion.hpp"
#include "dit_cl/dit_engine.h"
#include "dit_cl/vk_engine.h"
#include "dit_cl/gemm_bench.h"
#include "dit_htp/htp_engine.h"

using namespace MNN::DIFFUSION;

#define LOG_TAG "QwenImage21"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
constexpr size_t kMaxNativeErrorBytes = 512;
constexpr int kBackendCpu = 0;
constexpr int kBackendOpenCl = 1;
constexpr int kBackendQnn = 2;
constexpr int kBackendOpenClStreaming = 3;
constexpr int kBackendVulkanStreaming = 4;
constexpr int kBackendHtpStreaming = 5;

thread_local std::string g_lastBoundaryError;
std::mutex g_qnnRuntimeMutex;
std::string g_qnnRuntimePath;
#if !defined(_WIN32)
std::vector<void*> g_qnnRuntimeHandles;
#endif

struct Handle {
    std::string modelDir;
    std::unique_ptr<Diffusion> model;
    QwenImage21Diffusion* qwen = nullptr;  // same object, typed (only for legacy MNN backend)
    std::mutex mutex;
    int errorCode = QwenImage21Diffusion::kOk;
    std::string error;

    int requestedBackendCode = kBackendCpu;
    MNNForwardType requestedBackend = MNN_FORWARD_CPU;
    MNNForwardType effectiveBackend = MNN_FORWARD_CPU;
    bool qnnRequested = false;
    bool streamingRequested = false;
    bool useVulkan = false;
    bool useHtp = false;
    bool useDitQ8 = false;
    bool useTextEncoder4B = false;

    bool backendResolved = false;
    bool nativeRunCompleted = false;
    bool backendExecutionConfirmed = false;
    int generationCount = 0;

    // Telemetry for the most recent run (populated truthfully after execution).
    std::string teCacheDir;
    bool teCacheHit = false;
    double teMs = 0.0;
    std::string effectiveBackendLabel = "NONE";
    std::string textEncoderVariant = "unknown";
    std::string vaeVariant = "unknown";
    std::string ditQuant = "unknown";
    int ditVersion = 0;
    double peakRssMb = 0.0;
    double prefixMs = 0.0;
    double step1Ms = 0.0;
    double step2Ms = 0.0;
};

const char* mnnBackendName(MNNForwardType backend) noexcept {
    switch (backend) {
        case MNN_FORWARD_CPU: return "MNN_CPU";
        case MNN_FORWARD_OPENCL: return "MNN_OPENCL";
        case MNN_FORWARD_OPENGL: return "MNN_OPENGL";
        case MNN_FORWARD_VULKAN: return "MNN_VULKAN";
        case MNN_FORWARD_NN: return "MNN_NN";
        case MNN_FORWARD_HEXAGON: return "MNN_HEXAGON";
        default: return "MNN_UNKNOWN";
    }
}

const char* requestedBackendName(const Handle& handle) noexcept {
    if (handle.requestedBackendCode == kBackendOpenClStreaming) return "QI21_OPENCL_STREAMING";
    if (handle.requestedBackendCode == kBackendVulkanStreaming) return "QI21_VULKAN_STREAMING";
    if (handle.requestedBackendCode == kBackendHtpStreaming) return "QI21_HTP_STREAMING";
    if (handle.qnnRequested) return "MNN_QNN";
    return mnnBackendName(handle.requestedBackend);
}

const char* effectiveBackendName(const Handle& handle) noexcept {
    if (handle.streamingRequested) {
        return handle.effectiveBackendLabel.c_str();
    }
    if (handle.qnnRequested && handle.effectiveBackend == MNN_FORWARD_NN) return "MNN_QNN";
    return mnnBackendName(handle.effectiveBackend);
}

std::string jsonEscape(const std::string& input) {
    std::string out;
    out.reserve(input.size() + 8);
    for (char c : input) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) >= 0x20) out.push_back(c);
                break;
        }
    }
    return out;
}

std::string executionAuditJson(const Handle& handle) {
    const std::string reqName = requestedBackendName(handle);
    const std::string effName = effectiveBackendName(handle);
    const bool backendMatch = handle.nativeRunCompleted && handle.backendResolved && reqName == effName;
    const bool adapterFallback = handle.nativeRunCompleted && !backendMatch;
    std::ostringstream json;
    json << "{"
         << "\"nativeExecution\":" << (handle.nativeRunCompleted ? "true" : "false") << ","
         << "\"fallback\":" << (adapterFallback ? "true" : "false") << ","
         << "\"fallbackScope\":\"adapter_backend_resolution\","
         << "\"nativeGenerationSequence\":" << handle.generationCount << ","
         << "\"nativeRunCompleted\":" << (handle.nativeRunCompleted ? "true" : "false") << ","
         << "\"backendExecutionConfirmedByNative\":"
         << (handle.backendExecutionConfirmed ? "true" : "false") << ","
         << "\"backendExecutionProof\":\""
         << (handle.streamingRequested ? "qi21_native_streaming_engine_run" : "mnn_runtime_resolution_after_native_run")
         << "\","
         << "\"backendExecutionScope\":\"primary_runtime\","
         << "\"requestedBackend\":\"" << jsonEscape(reqName) << "\","
         << "\"effectiveBackend\":\"" << jsonEscape(effName) << "\","
         << "\"backendResolved\":" << (handle.backendResolved ? "true" : "false") << ","
         << "\"nativeGenerationCount\":" << handle.generationCount << ","
         << "\"backendMatch\":" << (backendMatch ? "true" : "false") << ","
         << "\"textEncoderVariant\":\"" << jsonEscape(handle.textEncoderVariant) << "\","
         << "\"vaeVariant\":\"" << jsonEscape(handle.vaeVariant) << "\","
         << "\"ditQuant\":\"" << jsonEscape(handle.ditQuant) << "\","
         << "\"ditVersion\":" << handle.ditVersion << ","
         << "\"peakRssMb\":" << static_cast<long>(std::llround(handle.peakRssMb)) << ","
         << "\"prefixMs\":" << static_cast<long>(std::llround(handle.prefixMs)) << ","
         << "\"step1Ms\":" << static_cast<long>(std::llround(handle.step1Ms)) << ","
         << "\"step2Ms\":" << static_cast<long>(std::llround(handle.step2Ms)) << ","
         << "\"teMs\":" << static_cast<long>(std::llround(handle.teMs)) << ","
         << "\"teCacheHit\":" << (handle.teCacheHit ? "true" : "false") << ","
         << "\"ditPrecision\":\""
         << (handle.useHtp ? "fp16_hmx"
                           : (handle.streamingRequested ? (handle.useDitQ8 ? "q8_gpu" : "q4_gpu") : "mnn_default"))
         << "\""
         << "}";
    return json.str();
}

void setBoundedError(std::string& destination, const char* message) noexcept {
    try {
        if (message == nullptr) {
            destination.clear();
            return;
        }
        destination.assign(message, std::min(std::strlen(message), kMaxNativeErrorBytes));
    } catch (...) {
        destination.clear();
    }
}

void setHandleError(Handle& handle, int code, const char* message) noexcept {
    handle.errorCode = code;
    setBoundedError(handle.error, message);
}

const char* errorOrFallback(const std::string& error, const char* fallback) noexcept {
    return error.empty() ? fallback : error.c_str();
}

std::string toString(JNIEnv* env, jstring s) {
    if (s == nullptr) return std::string();
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (chars == nullptr) throw std::runtime_error("JNI could not read a string argument");
    std::string result;
    try {
        result.assign(chars);
    } catch (...) {
        env->ReleaseStringUTFChars(s, chars);
        throw;
    }
    env->ReleaseStringUTFChars(s, chars);
    return result;
}

bool isDirectory(const std::string& path) noexcept {
#if defined(_WIN32)
    (void)path;
    return false;
#else
    struct stat info{};
    return !path.empty() && ::stat(path.c_str(), &info) == 0 && S_ISDIR(info.st_mode);
#endif
}

bool isReadableFile(const std::string& path) noexcept {
#if defined(_WIN32)
    (void)path;
    return false;
#else
    struct stat info{};
    return !path.empty() && ::stat(path.c_str(), &info) == 0 && S_ISREG(info.st_mode);
#endif
}

bool preloadQnnRuntime(const std::string& path, std::string& error) {
    std::lock_guard<std::mutex> lock(g_qnnRuntimeMutex);
    if (path.empty()) return true;
    if (!isDirectory(path)) {
        error = "QNN runtime path is not a readable directory";
        return false;
    }
    if (!g_qnnRuntimePath.empty() && g_qnnRuntimePath != path) {
        error = "QNN runtime path cannot change while the isolated worker is alive";
        return false;
    }
    if (!g_qnnRuntimeHandles.empty()) return true;
#if defined(_WIN32)
    error = "QNN runtime preload is unavailable on Windows";
    return false;
#else
    const std::string systemPath = path + "/libQnnSystem.so";
    const std::string htpPath = path + "/libQnnHtp.so";
    void* system = ::dlopen(systemPath.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!system) {
        const char* detail = ::dlerror();
        error = std::string("cannot load ") + systemPath + ": " + (detail ? detail : "unknown error");
        return false;
    }
    void* htp = ::dlopen(htpPath.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!htp) {
        const char* detail = ::dlerror();
        error = std::string("cannot load ") + htpPath + ": " + (detail ? detail : "unknown error");
        ::dlclose(system);
        return false;
    }
    g_qnnRuntimeHandles.push_back(system);
    g_qnnRuntimeHandles.push_back(htp);

    const char* optionalNames[] = {
        "libQnnHtpPrepare.so",
        "libQnnHtpV68Stub.so", "libQnnHtpV68CalculatorStub.so",
        "libQnnHtpV69Stub.so", "libQnnHtpV69CalculatorStub.so",
        "libQnnHtpV73Stub.so", "libQnnHtpV73CalculatorStub.so",
        "libQnnHtpV75Stub.so", "libQnnHtpV75CalculatorStub.so",
        "libQnnHtpV79Stub.so", "libQnnHtpV79CalculatorStub.so",
        "libQnnHtpV81Stub.so", "libQnnHtpV81CalculatorStub.so"
    };
    for (const char* name : optionalNames) {
        const std::string candidate = path + "/" + name;
        if (!isReadableFile(candidate)) continue;
        void* handle = ::dlopen(candidate.c_str(), RTLD_NOW | RTLD_GLOBAL);
        if (handle != nullptr) {
            g_qnnRuntimeHandles.push_back(handle);
        } else {
            const char* detail = ::dlerror();
            LOGI("QNN optional runtime %s not preloaded: %s", name, detail ? detail : "unknown error");
        }
    }
    g_qnnRuntimePath = path;
    return true;
#endif
}

void generateGaussianNoise(std::vector<float>& out, int seed) {
    std::mt19937 rng(static_cast<uint32_t>(seed));
    std::normal_distribution<float> dist(0.0f, 1.0f);
    for (float& v : out) v = dist(rng);
}

inline float fp16ToF32(uint16_t h) {
    uint32_t s = static_cast<uint32_t>(h >> 15) << 31;
    uint32_t e = (h >> 10) & 0x1F;
    uint32_t m = h & 0x3FF;
    uint32_t f;
    if (e == 0) {
        if (m == 0) f = s;
        else {
            e = 1;
            while ((m & 0x400) == 0) { m <<= 1; e--; }
            m &= 0x3FF;
            f = s | ((e + 112) << 23) | (m << 13);
        }
    } else if (e == 31) {
        f = s | 0x7F800000 | (m << 13);
    } else {
        f = s | ((e + 112) << 23) | (m << 13);
    }
    float out;
    std::memcpy(&out, &f, 4);
    return out;
}

std::string resolveQi21Path(const std::string& modelDir, bool preferQ8) {
    const std::string q8Path = modelDir + "/dit_dmd2_2step_q8.qi21";
    const std::string q4Path = modelDir + "/dit_dmd2_2step.qi21";
    if (preferQ8 && isReadableFile(q8Path)) return q8Path;
    if (isReadableFile(q4Path)) return q4Path;
    if (isReadableFile(q8Path)) return q8Path;
    return "";
}

std::string resolveVaeDecoderPath(const std::string& modelDir, bool preferTiny, std::string& variant) {
    const std::string tinyPath = modelDir + "/vae_decoder_tiny.mnn";
    const std::string fullPath = modelDir + "/vae_decoder.mnn";
    if (preferTiny && isReadableFile(tinyPath)) {
        variant = "taeqi2_1_tiny";
        return tinyPath;
    }
    if (isReadableFile(fullPath)) {
        variant = "full_vae";
        return fullPath;
    }
    if (isReadableFile(tinyPath)) {
        variant = "taeqi2_1_tiny";
        return tinyPath;
    }
    variant = "missing";
    return "";
}

std::string resolveVaeEncoderPath(const std::string& modelDir, bool preferTiny) {
    const std::string tinyPath = modelDir + "/vae_encoder_tiny.mnn";
    const std::string fullPath = modelDir + "/vae_encoder.mnn";
    if (preferTiny && isReadableFile(tinyPath)) return tinyPath;
    if (isReadableFile(fullPath)) return fullPath;
    if (isReadableFile(tinyPath)) return tinyPath;
    return "";
}

// Projects Qwen3-VL-4B hidden states [L, in_dim(2560)] -> Qwen3-VL-8B space [L, out_dim(4096)]
// using learned Ridge linear adapter `proj_4b_to_8b.bin`:
//   Header: char magic[4]="Q4B8", uint32 in_dim, uint32 out_dim, uint32 reserved
//   Body:   uint16 W[out_dim, in_dim] (fp16), float b[out_dim] (fp32)
bool project4BTo8B(const std::string& projPath, const float* src, int L, int inDim,
                   std::vector<float>& dst, std::string& err) {
    std::ifstream f(projPath, std::ios::binary);
    if (!f) { err = "Missing 4B->8B projector: " + projPath; return false; }
    char magic[4] = {};
    uint32_t dims[3] = {};
    f.read(magic, 4);
    f.read(reinterpret_cast<char*>(dims), 12);
    if (!f || std::memcmp(magic, "Q4B8", 4) != 0 || static_cast<int>(dims[0]) != inDim || dims[1] != 4096) {
        err = "Invalid 4B->8B projector header";
        return false;
    }
    constexpr int outDim = 4096;
    std::vector<uint16_t> W(static_cast<size_t>(outDim) * inDim);
    std::vector<float> b(outDim);
    f.read(reinterpret_cast<char*>(W.data()), static_cast<std::streamsize>(W.size() * sizeof(uint16_t)));
    f.read(reinterpret_cast<char*>(b.data()), static_cast<std::streamsize>(b.size() * sizeof(float)));
    if (!f) { err = "Truncated 4B->8B projector"; return false; }

    dst.resize(static_cast<size_t>(L) * outDim);
    for (int t = 0; t < L; ++t) {
        const float* x = src + static_cast<size_t>(t) * inDim;
        float* y = dst.data() + static_cast<size_t>(t) * outDim;
        for (int o = 0; o < outDim; ++o) {
            const uint16_t* wp = W.data() + static_cast<size_t>(o) * inDim;
            float acc = b[o];
#if defined(__ARM_FP16_FORMAT_IEEE)
            const __fp16* wh = reinterpret_cast<const __fp16*>(wp);
            for (int k = 0; k < inDim; ++k) acc += x[k] * static_cast<float>(wh[k]);
#else
            for (int k = 0; k < inDim; ++k) acc += x[k] * fp16ToF32(wp[k]);
#endif
            y[o] = acc;
        }
    }
    return true;
}

bool encodeText4B(const std::string& modelDir, const std::string& prompt, int threads,
                  std::vector<float>& out4096, int& outL, std::string& err) {
    constexpr int kDropIdx = 14;
    const char* kSysPrompt = "Comprehend and analyze the provided prompt.";
    const std::string teDir = modelDir + "/text_encoder_4b";
    const std::string cfg = teDir + "/te_config.json";
    if (!isReadableFile(cfg)) { err = "Missing Qwen3-VL-4B config: " + cfg; return false; }

    std::shared_ptr<MNN::Transformer::Llm> te(MNN::Transformer::Llm::createLLM(cfg), MNN::Transformer::Llm::destroy);
    if (!te) { err = "Cannot create Qwen3-VL-4B encoder"; return false; }
    std::ostringstream runtimeCfg;
    runtimeCfg << "{\"backend_type\":\"cpu\",\"thread_num\":" << std::max(1, threads) << "}";
    te->set_config(runtimeCfg.str());
    if (!te->load()) { err = "Qwen3-VL-4B load failed"; return false; }

    const std::string fullPrompt =
        std::string("<|im_start|>system\n") + kSysPrompt + "<|im_end|>\n<|im_start|>user\n" +
        prompt + "<|im_end|>\n<|im_start|>assistant\n";
    auto ids = te->tokenizer_encode(fullPrompt);
    if (static_cast<int>(ids.size()) <= kDropIdx || te->forward(ids) == nullptr) {
        err = "Qwen3-VL-4B forward failed";
        return false;
    }
    std::vector<float> hidden2560;
    int inDim = 2560;
    {
        auto outs = te->getOutputs();
        if (outs.empty()) { err = "Qwen3-VL-4B returned no outputs"; return false; }
        MNN::Express::VARP hvar;
        for (int i = static_cast<int>(outs.size()) - 1; i >= 0; --i) {
            auto info = outs[i]->getInfo();
            if (info && info->dim.size() == 3 && info->dim[2] >= 2048) {
                hvar = MNN::Express::_Convert(outs[i], MNN::Express::NCHW);
                inDim = info->dim[2];
                break;
            }
        }
        if (!hvar.get()) { err = "Cannot find 4B hidden state output"; return false; }
        const int T = hvar->getInfo()->dim[1];
        if (T <= kDropIdx) { err = "Qwen3-VL-4B output sequence shorter than system prefix"; return false; }
        outL = T - kDropIdx;
        hidden2560.resize(static_cast<size_t>(outL) * inDim);
        std::memcpy(hidden2560.data(), hvar->readMap<float>() + static_cast<size_t>(kDropIdx) * inDim,
                    hidden2560.size() * sizeof(float));
        outs.clear();
        te->reset();
    }
    te.reset();
    return project4BTo8B(teDir + "/proj_4b_to_8b.bin", hidden2560.data(), outL, inDim, out4096, err);
}

// Standalone Qwen3-VL-8B prompt encoding (used when a .qi21 bundle omits legacy dit.mnn).
bool encodeText8BDirect(const std::string& modelDir, const std::string& prompt, int threads,
                        std::vector<float>& out4096, int& outL, std::string& err) {
    constexpr int kDim = 4096;
    constexpr int kDropIdx = 14;
    const char* kSysPrompt = "Comprehend and analyze the provided prompt.";
    const char* kTeOut = "/Add_182_output_0";
    const std::string cfg = modelDir + "/text_encoder/te_config.json";
    if (!isReadableFile(cfg)) { err = "Missing Qwen3-VL-8B config: " + cfg; return false; }

    std::shared_ptr<MNN::Transformer::Llm> te(MNN::Transformer::Llm::createLLM(cfg), MNN::Transformer::Llm::destroy);
    if (!te) { err = "Cannot create Qwen3-VL-8B encoder"; return false; }
    std::ostringstream runtimeCfg;
    runtimeCfg << "{\"backend_type\":\"cpu\",\"thread_num\":" << std::max(1, threads) << "}";
    te->set_config(runtimeCfg.str());
    if (!te->load()) { err = "Qwen3-VL-8B load failed"; return false; }

    const std::string fullPrompt =
        std::string("<|im_start|>system\n") + kSysPrompt + "<|im_end|>\n<|im_start|>user\n" +
        prompt + "<|im_end|>\n<|im_start|>assistant\n";
    auto ids = te->tokenizer_encode(fullPrompt);
    if (static_cast<int>(ids.size()) <= kDropIdx || te->forward(ids) == nullptr) {
        err = "Qwen3-VL-8B forward failed";
        return false;
    }
    auto outs = te->getOutputs();
    const int idx = te->getOutputIndex(kTeOut);
    if (idx < 0 || idx >= static_cast<int>(outs.size())) {
        err = "Qwen3-VL-8B missing pre-norm output tensor /Add_182_output_0";
        return false;
    }
    auto hidden = MNN::Express::_Convert(outs[idx], MNN::Express::NCHW);
    const auto* info = hidden->getInfo();
    if (!info || info->dim.size() != 3 || info->dim[2] != kDim || info->dim[1] <= kDropIdx) {
        err = "Qwen3-VL-8B hidden state shape mismatch";
        return false;
    }
    outL = info->dim[1] - kDropIdx;
    out4096.resize(static_cast<size_t>(outL) * kDim);
    std::memcpy(out4096.data(), hidden->readMap<float>() + static_cast<size_t>(kDropIdx) * kDim,
                out4096.size() * sizeof(float));
    outs.clear();
    te->reset();
    te.reset();
    return true;
}

bool encodeText4B(const std::string& modelDir, const std::string& prompt, int threads,
                  std::vector<float>& out4096, int& outL, std::string& err);

// -----------------------------------------------------------------------------
// Lossless bounded disk cache for Qwen3-VL text encoder embeddings (.qte).
//   Key  : RFC 6234 SHA-256 of version + variant + weight size/mtime + prompt.
//   Limit: <= 8 files and <= 32 MiB total (LRU evicted by mtime on write).
// -----------------------------------------------------------------------------
namespace {
constexpr uint32_t kTeCacheMagic = 0x31455451u; // "QTE1" LE
constexpr uint32_t kTeCacheDim = 4096u;
constexpr uint32_t kTeCacheMaxSeq = 4096u;
constexpr size_t kTeCacheMaxEntries = 8u;
constexpr uint64_t kTeCacheMaxBytes = 32ULL * 1024ULL * 1024ULL;

std::string sha256Hex(const std::string& data) {
    static const uint32_t k[64] = {
        0x428a2f98u,0x71374491u,0xb5c0fbcfu,0xe9b5dba5u,0x3956c25bu,0x59f111f1u,0x923f82a4u,0xab1c5ed5u,
        0xd807aa98u,0x12835b01u,0x243185beu,0x550c7dc3u,0x72be5d74u,0x80deb1feu,0x9bdc06a7u,0xc19bf174u,
        0xe49b69c1u,0xefbe4786u,0x0fc19dc6u,0x240ca1ccu,0x2de92c6fu,0x4a7484aau,0x5cb0a9dcu,0x76f988dau,
        0x983e5152u,0xa831c66du,0xb00327c8u,0xbf597fc7u,0xc6e00bf3u,0xd5a79147u,0x06ca6351u,0x14292967u,
        0x27b70a85u,0x2e1b2138u,0x4d2c6dfcu,0x53380d13u,0x650a7354u,0x766a0abbu,0x81c2c92eu,0x92722c85u,
        0xa2bfe8a1u,0xa81a664bu,0xc24b8b70u,0xc76c51a3u,0xd192e819u,0xd6990624u,0xf40e3585u,0x106aa070u,
        0x19a4c116u,0x1e376c08u,0x2748774cu,0x34b0bcb5u,0x391c0cb3u,0x4ed8aa4au,0x5b9cca4fu,0x682e6ff3u,
        0x748f82eeu,0x78a5636fu,0x84c87814u,0x8cc70208u,0x90befffau,0xa4506cebu,0xbef9a3f7u,0xc67178f2u
    };
    auto rotr = [](uint32_t x, uint32_t n) { return (x >> n) | (x << (32u - n)); };
    uint32_t h[8] = {
        0x6a09e667u,0xbb67ae85u,0x3c6ef372u,0xa54ff53au,
        0x510e527fu,0x9b05688cu,0x1f83d9abu,0x5be0cd19u
    };
    std::vector<uint8_t> msg(data.begin(), data.end());
    const uint64_t bitLen = static_cast<uint64_t>(msg.size()) * 8ULL;
    msg.push_back(0x80u);
    while ((msg.size() % 64u) != 56u) msg.push_back(0x00u);
    for (int i = 7; i >= 0; --i) msg.push_back(static_cast<uint8_t>((bitLen >> (i * 8)) & 0xFFu));

    uint32_t w[64];
    for (size_t off = 0; off < msg.size(); off += 64u) {
        for (int i = 0; i < 16; ++i) {
            w[i] = (static_cast<uint32_t>(msg[off + i * 4 + 0]) << 24) |
                   (static_cast<uint32_t>(msg[off + i * 4 + 1]) << 16) |
                   (static_cast<uint32_t>(msg[off + i * 4 + 2]) << 8) |
                   static_cast<uint32_t>(msg[off + i * 4 + 3]);
        }
        for (int i = 16; i < 64; ++i) {
            const uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
            const uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
        for (int i = 0; i < 64; ++i) {
            const uint32_t S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
            const uint32_t ch = (e & f) ^ ((~e) & g);
            const uint32_t t1 = hh + S1 + ch + k[i] + w[i];
            const uint32_t S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
            const uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            const uint32_t t2 = S0 + maj;
            hh = g; g = f; f = e; e = d + t1;
            d = c; c = b; b = a; a = t1 + t2;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d;
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
    }
    static const char* kHex = "0123456789abcdef";
    std::string out(64, '0');
    for (int i = 0; i < 8; ++i) {
        for (int j = 0; j < 8; ++j) out[i * 8 + j] = kHex[(h[i] >> ((7 - j) * 4)) & 0xFu];
    }
    return out;
}

uint32_t fnv1aBytes(const void* data, size_t n) noexcept {
    const auto* p = static_cast<const uint8_t*>(data);
    uint32_t h = 2166136261u;
    for (size_t i = 0; i < n; ++i) { h ^= p[i]; h *= 16777619u; }
    return h;
}

std::string fileStamp(const std::string& path) {
#if !defined(_WIN32)
    struct stat st{};
    if (stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode)) {
        return std::to_string(static_cast<long long>(st.st_size)) + ":" +
               std::to_string(static_cast<long long>(st.st_mtime));
    }
#endif
    return "missing";
}

std::string teCacheKeyPath(const std::string& cacheDir, const std::string& variant,
                           const std::string& modelDir, const std::string& prompt) {
    if (cacheDir.empty()) return "";
    std::ostringstream key;
    key << "qte1\n" << variant << "\n";
    if (variant == "qwen3_vl_4b_ridge") {
        key << fileStamp(modelDir + "/text_encoder_4b/llm.mnn.weight") << "\n"
            << fileStamp(modelDir + "/text_encoder_4b/proj_4b_to_8b.bin") << "\n";
    } else {
        key << fileStamp(modelDir + "/text_encoder/llm.mnn.weight") << "\n";
    }
    key << prompt;
    return cacheDir + "/" + sha256Hex(key.str()) + ".qte";
}

bool tryLoadTeCache(const std::string& path, std::vector<float>& out4096, int& outL) {
#if !defined(_WIN32)
    if (path.empty()) return false;
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    uint32_t hdr[4] = {};
    if (std::fread(hdr, sizeof(uint32_t), 4, f) != 4 ||
        hdr[0] != kTeCacheMagic || hdr[1] == 0u || hdr[1] > kTeCacheMaxSeq || hdr[2] != kTeCacheDim) {
        std::fclose(f);
        unlink(path.c_str());
        return false;
    }
    const uint32_t L = hdr[1];
    const size_t nFloats = static_cast<size_t>(L) * kTeCacheDim;
    const size_t dataBytes = nFloats * sizeof(float);
    struct stat st{};
    if (fstat(fileno(f), &st) != 0 || static_cast<uint64_t>(st.st_size) != 16ULL + dataBytes) {
        std::fclose(f);
        unlink(path.c_str());
        return false;
    }
    out4096.resize(nFloats);
    const bool ok = (std::fread(out4096.data(), 1, dataBytes, f) == dataBytes) &&
                    (fnv1aBytes(out4096.data(), dataBytes) == hdr[3]);
    std::fclose(f);
    if (!ok) {
        out4096.clear();
        unlink(path.c_str());
        return false;
    }
    outL = static_cast<int>(L);
    utimes(path.c_str(), nullptr);
    return true;
#else
    (void)path; (void)out4096; (void)outL;
    return false;
#endif
}

void pruneTeCacheDir(const std::string& cacheDir) {
#if !defined(_WIN32)
    DIR* dir = opendir(cacheDir.c_str());
    if (!dir) return;
    struct Entry { std::string path; time_t mtime; uint64_t bytes; };
    std::vector<Entry> entries;
    uint64_t total = 0;
    while (struct dirent* ent = readdir(dir)) {
        const std::string name(ent->d_name);
        if (name.size() < 5 || name.compare(name.size() - 4, 4, ".qte") != 0) continue;
        const std::string full = cacheDir + "/" + name;
        struct stat st{};
        if (stat(full.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) continue;
        entries.push_back({full, st.st_mtime, static_cast<uint64_t>(st.st_size)});
        total += static_cast<uint64_t>(st.st_size);
    }
    closedir(dir);
    std::sort(entries.begin(), entries.end(), [](const Entry& a, const Entry& b) {
        return a.mtime < b.mtime;
    });
    size_t remaining = entries.size();
    for (const auto& e : entries) {
        if (remaining <= kTeCacheMaxEntries && total <= kTeCacheMaxBytes) break;
        if (unlink(e.path.c_str()) == 0) {
            total = (total >= e.bytes) ? (total - e.bytes) : 0;
            remaining--;
        }
    }
#else
    (void)cacheDir;
#endif
}

void saveTeCache(const std::string& cacheDir, const std::string& path, const std::vector<float>& data, int L) {
#if !defined(_WIN32)
    if (cacheDir.empty() || path.empty() || L <= 0 || static_cast<uint32_t>(L) > kTeCacheMaxSeq) return;
    const size_t dataBytes = static_cast<size_t>(L) * kTeCacheDim * sizeof(float);
    if (data.size() * sizeof(float) != dataBytes || 16ULL + dataBytes > kTeCacheMaxBytes) return;
    mkdir(cacheDir.c_str(), 0700);
    const std::string tmpPath = path + "." + std::to_string(static_cast<long>(getpid())) + ".tmp";
    FILE* f = std::fopen(tmpPath.c_str(), "wb");
    if (!f) return;
    const uint32_t hdr[4] = {
        kTeCacheMagic,
        static_cast<uint32_t>(L),
        kTeCacheDim,
        fnv1aBytes(data.data(), dataBytes)
    };
    const bool ok = (std::fwrite(hdr, sizeof(uint32_t), 4, f) == 4) &&
                    (std::fwrite(data.data(), 1, dataBytes, f) == dataBytes) &&
                    (std::fflush(f) == 0) &&
                    (fsync(fileno(f)) == 0);
    std::fclose(f);
    if (!ok || std::rename(tmpPath.c_str(), path.c_str()) != 0) {
        unlink(tmpPath.c_str());
        return;
    }
    pruneTeCacheDir(cacheDir);
#else
    (void)cacheDir; (void)path; (void)data; (void)L;
#endif
}
} // namespace

template <typename DitEngineT>
bool runStreamingDmd2T2IImpl(Handle* handle, const std::string& qi21Path, const std::string& prompt,
                             const std::string& outputPng, int seed, int width, int height,
                             bool preferTinyVae, int threads, std::function<void(int)> cb) {
    const int w = std::max(256, ((width > 0 ? width : 512) / 32) * 32);
    const int h = std::max(256, ((height > 0 ? height : 512) / 32) * 32);
    const int latW = w / 16, latH = h / 16, N = latW * latH;

    handle->peakRssMb = 0.0;
    handle->prefixMs = 0.0;
    handle->step1Ms = 0.0;
    handle->step2Ms = 0.0;
    handle->teMs = 0.0;
    handle->teCacheHit = false;

    if (cb) cb(2);
    const auto teT0 = std::chrono::steady_clock::now();
    int L = 0;
    std::vector<float> textHost;
    const bool has4B = isReadableFile(handle->modelDir + "/text_encoder_4b/llm.mnn.weight") &&
                       isReadableFile(handle->modelDir + "/text_encoder_4b/proj_4b_to_8b.bin");
    if (handle->useTextEncoder4B && has4B) {
        handle->textEncoderVariant = "qwen3_vl_4b_ridge";
        const std::string cachePath = teCacheKeyPath(handle->teCacheDir, "qwen3_vl_4b_ridge", handle->modelDir, prompt);
        if (tryLoadTeCache(cachePath, textHost, L)) {
            handle->teCacheHit = true;
            LOGI("TE-4B cache hit (L=%d)", L);
        } else {
            LOGI("Encoding prompt with Qwen3-VL-4B + 4B->8B Ridge projector");
            if (!encodeText4B(handle->modelDir, prompt, threads, textHost, L, handle->error)) {
                handle->errorCode = QwenImage21Diffusion::kRuntimeError;
                return false;
            }
            saveTeCache(handle->teCacheDir, cachePath, textHost, L);
        }
    } else if (handle->qwen != nullptr) {
        handle->textEncoderVariant = "qwen3_vl_8b";
        handle->qwen->setImageSize(w, h);
        auto textHidden = handle->qwen->encodePrompt(prompt);
        if (textHidden.get() == nullptr) {
            handle->errorCode = QwenImage21Diffusion::kRuntimeError;
            handle->error = "Text encoder failed";
            return false;
        }
        L = textHidden->getInfo()->dim[1];
        textHost.resize(static_cast<size_t>(L) * 4096);
        std::memcpy(textHost.data(), textHidden->readMap<float>(), textHost.size() * sizeof(float));
        textHidden = nullptr;
    } else {
        handle->textEncoderVariant = "qwen3_vl_8b";
        const std::string cachePath = teCacheKeyPath(handle->teCacheDir, "qwen3_vl_8b", handle->modelDir, prompt);
        if (tryLoadTeCache(cachePath, textHost, L)) {
            handle->teCacheHit = true;
            LOGI("TE-8B cache hit (L=%d)", L);
        } else {
            if (!encodeText8BDirect(handle->modelDir, prompt, threads, textHost, L, handle->error)) {
                handle->errorCode = QwenImage21Diffusion::kRuntimeError;
                return false;
            }
            saveTeCache(handle->teCacheDir, cachePath, textHost, L);
        }
    }
    handle->teMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - teT0).count();
    if (cb) cb(15);

    std::string vaeVariant;
    const std::string vaePath = resolveVaeDecoderPath(handle->modelDir, preferTinyVae, vaeVariant);
    if (vaePath.empty()) {
        handle->errorCode = QwenImage21Diffusion::kModelError;
        handle->error = "Missing vae_decoder_tiny.mnn and vae_decoder.mnn";
        return false;
    }
    handle->vaeVariant = vaeVariant;

    DitEngineT dit;
    if (!dit.load(qi21Path, false)) {
        handle->errorCode = QwenImage21Diffusion::kModelError;
        handle->error = std::string("Failed to load ") +
                        (handle->useHtp ? "HTP" : (handle->useVulkan ? "Vulkan" : "OpenCL")) +
                        " streaming DiT: " + qi21Path;
        return false;
    }
    const char* engineTag = handle->useHtp ? "HTP" : (handle->useVulkan ? "Vulkan" : "OpenCL");
    const char* engineLabel = handle->useHtp ? "QI21_HTP_STREAMING"
                            : (handle->useVulkan ? "QI21_VULKAN_STREAMING" : "QI21_OPENCL_STREAMING");
    handle->ditVersion = static_cast<int>(dit.header().version);
    handle->ditQuant = (dit.header().version == qi21::kFormatVersionQ8) ? "q8" : "q4";

    std::vector<uint16_t> txtH;
    if (!dit.embedText(textHost.data(), L, txtH)) {
        dit.unload();
        handle->errorCode = QwenImage21Diffusion::kRuntimeError;
        handle->error = "Streaming DiT embedText failed";
        return false;
    }
    textHost.clear();
    textHost.shrink_to_fit();

    std::vector<float> cosTab, sinTab;
    qi21::Qi21Engine::buildT2IRope(L, latH, latW, cosTab, sinTab);

    std::vector<std::vector<uint16_t>> pk, pv;
    qi21::StepTimings tmPre;
    if (!dit.runPrefix(txtH.data(), L, cosTab.data(), sinTab.data(), pk, pv, &tmPre)) {
        dit.unload();
        handle->errorCode = QwenImage21Diffusion::kRuntimeError;
        handle->error = "Streaming DiT prefix pass failed";
        return false;
    }
    handle->prefixMs = tmPre.total_ms;
    handle->peakRssMb = std::max(handle->peakRssMb, tmPre.peak_rss_mb);
    LOGI("Streaming DMD2 (%s, v%u) prefix P=%d: %.1f ms (peak RSS %.0f MiB)",
         engineTag, dit.header().version, L, tmPre.total_ms, tmPre.peak_rss_mb);
    if (cb) cb(25);

    std::vector<float> noise(static_cast<size_t>(N) * 64);
    generateGaussianNoise(noise, seed);

    std::vector<float> latents;
    const bool ok = dit.denoise2Step(
        noise.data(), N,
        cosTab.data() + static_cast<size_t>(L) * 64, sinTab.data() + static_cast<size_t>(L) * 64,
        pk, pv, L, latents,
        [&](int stepIdx, double ms) {
            if (stepIdx == 0) handle->step1Ms = ms;
            else if (stepIdx == 1) handle->step2Ms = ms;
            LOGI("Streaming DMD2 (%s) step %d/2: %.1f ms", engineTag, stepIdx + 1, ms);
            if (cb) cb(stepIdx == 0 ? 60 : 90);
        });
    double curRss = 0.0, peakRss = 0.0;
    qi21::Qi21Engine::readMemoryMB(curRss, peakRss);
    handle->peakRssMb = std::max(handle->peakRssMb, peakRss);
    dit.unload();
    if (!ok) {
        handle->errorCode = QwenImage21Diffusion::kRuntimeError;
        handle->error = "Streaming DiT 2-step denoise failed";
        return false;
    }

    std::vector<float> nchw(static_cast<size_t>(64) * N);
    for (int n = 0; n < N; ++n)
        for (int c = 0; c < 64; ++c) nchw[static_cast<size_t>(c) * N + n] = latents[static_cast<size_t>(n) * 64 + c];

    MNN::ScheduleConfig sc;
    MNN::BackendConfig bc;
    sc.type = MNN_FORWARD_CPU;
    sc.numThread = std::max(1, threads);
    bc.memory = MNN::BackendConfig::Memory_Low;
    bc.precision = MNN::BackendConfig::Precision_Low;
    sc.backendConfig = &bc;
    std::shared_ptr<MNN::Express::Executor::RuntimeManager> vaeRt(
        MNN::Express::Executor::RuntimeManager::createRuntimeManager(sc));
    MNN::Express::Module::Config mcfg;
    mcfg.shapeMutable = true;
    mcfg.rearrange = true;
    std::unique_ptr<MNN::Express::Module> vae(
        MNN::Express::Module::load({"latent"}, {"image"}, vaePath.c_str(), vaeRt, &mcfg));
    if (!vae) {
        handle->errorCode = QwenImage21Diffusion::kModelError;
        handle->error = "Failed to load VAE decoder: " + vaePath;
        return false;
    }
    auto latVar = MNN::Express::_Input({1, 64, latH, latW}, MNN::Express::NCHW, halide_type_of<float>());
    std::memcpy(latVar->writeMap<float>(), nchw.data(), nchw.size() * sizeof(float));
    auto vaeOut = vae->onForward({latVar});
    if (vaeOut.empty()) {
        handle->errorCode = QwenImage21Diffusion::kRuntimeError;
        handle->error = "VAE decode failed";
        return false;
    }
    auto img = MNN::Express::_Convert(vaeOut[0], MNN::Express::NCHW);
    if (!QwenImage21Diffusion::saveRGBA(img, outputPng)) {
        handle->errorCode = QwenImage21Diffusion::kRuntimeError;
        handle->error = "Failed to save output PNG";
        return false;
    }
    handle->effectiveBackendLabel = engineLabel;
    if (cb) cb(100);
    return true;
}

template <typename DitEngineT>
bool runStreamingDmd2EditImpl(Handle* handle, const std::string& qi21Path, const std::string& prompt,
                              const std::string& inputImagesJoined, const std::string& outputPng,
                              int seed, int reqW, int reqH, bool preferTinyVae, int threads,
                              std::function<void(int)> cb) {
    using namespace MNN::CV;
    constexpr int kDim = 4096;
    constexpr int kDropIdx = 14;
    constexpr int kImagePadId = 151655;
    const char* kSysPrompt = "Comprehend and analyze the provided prompt.";
    const char* kTeOut = "/Add_182_output_0";

    handle->peakRssMb = 0.0;
    handle->prefixMs = 0.0;
    handle->step1Ms = 0.0;
    handle->step2Ms = 0.0;

    std::vector<std::string> paths;
    size_t start = 0;
    while (start <= inputImagesJoined.size() && paths.size() < 2) {
        const size_t bar = inputImagesJoined.find('|', start);
        const std::string p = (bar == std::string::npos) ? inputImagesJoined.substr(start)
                                                         : inputImagesJoined.substr(start, bar - start);
        if (!p.empty()) paths.push_back(p);
        if (bar == std::string::npos) break;
        start = bar + 1;
    }
    if (paths.empty()) {
        handle->errorCode = QwenImage21Diffusion::kModelError;
        handle->error = "No reference images provided";
        return false;
    }

    const int outW = std::max(256, ((reqW > 0 ? reqW : 384) / 32) * 32);
    const int outH = std::max(256, ((reqH > 0 ? reqH : outW) / 32) * 32);
    const int outLatW = outW / 16, outLatH = outH / 16, outN = outLatW * outLatH;

    const double refAreaScale = (paths.size() == 1) ? 1.0 : std::max(0.25, 1.0 / static_cast<double>(paths.size()));
    struct RefItem { MNN::Express::VARP bgr, rgb; int w, h, hc, wc, nc; };
    std::vector<RefItem> refs;
    for (size_t i = 0; i < paths.size(); ++i) {
        auto src = imread(paths[i]);
        if (!src.get() || !src->getInfo()) {
            handle->errorCode = QwenImage21Diffusion::kModelError;
            handle->error = "Cannot read input image: " + paths[i];
            return false;
        }
        const int srcH = src->getInfo()->dim[0], srcW = src->getInfo()->dim[1];
        const double ar = static_cast<double>(srcW) / srcH;
        const double area = static_cast<double>(outW) * outH * refAreaScale;
        const double fw = std::sqrt(area * ar);
        int rw = std::max(64, static_cast<int>(std::lround(fw / 32.0)) * 32);
        int rh = std::max(64, static_cast<int>(std::lround(fw / ar / 32.0)) * 32);
        if (paths.size() == 1 && reqW > 0 && reqH > 0) { rw = outW; rh = outH; }
        auto bgr = resize(src, {rw, rh}, 0, 0, INTER_CUBIC);
        bgr.fix(MNN::Express::VARP::CONSTANT);
        auto rgb = cvtColor(bgr, COLOR_BGR2RGB);
        rgb.fix(MNN::Express::VARP::CONSTANT);
        refs.push_back({bgr, rgb, rw, rh, rh / 16, rw / 16, (rh / 16) * (rw / 16)});
    }

    if (cb) cb(2);
    const bool has4B = isReadableFile(handle->modelDir + "/text_encoder_4b/llm.mnn.weight") &&
                       isReadableFile(handle->modelDir + "/text_encoder_4b/proj_4b_to_8b.bin");
    const bool use4B = handle->useTextEncoder4B && has4B;
    handle->textEncoderVariant = use4B ? "qwen3_vl_4b_ridge" : "qwen3_vl_8b";
    const std::string teSub = use4B ? "/text_encoder_4b" : "/text_encoder";
    const std::string cfg = handle->modelDir + teSub + "/te_vl_config.json";
    if (!isReadableFile(cfg)) {
        handle->errorCode = QwenImage21Diffusion::kModelError;
        handle->error = "Missing VL encoder config for image edit: " + cfg;
        return false;
    }
    std::shared_ptr<MNN::Transformer::Llm> te(MNN::Transformer::Llm::createLLM(cfg), MNN::Transformer::Llm::destroy);
    if (!te) { handle->error = "Cannot create VL encoder: " + cfg; return false; }
    std::ostringstream runtimeCfg;
    runtimeCfg << "{\"backend_type\":\"cpu\",\"thread_num\":" << std::max(1, threads) << "}";
    te->set_config(runtimeCfg.str());
    if (!te->load()) { handle->error = "VL encoder load failed"; return false; }

    MNN::Transformer::MultimodalPrompt mp;
    std::string imgTags;
    for (size_t i = 0; i < refs.size(); ++i) {
        const std::string key = "cond" + std::to_string(i + 1);
        imgTags += "<image" + std::to_string(i + 1) + "><img>" + key + "</img>";
        mp.images[key] = MNN::Transformer::PromptImagePart{refs[i].bgr, refs[i].w, refs[i].h};
    }
    mp.prompt_template = std::string("<|im_start|>system\n") + kSysPrompt + "<|im_end|>\n<|im_start|>user\n" +
                         imgTags + prompt + "<|im_end|>\n<|im_start|>assistant\n";
    auto ids = te->tokenizer_encode(mp);
    if (static_cast<int>(ids.size()) <= kDropIdx || te->forward(ids) == nullptr) {
        handle->error = "VL encoder forward failed";
        return false;
    }
    int L = 0;
    std::vector<float> textFull;
    std::vector<char> isPad;
    {
        auto outs = te->getOutputs();
        MNN::Express::VARP hidden;
        int inDim = kDim;
        if (!use4B) {
            const int idx = te->getOutputIndex(kTeOut);
            if (idx >= 0 && idx < static_cast<int>(outs.size())) {
                hidden = MNN::Express::_Convert(outs[idx], MNN::Express::NCHW);
            }
        } else {
            for (int i = static_cast<int>(outs.size()) - 1; i >= 0; --i) {
                auto info = outs[i]->getInfo();
                if (info && info->dim.size() == 3 && info->dim[2] >= 2048) {
                    hidden = MNN::Express::_Convert(outs[i], MNN::Express::NCHW);
                    inDim = info->dim[2];
                    break;
                }
            }
        }
        if (!hidden.get()) { handle->error = "VL encoder hidden state missing"; return false; }
        const int T = hidden->getInfo()->dim[1];
        if (T <= kDropIdx) { handle->error = "VL encoder output shorter than prefix"; return false; }
        L = T - kDropIdx;
        isPad.resize(L);
        for (int i = 0; i < L; ++i) isPad[i] = (ids[kDropIdx + i] == kImagePadId);
        if (use4B && inDim != kDim) {
            std::vector<float> raw(static_cast<size_t>(L) * inDim);
            std::memcpy(raw.data(), hidden->readMap<float>() + static_cast<size_t>(kDropIdx) * inDim, raw.size() * 4);
            outs.clear();
            te->reset();
            te.reset();
            if (!project4BTo8B(handle->modelDir + "/text_encoder_4b/proj_4b_to_8b.bin",
                               raw.data(), L, inDim, textFull, handle->error)) {
                return false;
            }
        } else {
            textFull.resize(static_cast<size_t>(L) * kDim);
            std::memcpy(textFull.data(), hidden->readMap<float>() + static_cast<size_t>(kDropIdx) * kDim, textFull.size() * 4);
            outs.clear();
            te->reset();
            te.reset();
        }
    }
    if (cb) cb(12);

    const std::string encPath = resolveVaeEncoderPath(handle->modelDir, preferTinyVae);
    if (encPath.empty()) {
        handle->errorCode = QwenImage21Diffusion::kModelError;
        handle->error = "Missing vae_encoder_tiny.mnn and vae_encoder.mnn";
        return false;
    }
    std::string vaeVariant;
    const std::string decPath = resolveVaeDecoderPath(handle->modelDir, preferTinyVae, vaeVariant);
    if (decPath.empty()) {
        handle->errorCode = QwenImage21Diffusion::kModelError;
        handle->error = "Missing vae_decoder_tiny.mnn and vae_decoder.mnn";
        return false;
    }
    handle->vaeVariant = vaeVariant;

    MNN::ScheduleConfig sc;
    MNN::BackendConfig bc;
    sc.type = MNN_FORWARD_CPU;
    sc.numThread = std::max(1, threads);
    bc.memory = MNN::BackendConfig::Memory_Low;
    bc.precision = MNN::BackendConfig::Precision_Low;
    sc.backendConfig = &bc;
    std::shared_ptr<MNN::Express::Executor::RuntimeManager> vaeRt(
        MNN::Express::Executor::RuntimeManager::createRuntimeManager(sc));
    MNN::Express::Module::Config mcfg;
    mcfg.shapeMutable = true;
    mcfg.rearrange = true;

    std::vector<std::vector<float>> condLats(refs.size());
    {
        std::unique_ptr<MNN::Express::Module> enc(
            MNN::Express::Module::load({"image"}, {"latent"}, encPath.c_str(), vaeRt, &mcfg));
        if (!enc) { handle->error = "Failed to load VAE encoder: " + encPath; return false; }
        for (size_t r = 0; r < refs.size(); ++r) {
            const int rw = refs[r].w, rh = refs[r].h, rn = refs[r].nc;
            const uint8_t* sp = refs[r].rgb->template readMap<uint8_t>();
            std::vector<float> rgba(static_cast<size_t>(4) * rh * rw);
            for (int i = 0; i < rh * rw; ++i) {
                for (int c = 0; c < 3; ++c) rgba[static_cast<size_t>(c) * rh * rw + i] = sp[i * 3 + c] / 127.5f - 1.0f;
                rgba[static_cast<size_t>(3) * rh * rw + i] = 1.0f;
            }
            auto inVar = MNN::Express::_Input({1, 4, rh, rw}, MNN::Express::NCHW, halide_type_of<float>());
            std::memcpy(inVar->writeMap<float>(), rgba.data(), rgba.size() * 4);
            auto out = enc->onForward({inVar});
            if (out.empty()) { handle->error = "VAE encode failed"; return false; }
            auto lat = MNN::Express::_Convert(out[0], MNN::Express::NCHW);
            const float* lp = lat->readMap<float>();
            condLats[r].resize(static_cast<size_t>(rn) * 64);
            for (int c = 0; c < 64; ++c)
                for (int n = 0; n < rn; ++n) condLats[r][static_cast<size_t>(n) * 64 + c] = lp[static_cast<size_t>(c) * rn + n];
        }
    }
    if (cb) cb(15);

    std::vector<int> padPos;
    for (int i = 0; i < L; ++i) if (isPad[i]) padPos.push_back(i);
    int expectedSlots = 0;
    for (auto& r : refs) expectedSlots += r.nc / 4;
    if (static_cast<int>(padPos.size()) != expectedSlots) { handle->error = "Vision slots mismatch"; return false; }

    struct Seg { bool isImg; int len; int refIdx; };
    std::vector<Seg> segs;
    int cursor = 0, slotCursor = 0;
    for (size_t i = 0; i < refs.size(); ++i) {
        const int nslots = refs[i].nc / 4;
        const int firstP = padPos[slotCursor];
        if (firstP > cursor) segs.push_back({false, firstP - cursor, -1});
        segs.push_back({true, refs[i].nc, static_cast<int>(i)});
        cursor = firstP + nslots;
        slotCursor += nslots;
    }
    if (cursor < L) segs.push_back({false, L - cursor, -1});

    int textLen = 0, P = 0;
    for (auto& s : segs) { P += s.len; if (!s.isImg) textLen += s.len; }
    std::vector<float> textRows(static_cast<size_t>(textLen) * kDim);
    for (int i = 0, dst = 0; i < L; ++i) {
        if (!isPad[i]) {
            std::memcpy(textRows.data() + static_cast<size_t>(dst) * kDim,
                        textFull.data() + static_cast<size_t>(i) * kDim, kDim * 4);
            ++dst;
        }
    }
    textFull.clear();
    textFull.shrink_to_fit();

    DitEngineT dit;
    if (!dit.load(qi21Path, false)) { handle->error = "Failed to load streaming DiT"; return false; }
    const char* engineTag = handle->useHtp ? "HTP" : (handle->useVulkan ? "Vulkan" : "OpenCL");
    const char* engineLabel = handle->useHtp ? "QI21_HTP_STREAMING"
                            : (handle->useVulkan ? "QI21_VULKAN_STREAMING" : "QI21_OPENCL_STREAMING");
    handle->ditVersion = static_cast<int>(dit.header().version);
    handle->ditQuant = (dit.header().version == qi21::kFormatVersionQ8) ? "q8" : "q4";

    std::vector<uint16_t> txtH;
    dit.embedText(textRows.data(), textLen, txtH);
    textRows.clear();
    textRows.shrink_to_fit();

    std::vector<std::vector<uint16_t>> condHs(refs.size());
    for (size_t i = 0; i < refs.size(); ++i) dit.embedImage(condLats[i].data(), refs[i].nc, condHs[i]);

    std::vector<uint16_t> prefixH(static_cast<size_t>(P) * kDim);
    std::vector<int> f, hp, wp;
    auto addTxt = [&](int st, int cnt) {
        for (int i = 0; i < cnt; ++i) { f.push_back(st + i); hp.push_back(st + i); wp.push_back(st + i); }
    };
    auto addGrid = [&](int fv, int gh, int gw) {
        for (int y = -(gh - gh / 2); y < gh / 2; ++y)
            for (int x = -(gw - gw / 2); x < gw / 2; ++x) { f.push_back(fv); hp.push_back(y); wp.push_back(x); }
    };
    int dst = 0, txtCur = 0, pos = 0;
    int b0s = 0, b0e = 0, b1s = 0, b1e = 0;
    for (auto& s : segs) {
        if (!s.isImg) {
            addTxt(pos, s.len);
            std::memcpy(prefixH.data() + static_cast<size_t>(dst) * kDim,
                        txtH.data() + static_cast<size_t>(txtCur) * kDim,
                        static_cast<size_t>(s.len) * kDim * 2);
            txtCur += s.len; dst += s.len; pos += s.len;
        } else {
            if (s.refIdx == 0) { b0s = dst; b0e = dst + s.len; }
            else if (s.refIdx == 1) { b1s = dst; b1e = dst + s.len; }
            addGrid(pos, refs[s.refIdx].hc, refs[s.refIdx].wc);
            std::memcpy(prefixH.data() + static_cast<size_t>(dst) * kDim, condHs[s.refIdx].data(),
                        static_cast<size_t>(s.len) * kDim * 2);
            dst += s.len; pos += std::max(refs[s.refIdx].hc, refs[s.refIdx].wc);
        }
    }
    addGrid(pos, outLatH, outLatW);
    std::vector<float> cosTab, sinTab;
    QwenImage21Diffusion::ropeFromPositions(f, hp, wp, cosTab, sinTab);

    std::vector<std::vector<uint16_t>> pk, pv;
    qi21::StepTimings tmPre;
    if (!dit.runPrefix(prefixH.data(), P, cosTab.data(), sinTab.data(), pk, pv, &tmPre, 0, b0s, b0e, b1s, b1e)) {
        dit.unload();
        handle->error = "Streaming Edit prefix failed";
        return false;
    }
    handle->prefixMs = tmPre.total_ms;
    handle->peakRssMb = std::max(handle->peakRssMb, tmPre.peak_rss_mb);
    if (cb) cb(30);

    std::vector<float> noise(static_cast<size_t>(outN) * 64);
    generateGaussianNoise(noise, seed);
    std::vector<float> latents;
    const bool ok = dit.denoise2Step(
        noise.data(), outN,
        cosTab.data() + static_cast<size_t>(P) * 64, sinTab.data() + static_cast<size_t>(P) * 64,
        pk, pv, P, latents,
        [&](int stepIdx, double ms) {
            if (stepIdx == 0) handle->step1Ms = ms;
            else if (stepIdx == 1) handle->step2Ms = ms;
            LOGI("Streaming DMD2 Edit (%s) step %d/2: %.1f ms", engineTag, stepIdx + 1, ms);
            if (cb) cb(stepIdx == 0 ? 62 : 92);
        });
    double curRss = 0.0, peakRss = 0.0;
    qi21::Qi21Engine::readMemoryMB(curRss, peakRss);
    handle->peakRssMb = std::max(handle->peakRssMb, peakRss);
    dit.unload();
    if (!ok) { handle->error = "Streaming Edit denoise failed"; return false; }

    std::vector<float> nchw(static_cast<size_t>(64) * outN);
    for (int n = 0; n < outN; ++n)
        for (int c = 0; c < 64; ++c) nchw[static_cast<size_t>(c) * outN + n] = latents[static_cast<size_t>(n) * 64 + c];
    std::unique_ptr<MNN::Express::Module> vae(
        MNN::Express::Module::load({"latent"}, {"image"}, decPath.c_str(), vaeRt, &mcfg));
    if (!vae) { handle->error = "Failed to load VAE decoder: " + decPath; return false; }
    auto latVar = MNN::Express::_Input({1, 64, outLatH, outLatW}, MNN::Express::NCHW, halide_type_of<float>());
    std::memcpy(latVar->writeMap<float>(), nchw.data(), nchw.size() * 4);
    auto vaeOut = vae->onForward({latVar});
    if (vaeOut.empty()) { handle->error = "VAE decode failed"; return false; }
    auto img = MNN::Express::_Convert(vaeOut[0], MNN::Express::NCHW);
    if (!QwenImage21Diffusion::saveRGBA(img, outputPng)) { handle->error = "Failed to save output PNG"; return false; }
    handle->effectiveBackendLabel = engineLabel;
    if (cb) cb(100);
    return true;
}

jlong createRuntime(JNIEnv* env, jstring modelDir, jint backendCode,
                    jboolean textEncoderOnCpu, jboolean vaeOnCpu,
                    jint memoryMode, jint threads) {
    const std::string dir = toString(env, modelDir);
    auto handle = std::make_unique<Handle>();
    handle->modelDir = dir;
    handle->requestedBackendCode = backendCode;

    if (backendCode == kBackendOpenClStreaming ||
        backendCode == kBackendVulkanStreaming ||
        backendCode == kBackendHtpStreaming) {
        const std::string qi21Path = resolveQi21Path(dir, false);
        if (qi21Path.empty()) {
            setBoundedError(g_lastBoundaryError,
                            "Streaming DMD2 backend requires dit_dmd2_2step.qi21 or dit_dmd2_2step_q8.qi21");
            return 0;
        }
        const bool has8BTe = isReadableFile(dir + "/text_encoder/te_config.json") &&
                             isReadableFile(dir + "/text_encoder/llm.mnn.weight");
        const bool has4BTe = isReadableFile(dir + "/text_encoder_4b/te_config.json") &&
                             isReadableFile(dir + "/text_encoder_4b/llm.mnn.weight") &&
                             isReadableFile(dir + "/text_encoder_4b/proj_4b_to_8b.bin");
        if (!has8BTe && !has4BTe) {
            setBoundedError(g_lastBoundaryError,
                            "Streaming DMD2 backend requires text_encoder/ (8B) or text_encoder_4b/ + proj_4b_to_8b.bin");
            return 0;
        }
        std::string vaeVariant;
        if (resolveVaeDecoderPath(dir, true, vaeVariant).empty()) {
            setBoundedError(g_lastBoundaryError,
                            "Streaming DMD2 backend requires vae_decoder_tiny.mnn or vae_decoder.mnn");
            return 0;
        }
        handle->streamingRequested = true;
        handle->useTextEncoder4B = (!has8BTe && has4BTe);
        handle->ditQuant = (qi21Path.find("_q8.qi21") != std::string::npos) ? "q8" : "q4";
        if (backendCode == kBackendHtpStreaming) {
            int htpArch = 0;
            std::string htpReason;
            const bool isQ4 = (handle->ditQuant == "q4");
            if (isQ4 && qi21::HtpQi21Engine::probeAvailable(&htpArch, &htpReason)) {
                handle->useHtp = true;
                handle->useVulkan = false;
                handle->effectiveBackendLabel = "QI21_HTP_STREAMING";
                LOGI("HTP streaming probe passed (arch=v%d)", htpArch);
            } else {
                handle->useHtp = false;
                handle->useVulkan = true;
                handle->effectiveBackendLabel = "QI21_VULKAN_STREAMING";
                LOGI("HTP streaming unavailable (%s); falling back to QI21_VULKAN_STREAMING",
                     !isQ4 ? "model is not Q4 .qi21 v1" : htpReason.c_str());
            }
        } else {
            handle->useHtp = false;
            handle->useVulkan = (backendCode == kBackendVulkanStreaming);
            handle->effectiveBackendLabel = handle->useVulkan ? "QI21_VULKAN_STREAMING" : "QI21_OPENCL_STREAMING";
        }
        handle->backendResolved = true;
        handle->vaeVariant = vaeVariant;
        handle->textEncoderVariant = handle->useTextEncoder4B ? "qwen3_vl_4b_ridge" : "qwen3_vl_8b";
        handle->nativeRunCompleted = false;
        handle->backendExecutionConfirmed = false;
        return reinterpret_cast<jlong>(handle.release());
    }

    const bool qnn = backendCode == kBackendQnn;
    const MNNForwardType backend = backendCode == kBackendCpu
        ? MNN_FORWARD_CPU
        : (qnn ? MNN_FORWARD_NN : MNN_FORWARD_OPENCL);
    handle->model.reset(Diffusion::createDiffusion(dir, QWEN_IMAGE_21, backend, memoryMode, 512,
                                                   512, textEncoderOnCpu, vaeOnCpu, GPU_MEMORY_BUFFER,
                                                   PRECISION_LOW, CFG_MODE_AUTO, std::max(1, static_cast<int>(threads))));
    handle->qwen = static_cast<QwenImage21Diffusion*>(handle->model.get());
    if (!handle->model || !handle->model->load()) {
        const char* detail = handle->qwen ? handle->qwen->lastError().c_str() : nullptr;
        setBoundedError(g_lastBoundaryError,
                        detail && *detail ? detail : "Failed to load Qwen-Image-2.1 runtime");
        LOGE("create failed: %s", errorOrFallback(g_lastBoundaryError, "Failed to load Qwen-Image-2.1 runtime"));
        return 0;
    }
    handle->requestedBackend = backend;
    handle->qnnRequested = qnn;
    handle->backendResolved = handle->qwen->resolveEffectiveBackendType(&handle->effectiveBackend);
    if (!handle->backendResolved) handle->effectiveBackend = static_cast<MNNForwardType>(-1);
    handle->textEncoderVariant = "qwen3_vl_8b";
    handle->vaeVariant = "full_vae";
    handle->ditQuant = "mnn_int4";
    handle->nativeRunCompleted = false;
    handle->backendExecutionConfirmed = false;
    return reinterpret_cast<jlong>(handle.release());
}

int executeGenerate(JNIEnv* env, Handle* handle, const std::string& prompt,
                    const std::string& inputImages, const std::string& outputPng,
                    int steps, int seed, int width, int height,
                    int modeCode, bool preferTinyVae, int threads, jobject listener) {
    jmethodID onProgress = nullptr;
    if (listener != nullptr) {
        jclass listenerClass = env->GetObjectClass(listener);
        if (listenerClass != nullptr) {
            onProgress = env->GetMethodID(listenerClass, "onProgress", "(I)V");
            env->DeleteLocalRef(listenerClass);
        }
    }
    auto callback = [env, listener, onProgress](int progress) {
        if (onProgress != nullptr) env->CallVoidMethod(listener, onProgress, static_cast<jint>(progress));
    };

    bool ok = false;
    if (handle->streamingRequested || modeCode == 1) {
        const std::string qi21Path = resolveQi21Path(handle->modelDir, handle->useDitQ8);
        if (qi21Path.empty()) {
            setHandleError(*handle, QwenImage21Diffusion::kModelError,
                           "No compatible .qi21 DMD2 2-step DiT file found in bundle directory");
            return handle->errorCode;
        }
        handle->error.clear();
        handle->errorCode = QwenImage21Diffusion::kOk;
        if (handle->useHtp) {
            const bool isQ4 = (qi21Path.find("_q8.qi21") == std::string::npos);
            if (isQ4) {
                if (inputImages.empty()) {
                    ok = runStreamingDmd2T2IImpl<qi21::HtpQi21Engine>(handle, qi21Path, prompt, outputPng, seed, width, height, preferTinyVae, threads, callback);
                } else {
                    ok = runStreamingDmd2EditImpl<qi21::HtpQi21Engine>(handle, qi21Path, prompt, inputImages, outputPng, seed, width, height, preferTinyVae, threads, callback);
                }
            }
            if (!ok) {
                LOGE("HTP streaming failed (%s); falling back to QI21_VULKAN_STREAMING",
                     isQ4 ? handle->error.c_str() : "model is not Q4 .qi21 v1");
                handle->error.clear();
                handle->errorCode = QwenImage21Diffusion::kOk;
                handle->useHtp = false;
                handle->useVulkan = true;
                if (inputImages.empty()) {
                    ok = runStreamingDmd2T2IImpl<qi21::VkQi21Engine>(handle, qi21Path, prompt, outputPng, seed, width, height, preferTinyVae, threads, callback);
                } else {
                    ok = runStreamingDmd2EditImpl<qi21::VkQi21Engine>(handle, qi21Path, prompt, inputImages, outputPng, seed, width, height, preferTinyVae, threads, callback);
                }
            }
        } else if (inputImages.empty()) {
            ok = handle->useVulkan
                ? runStreamingDmd2T2IImpl<qi21::VkQi21Engine>(handle, qi21Path, prompt, outputPng, seed, width, height, preferTinyVae, threads, callback)
                : runStreamingDmd2T2IImpl<qi21::Qi21Engine>(handle, qi21Path, prompt, outputPng, seed, width, height, preferTinyVae, threads, callback);
        } else {
            ok = handle->useVulkan
                ? runStreamingDmd2EditImpl<qi21::VkQi21Engine>(handle, qi21Path, prompt, inputImages, outputPng, seed, width, height, preferTinyVae, threads, callback)
                : runStreamingDmd2EditImpl<qi21::Qi21Engine>(handle, qi21Path, prompt, inputImages, outputPng, seed, width, height, preferTinyVae, threads, callback);
        }
        handle->backendResolved = ok;
        handle->nativeRunCompleted = ok;
        handle->backendExecutionConfirmed = ok;
        if (ok) {
            ++handle->generationCount;
            handle->errorCode = QwenImage21Diffusion::kOk;
            handle->error.clear();
        } else if (handle->errorCode == QwenImage21Diffusion::kOk) {
            handle->errorCode = QwenImage21Diffusion::kRuntimeError;
        }
        if (!ok && handle->error.empty()) {
            setBoundedError(handle->error, "Streaming DMD2 generation failed");
        }
        return handle->errorCode;
    }

    if (!handle->model || !handle->qwen) {
        throw std::runtime_error("Qwen-Image-2.1 runtime is not initialized");
    }
    if (width > 0 && height > 0) handle->qwen->setImageSize(width, height);
    ok = handle->model->run(prompt, outputPng, steps, seed, 1.0f, callback, inputImages);
    handle->backendResolved = handle->qwen->resolveEffectiveBackendType(&handle->effectiveBackend);
    if (!handle->backendResolved) handle->effectiveBackend = static_cast<MNNForwardType>(-1);
    handle->nativeRunCompleted = ok;
    handle->backendExecutionConfirmed = ok && handle->backendResolved &&
        handle->requestedBackend == handle->effectiveBackend;
    if (ok) ++handle->generationCount;
    handle->errorCode = ok ? QwenImage21Diffusion::kOk : handle->qwen->lastErrorCode();
    setBoundedError(handle->error, ok ? "" : handle->qwen->lastError().c_str());
    if (!ok) {
        if (handle->errorCode == QwenImage21Diffusion::kOk) {
            handle->errorCode = QwenImage21Diffusion::kRuntimeError;
        }
        if (handle->error.empty()) setBoundedError(handle->error, "Generation failed");
    }
    return handle->errorCode;
}
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeCreate(JNIEnv* env, jclass, jstring modelDir, jboolean useGpu,
                                                      jboolean textEncoderOnCpu, jboolean vaeOnCpu,
                                                      jint memoryMode, jint threads) {
    g_lastBoundaryError.clear();
    try {
        return createRuntime(env, modelDir, useGpu ? kBackendOpenCl : kBackendCpu,
                             textEncoderOnCpu, vaeOnCpu, memoryMode, threads);
    } catch (const std::bad_alloc&) {
        setBoundedError(g_lastBoundaryError, "Out of memory while creating Qwen-Image-2.1 runtime");
        return 0;
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
        return 0;
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown native exception while creating Qwen-Image-2.1 runtime");
        return 0;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeCreateWithBackend(JNIEnv* env, jclass, jstring modelDir,
                                                                  jint backendCode, jboolean textEncoderOnCpu,
                                                                  jboolean vaeOnCpu, jint memoryMode, jint threads) {
    g_lastBoundaryError.clear();
    try {
        if (backendCode < kBackendCpu || backendCode > kBackendHtpStreaming) {
            setBoundedError(g_lastBoundaryError, "Unsupported Qwen-Image-2.1 backend code");
            return 0;
        }
        return createRuntime(env, modelDir, backendCode, textEncoderOnCpu, vaeOnCpu, memoryMode, threads);
    } catch (const std::bad_alloc&) {
        setBoundedError(g_lastBoundaryError, "Out of memory while creating Qwen-Image-2.1 runtime");
        return 0;
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
        return 0;
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown native exception while creating Qwen-Image-2.1 runtime");
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeSetStreamingConfig(JNIEnv*, jclass, jlong ptr,
                                                                  jboolean useVulkan, jboolean useDitQ8,
                                                                  jboolean useTextEncoder4B) {
    auto handle = reinterpret_cast<Handle*>(ptr);
    if (!handle) return;
    std::lock_guard<std::mutex> lock(handle->mutex);
    handle->useDitQ8 = (useDitQ8 == JNI_TRUE);
    handle->useTextEncoder4B = (useTextEncoder4B == JNI_TRUE);
    if (handle->requestedBackendCode == kBackendHtpStreaming && !handle->useDitQ8) {
        int htpArch = 0;
        std::string htpReason;
        if (qi21::HtpQi21Engine::probeAvailable(&htpArch, &htpReason)) {
            handle->useHtp = true;
            handle->useVulkan = false;
            handle->effectiveBackendLabel = "QI21_HTP_STREAMING";
            return;
        }
    }
    handle->useHtp = false;
    handle->useVulkan = (useVulkan == JNI_TRUE);
    if (handle->streamingRequested) {
        handle->effectiveBackendLabel = handle->useVulkan ? "QI21_VULKAN_STREAMING" : "QI21_OPENCL_STREAMING";
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeSetTeCacheDir(JNIEnv* env, jclass, jlong ptr, jstring dir) {
    auto handle = reinterpret_cast<Handle*>(ptr);
    if (!handle) return;
    try {
        const std::string value = toString(env, dir);
        std::lock_guard<std::mutex> lock(handle->mutex);
        handle->teCacheDir = value;
    } catch (...) {
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeSetQnnRuntimePath(JNIEnv* env, jclass, jstring path) {
    g_lastBoundaryError.clear();
    try {
        const std::string value = toString(env, path);
        std::string error;
        if (!preloadQnnRuntime(value, error)) {
            setBoundedError(g_lastBoundaryError, error.c_str());
            return JNI_FALSE;
        }
        return JNI_TRUE;
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
        return JNI_FALSE;
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown exception while preloading QNN runtime");
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeBenchmarkGemm(JNIEnv* env, jclass) {
    g_lastBoundaryError.clear();
    try {
        auto r = qi21::runGemmMicroBenchmark();
        std::ostringstream json;
        json << "{"
             << "\"openclOk\":" << (r.opencl_ok ? "true" : "false") << ","
             << "\"vulkanOk\":" << (r.vulkan_ok ? "true" : "false") << ","
             << "\"openclDevice\":\"" << jsonEscape(r.opencl_device) << "\","
             << "\"vulkanDevice\":\"" << jsonEscape(r.vulkan_device) << "\","
             << "\"openclMs\":" << r.opencl_ms << ","
             << "\"openclGflops\":" << r.opencl_gflops << ","
             << "\"vulkanMs\":" << r.vulkan_ms << ","
             << "\"vulkanGflops\":" << r.vulkan_gflops << ","
             << "\"cosineSim\":" << r.cosine_sim << ","
             << "\"summary\":\"" << jsonEscape(r.summary) << "\""
             << "}";
        return env->NewStringUTF(json.str().c_str());
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
        return env->NewStringUTF("{\"openclOk\":false,\"vulkanOk\":false,\"error\":\"benchmark_failed\"}");
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown exception during GEMM micro-benchmark");
        return env->NewStringUTF("{\"openclOk\":false,\"vulkanOk\":false,\"error\":\"benchmark_failed\"}");
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeGenerate(JNIEnv* env, jclass, jlong ptr, jstring prompt,
                                                        jstring inputImage, jstring outputPng, jint steps, jint seed,
                                                        jint width, jint height, jobject listener) {
    auto handle = reinterpret_cast<Handle*>(ptr);
    if (!handle) {
        setBoundedError(g_lastBoundaryError, "Qwen-Image-2.1 runtime handle is null");
        return QwenImage21Diffusion::kRuntimeError;
    }
    g_lastBoundaryError.clear();
    try {
        std::lock_guard<std::mutex> lock(handle->mutex);
        try {
            return executeGenerate(env, handle, toString(env, prompt), toString(env, inputImage),
                                   toString(env, outputPng), steps, seed, width, height,
                                   handle->streamingRequested ? 1 : 0, true, 4, listener);
        } catch (const std::bad_alloc&) {
            setHandleError(*handle, QwenImage21Diffusion::kOutOfMemory,
                           "Out of memory during Qwen-Image-2.1 generation");
        } catch (const std::exception& e) {
            setHandleError(*handle, QwenImage21Diffusion::kRuntimeError, e.what());
        } catch (...) {
            setHandleError(*handle, QwenImage21Diffusion::kRuntimeError,
                           "Unknown native exception during Qwen-Image-2.1 generation");
        }
        return handle->errorCode;
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
        return QwenImage21Diffusion::kRuntimeError;
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown native exception at Qwen-Image-2.1 JNI boundary");
        return QwenImage21Diffusion::kRuntimeError;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeGenerateV2(JNIEnv* env, jclass, jlong ptr, jstring prompt,
                                                          jstring inputImages, jstring outputPng, jint steps,
                                                          jint seed, jint width, jint height, jint modeCode,
                                                          jboolean tinyVae, jint threads, jobject listener) {
    auto handle = reinterpret_cast<Handle*>(ptr);
    if (!handle) {
        setBoundedError(g_lastBoundaryError, "Qwen-Image-2.1 runtime handle is null");
        return QwenImage21Diffusion::kRuntimeError;
    }
    g_lastBoundaryError.clear();
    try {
        std::lock_guard<std::mutex> lock(handle->mutex);
        try {
            return executeGenerate(env, handle, toString(env, prompt), toString(env, inputImages),
                                   toString(env, outputPng), steps, seed, width, height,
                                   modeCode, tinyVae == JNI_TRUE, std::max(1, static_cast<int>(threads)), listener);
        } catch (const std::bad_alloc&) {
            setHandleError(*handle, QwenImage21Diffusion::kOutOfMemory,
                           "Out of memory during Qwen-Image-2.1 generation");
        } catch (const std::exception& e) {
            setHandleError(*handle, QwenImage21Diffusion::kRuntimeError, e.what());
        } catch (...) {
            setHandleError(*handle, QwenImage21Diffusion::kRuntimeError,
                           "Unknown native exception during Qwen-Image-2.1 generation");
        }
        return handle->errorCode;
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
        return QwenImage21Diffusion::kRuntimeError;
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown native exception at Qwen-Image-2.1 JNI boundary");
        return QwenImage21Diffusion::kRuntimeError;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeLastError(JNIEnv* env, jclass, jlong ptr) {
    auto handle = reinterpret_cast<Handle*>(ptr);
    const char* error = !g_lastBoundaryError.empty()
                            ? g_lastBoundaryError.c_str()
                            : (handle ? handle->error.c_str() : "");
    return env->NewStringUTF(error ? error : "");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_scsonic_qwenimage21_QwenImage21_nativeExecutionAudit(JNIEnv* env, jclass, jlong ptr) {
    auto handle = reinterpret_cast<Handle*>(ptr);
    if (!handle) {
        return env->NewStringUTF("{\"nativeRunCompleted\":false,\"backendExecutionConfirmedByNative\":false,\"error\":\"null_handle\"}");
    }
    try {
        std::lock_guard<std::mutex> lock(handle->mutex);
        const std::string audit = executionAuditJson(*handle);
        return env->NewStringUTF(audit.c_str());
    } catch (...) {
        return env->NewStringUTF("{\"nativeRunCompleted\":false,\"backendExecutionConfirmedByNative\":false,\"error\":\"audit_failed\"}");
    }
}

extern "C" JNIEXPORT jint JNICALL Java_com_scsonic_qwenimage21_QwenImage21_nativeAvailableMemoryMB(JNIEnv*, jclass) {
    g_lastBoundaryError.clear();
    try {
        return QwenImage21Diffusion::availableMemoryMB();
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown native exception while reading available memory");
    }
    return -1;
}

extern "C" JNIEXPORT void JNICALL Java_com_scsonic_qwenimage21_QwenImage21_nativeRelease(JNIEnv*, jclass, jlong ptr) {
    auto handle = reinterpret_cast<Handle*>(ptr);
    if (!handle) return;
    g_lastBoundaryError.clear();
    try {
        {
            std::lock_guard<std::mutex> lock(handle->mutex);
            handle->model.reset();
        }
        delete handle;
    } catch (const std::exception& e) {
        setBoundedError(g_lastBoundaryError, e.what());
    } catch (...) {
        setBoundedError(g_lastBoundaryError, "Unknown native exception while releasing runtime");
    }
}
