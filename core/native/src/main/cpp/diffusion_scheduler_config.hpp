#ifndef MCA_DIFFUSION_SCHEDULER_CONFIG_HPP
#define MCA_DIFFUSION_SCHEDULER_CONFIG_HPP

#include <string_view>
#include <vector>

namespace mca::diffusion {

enum class SchedulerAlgorithm {
    EulerDiscrete,
    EulerAncestral,
    Ddim,
    Pndm,
    Dpmpp2m,
    Dpmpp2mSde,
    Lcm,
    FlowMatchEuler,
};

enum class PredictionType {
    Epsilon,
    VPrediction,
    Sample,
};

enum class BetaSchedule {
    Linear,
    ScaledLinear,
    SquaredCosineCapV2,
    Trained,
};

enum class TimestepSpacing {
    Linspace,
    Leading,
    Trailing,
};

enum class FinalSigmaType {
    Zero,
    SigmaMin,
};

struct DiffusionSchedulerConfig {
    SchedulerAlgorithm algorithm = SchedulerAlgorithm::Pndm;
    PredictionType prediction_type = PredictionType::Epsilon;
    BetaSchedule beta_schedule = BetaSchedule::ScaledLinear;
    TimestepSpacing timestep_spacing = TimestepSpacing::Leading;
    FinalSigmaType final_sigma_type = FinalSigmaType::Zero;

    int num_train_timesteps = 1000;
    float beta_start = 0.00085f;
    float beta_end = 0.012f;
    std::vector<float> trained_betas;

    int steps_offset = 1;
    bool set_alpha_to_one = false;
    bool skip_prk_steps = true;

    bool clip_sample = false;
    float clip_sample_range = 1.0f;
    bool thresholding = false;
    bool lower_order_final = true;
    bool use_karras_sigmas = false;
    float flow_shift = 3.0f;
    float ancestral_eta = 1.0f;
    int lcm_origin_steps = 50;

    static DiffusionSchedulerConfig stable_diffusion_pndm() {
        return DiffusionSchedulerConfig{};
    }

    static DiffusionSchedulerConfig stable_diffusion_euler() {
        DiffusionSchedulerConfig config;
        config.algorithm = SchedulerAlgorithm::EulerDiscrete;
        config.timestep_spacing = TimestepSpacing::Linspace;
        config.steps_offset = 0;
        return config;
    }

    static DiffusionSchedulerConfig stable_diffusion_ddim_v_prediction() {
        DiffusionSchedulerConfig config;
        config.algorithm = SchedulerAlgorithm::Ddim;
        config.prediction_type = PredictionType::VPrediction;
        config.timestep_spacing = TimestepSpacing::Leading;
        config.steps_offset = 1;
        config.set_alpha_to_one = false;
        config.clip_sample = false;
        return config;
    }

    static DiffusionSchedulerConfig stable_diffusion_dpmpp_2m() {
        DiffusionSchedulerConfig config;
        config.algorithm = SchedulerAlgorithm::Dpmpp2m;
        config.prediction_type = PredictionType::Epsilon;
        config.timestep_spacing = TimestepSpacing::Linspace;
        config.steps_offset = 0;
        config.final_sigma_type = FinalSigmaType::Zero;
        config.clip_sample = false;
        config.lower_order_final = true;
        return config;
    }

    static DiffusionSchedulerConfig stable_diffusion_dpmpp_2m_sde(bool karras = false) {
        DiffusionSchedulerConfig config = stable_diffusion_dpmpp_2m();
        config.algorithm = SchedulerAlgorithm::Dpmpp2mSde;
        config.use_karras_sigmas = karras;
        return config;
    }

    static DiffusionSchedulerConfig stable_diffusion_euler_ancestral(bool karras = false) {
        DiffusionSchedulerConfig config = stable_diffusion_euler();
        config.algorithm = SchedulerAlgorithm::EulerAncestral;
        config.use_karras_sigmas = karras;
        config.ancestral_eta = 1.0f;
        return config;
    }

    static DiffusionSchedulerConfig stable_diffusion_lcm() {
        DiffusionSchedulerConfig config;
        config.algorithm = SchedulerAlgorithm::Lcm;
        config.prediction_type = PredictionType::Epsilon;
        config.timestep_spacing = TimestepSpacing::Leading;
        config.steps_offset = 1;
        config.set_alpha_to_one = true;
        config.lcm_origin_steps = 50;
        return config;
    }

    static DiffusionSchedulerConfig anima_flow_match(float shift = 3.0f, float eta = 1.0f) {
        DiffusionSchedulerConfig config;
        config.algorithm = SchedulerAlgorithm::FlowMatchEuler;
        config.prediction_type = PredictionType::Sample;
        config.timestep_spacing = TimestepSpacing::Linspace;
        config.steps_offset = 0;
        config.flow_shift = shift;
        config.ancestral_eta = eta;
        return config;
    }
};

constexpr std::string_view scheduler_algorithm_name(SchedulerAlgorithm algorithm) {
    switch (algorithm) {
        case SchedulerAlgorithm::EulerDiscrete: return "euler_discrete";
        case SchedulerAlgorithm::EulerAncestral: return "euler_ancestral";
        case SchedulerAlgorithm::Ddim: return "ddim";
        case SchedulerAlgorithm::Pndm: return "pndm_plms";
        case SchedulerAlgorithm::Dpmpp2m: return "dpmpp_2m";
        case SchedulerAlgorithm::Dpmpp2mSde: return "dpmpp_2m_sde";
        case SchedulerAlgorithm::Lcm: return "lcm";
        case SchedulerAlgorithm::FlowMatchEuler: return "flow_match";
    }
    return "unknown";
}

constexpr std::string_view prediction_type_name(PredictionType type) {
    switch (type) {
        case PredictionType::Epsilon: return "epsilon";
        case PredictionType::VPrediction: return "v_prediction";
        case PredictionType::Sample: return "sample";
    }
    return "unknown";
}

constexpr std::string_view beta_schedule_name(BetaSchedule schedule) {
    switch (schedule) {
        case BetaSchedule::Linear: return "linear";
        case BetaSchedule::ScaledLinear: return "scaled_linear";
        case BetaSchedule::SquaredCosineCapV2: return "squaredcos_cap_v2";
        case BetaSchedule::Trained: return "trained";
    }
    return "unknown";
}

constexpr std::string_view timestep_spacing_name(TimestepSpacing spacing) {
    switch (spacing) {
        case TimestepSpacing::Linspace: return "linspace";
        case TimestepSpacing::Leading: return "leading";
        case TimestepSpacing::Trailing: return "trailing";
    }
    return "unknown";
}

}  // namespace mca::diffusion

#endif  // MCA_DIFFUSION_SCHEDULER_CONFIG_HPP
