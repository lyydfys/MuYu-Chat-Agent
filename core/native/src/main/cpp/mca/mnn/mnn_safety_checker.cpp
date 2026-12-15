// mca/mnn/mnn_safety_checker.cpp -- JNI evaluation entry for the optional Apache-2.0 OpenNSFW2
// MNN model (`NativeMnnDiffusionBridge.evaluateNsfwSafetyMnn`). Keeps image bytes unchanged unless
// the user explicitly enables the safety filter and installs the optional .mnn weights.

#include "mca/mnn/mnn_diffusion_jni_prelude.hpp"

#if MCA_WITH_MNN_LLM
#include <MNN/Interpreter.hpp>
#include <MNN/Tensor.hpp>
#endif

namespace {

constexpr int kOpenNsfwInputSide = 224;
constexpr int kOpenNsfwChannels = 3;
constexpr int kOpenNsfwElements = kOpenNsfwInputSide * kOpenNsfwInputSide * kOpenNsfwChannels;

std::string evaluate_nsfw_safety_impl(
        const std::string& model_path,
        const std::vector<float>& nhwc_bgr224) {
#if MCA_WITH_MNN_LLM
    if (model_path.empty()) {
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 model path is blank."}
        }).dump();
    }
    if (static_cast<int>(nhwc_bgr224.size()) != kOpenNsfwElements) {
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 input tensor length must be 224*224*3."}
        }).dump();
    }
    if (!nonempty_regular_file_exists(model_path)) {
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 MNN model file is missing or unreadable."}
        }).dump();
    }

    std::unique_ptr<MNN::Interpreter> interpreter(
            MNN::Interpreter::createFromFile(model_path.c_str()));
    if (!interpreter) {
        return json({
            {"ok", false},
            {"available", true},
            {"error", "Failed to load OpenNSFW2 MNN interpreter."}
        }).dump();
    }

    MNN::ScheduleConfig config;
    MNN::BackendConfig backendConfig;
    config.type = MNN_FORWARD_CPU;
    config.numThread = 2;
    backendConfig.precision = MNN::BackendConfig::Precision_Normal;
    backendConfig.memory = MNN::BackendConfig::Memory_Normal;
    config.backendConfig = &backendConfig;

    auto* session = interpreter->createSession(config);
    if (session == nullptr) {
        return json({
            {"ok", false},
            {"available", true},
            {"error", "Failed to create OpenNSFW2 MNN session."}
        }).dump();
    }

    auto release_guard = [&]() {
        if (session != nullptr) {
            interpreter->releaseSession(session);
            session = nullptr;
        }
    };

    auto* input = interpreter->getSessionInput(session, nullptr);
    if (input == nullptr) {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 model has no input tensor."}
        }).dump();
    }

    const auto dim_type = input->getDimensionType();
    const bool is_nchw = (dim_type == MNN::Tensor::CAFFE || dim_type == MNN::Tensor::CAFFE_C4);
    const std::vector<int> target_shape = is_nchw
            ? std::vector<int>{1, kOpenNsfwChannels, kOpenNsfwInputSide, kOpenNsfwInputSide}
            : std::vector<int>{1, kOpenNsfwInputSide, kOpenNsfwInputSide, kOpenNsfwChannels};

    interpreter->resizeTensor(input, target_shape);
    interpreter->resizeSession(session);
    input = interpreter->getSessionInput(session, nullptr);
    if (input == nullptr) {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 input tensor lost after resize."}
        }).dump();
    }

    const auto host_dim = is_nchw ? MNN::Tensor::CAFFE : MNN::Tensor::TENSORFLOW;
    std::unique_ptr<MNN::Tensor> host_input(
            MNN::Tensor::create(
                    target_shape,
                    halide_type_of<float>(),
                    nullptr,
                    host_dim));
    if (!host_input || host_input->host<float>() == nullptr) {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "Unable to allocate OpenNSFW2 host input tensor."}
        }).dump();
    }

    float* dst = host_input->host<float>();
    if (is_nchw) {
        constexpr int kPlane = kOpenNsfwInputSide * kOpenNsfwInputSide;
        for (int hw = 0; hw < kPlane; ++hw) {
            const int src_base = hw * kOpenNsfwChannels;
            dst[0 * kPlane + hw] = nhwc_bgr224[src_base + 0];
            dst[1 * kPlane + hw] = nhwc_bgr224[src_base + 1];
            dst[2 * kPlane + hw] = nhwc_bgr224[src_base + 2];
        }
    } else {
        std::memcpy(dst, nhwc_bgr224.data(), kOpenNsfwElements * sizeof(float));
    }

    if (!input->copyFromHostTensor(host_input.get())) {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 copyFromHostTensor failed."}
        }).dump();
    }

    const auto code = interpreter->runSession(session);
    if (code != MNN::NO_ERROR) {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 runSession failed with code " + std::to_string(static_cast<int>(code))}
        }).dump();
    }

    auto* output = interpreter->getSessionOutput(session, nullptr);
    if (output == nullptr) {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 model has no output tensor."}
        }).dump();
    }

    const auto out_dim = (output->getDimensionType() == MNN::Tensor::TENSORFLOW)
            ? MNN::Tensor::TENSORFLOW
            : MNN::Tensor::CAFFE;
    std::unique_ptr<MNN::Tensor> host_output(
            new MNN::Tensor(output, out_dim));
    if (!output->copyToHostTensor(host_output.get()) || host_output->host<float>() == nullptr) {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 copyToHostTensor failed."}
        }).dump();
    }

    const int out_count = host_output->elementSize();
    const float* out_ptr = host_output->host<float>();
    double sfw_score = 1.0;
    double nsfw_score = 0.0;
    if (out_count >= 2) {
        const double v0 = static_cast<double>(out_ptr[0]);
        const double v1 = static_cast<double>(out_ptr[1]);
        if (v0 >= 0.0 && v1 >= 0.0 && std::abs((v0 + v1) - 1.0) <= 0.02) {
            sfw_score = v0;
            nsfw_score = v1;
        } else {
            const double m = std::max(v0, v1);
            const double e0 = std::exp(v0 - m);
            const double e1 = std::exp(v1 - m);
            const double sum = e0 + e1;
            sfw_score = (sum > 0.0) ? (e0 / sum) : 0.5;
            nsfw_score = (sum > 0.0) ? (e1 / sum) : 0.5;
        }
    } else if (out_count == 1) {
        const double v = static_cast<double>(out_ptr[0]);
        nsfw_score = (v >= 0.0 && v <= 1.0) ? v : (1.0 / (1.0 + std::exp(-v)));
        sfw_score = 1.0 - nsfw_score;
    } else {
        release_guard();
        return json({
            {"ok", false},
            {"available", true},
            {"error", "OpenNSFW2 output tensor is empty."}
        }).dump();
    }

    release_guard();
    return json({
        {"ok", true},
        {"available", true},
        {"sfwScore", sfw_score},
        {"nsfwScore", nsfw_score}
    }).dump();
#else
    (void) model_path;
    (void) nhwc_bgr224;
    return json({
        {"ok", false},
        {"available", false},
        {"error", "MNN runtime is not linked in this build."}
    }).dump();
#endif
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_muyuchat_core_nativebridge_NativeMnnDiffusionBridge_evaluateNsfwSafetyMnn(
        JNIEnv* env,
        jobject,
        jstring modelPath,
        jfloatArray inputNhwcBgr224) {
    if (inputNhwcBgr224 == nullptr) {
        return utf8_to_jstring(env, json({
            {"ok", false},
            {"available", false},
            {"error", "OpenNSFW2 input array must not be null."}
        }).dump());
    }
    const auto path = normalize_mnn_model_path(jstring_to_std(env, modelPath));
    const jsize len = env->GetArrayLength(inputNhwcBgr224);
    std::vector<float> values(static_cast<size_t>(std::max<jsize>(0, len)));
    if (len > 0) {
        env->GetFloatArrayRegion(inputNhwcBgr224, 0, len, values.data());
    }
    return utf8_to_jstring(env, evaluate_nsfw_safety_impl(path, values));
}
