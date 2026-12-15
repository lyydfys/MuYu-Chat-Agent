#include "diffusion_scheduler.hpp"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <random>
#include <utility>

namespace mca::diffusion {
namespace {

bool fail_ext(std::string* error, const char* message) {
    if (error != nullptr) *error = message;
    return false;
}

bool finite_tensor_ext(const SchedulerTensor& tensor) {
    return std::all_of(tensor.begin(), tensor.end(), [](float value) {
        return std::isfinite(value);
    });
}

SchedulerTensor resolve_step_noise(
        size_t count,
        size_t schedule_index,
        const SchedulerStepOptions& options,
        std::string* error) {
    if (options.variance_noise != nullptr) {
        if (options.variance_noise->size() != count || !finite_tensor_ext(*options.variance_noise)) {
            fail_ext(error, "Scheduler variance_noise must be finite and match sample size.");
            return {};
        }
        return *options.variance_noise;
    }
    // Deterministic step-derived normal generator so ancestral / LCM / RF steps
    // remain reproducible for identical seed + step without relying on global RNG state.
    const uint64_t mixed = (options.seed * 6364136223846793005ULL + 1442695040888963407ULL) ^
            (static_cast<uint64_t>(schedule_index + 1U) * 0x9e3779b97f4a7c15ULL);
    std::mt19937_64 rng(mixed);
    std::normal_distribution<float> dist(0.0f, 1.0f);
    SchedulerTensor generated(count);
    for (size_t i = 0; i < count; ++i) {
        generated[i] = dist(rng);
    }
    return generated;
}

double sigma_to_continuous_timestep(
        double sigma,
        const std::vector<double>& log_sigmas) {
    if (log_sigmas.empty()) return 0.0;
    const double log_sigma = std::log(std::max(sigma, 1e-10));
    if (log_sigma <= log_sigmas.front()) return 0.0;
    if (log_sigma >= log_sigmas.back()) return static_cast<double>(log_sigmas.size() - 1U);
    auto upper = std::upper_bound(log_sigmas.begin(), log_sigmas.end(), log_sigma);
    const size_t high = static_cast<size_t>(upper - log_sigmas.begin());
    const size_t low = high > 0U ? high - 1U : 0U;
    const double denom = log_sigmas[high] - log_sigmas[low];
    const double frac = denom > 1e-12 ? (log_sigma - log_sigmas[low]) / denom : 0.0;
    return static_cast<double>(low) + std::clamp(frac, 0.0, 1.0);
}

double time_snr_shift(double shift, double t) {
    if (shift == 1.0) return t;
    return shift * t / (1.0 + (shift - 1.0) * t);
}

}  // namespace

bool DiffusionScheduler::apply_karras_sigmas_if_enabled(
        int num_inference_steps,
        const std::vector<float>& training_sigmas,
        std::string* error) {
    if (!config_.use_karras_sigmas) return true;
    if (num_inference_steps <= 0 || training_sigmas.size() < 2U) {
        return fail_ext(error, "Karras sigma ramp requires a valid training sigma schedule.");
    }
    constexpr double kRho = 7.0;
    const double sigma_min = std::max(static_cast<double>(training_sigmas.front()), 1e-6);
    const double sigma_max = std::max(static_cast<double>(training_sigmas.back()), sigma_min);
    const double min_inv_rho = std::pow(sigma_min, 1.0 / kRho);
    const double max_inv_rho = std::pow(sigma_max, 1.0 / kRho);

    std::vector<double> log_training_sigmas(training_sigmas.size());
    for (size_t i = 0; i < training_sigmas.size(); ++i) {
        log_training_sigmas[i] = std::log(std::max(static_cast<double>(training_sigmas[i]), 1e-10));
    }

    sigmas_.clear();
    timesteps_.clear();
    sigmas_.reserve(static_cast<size_t>(num_inference_steps) + 1U);
    timesteps_.reserve(static_cast<size_t>(num_inference_steps));
    for (int i = 0; i < num_inference_steps; ++i) {
        const double ramp = num_inference_steps == 1
                ? 0.0
                : static_cast<double>(i) / static_cast<double>(num_inference_steps - 1);
        const double sigma = std::pow(
                max_inv_rho + ramp * (min_inv_rho - max_inv_rho),
                kRho);
        sigmas_.push_back(sigma);
        timesteps_.push_back(sigma_to_continuous_timestep(sigma, log_training_sigmas));
    }
    const double final_sigma = config_.final_sigma_type == FinalSigmaType::SigmaMin
            ? sigma_min
            : 0.0;
    sigmas_.push_back(final_sigma);
    return true;
}

bool DiffusionScheduler::build_euler_ancestral_schedule(
        int num_inference_steps,
        std::string* error) {
    return build_euler_schedule(num_inference_steps, error);
}

bool DiffusionScheduler::build_lcm_schedule(
        int num_inference_steps,
        std::string* error) {
    const int origin_steps = std::clamp(config_.lcm_origin_steps, 1, config_.num_train_timesteps);
    const int c = config_.num_train_timesteps / origin_steps;
    std::vector<int64_t> lcm_origin_timesteps;
    lcm_origin_timesteps.reserve(static_cast<size_t>(origin_steps));
    for (int i = 1; i <= origin_steps; ++i) {
        const int64_t t = static_cast<int64_t>(i * c) - 1;
        lcm_origin_timesteps.push_back(std::clamp<int64_t>(t, 0, config_.num_train_timesteps - 1));
    }
    const int skipping_step = std::max(1, origin_steps / num_inference_steps);
    timesteps_.clear();
    timesteps_.reserve(static_cast<size_t>(num_inference_steps));
    for (int i = 0; i < num_inference_steps; ++i) {
        const int reverse_idx = origin_steps - 1 - i * skipping_step;
        const int clamped = std::clamp(reverse_idx, 0, origin_steps - 1);
        timesteps_.push_back(static_cast<double>(lcm_origin_timesteps[static_cast<size_t>(clamped)]));
    }
    if (timesteps_.empty()) {
        return fail_ext(error, "LCM scheduler produced an empty timetable.");
    }
    init_noise_sigma_ = 1.0;
    return true;
}

bool DiffusionScheduler::build_flow_match_schedule(
        int num_inference_steps,
        std::string* error) {
    const double shift = config_.flow_shift > 0.0f ? static_cast<double>(config_.flow_shift) : 3.0;
    const double sigma_min = time_snr_shift(shift, 1.0 / static_cast<double>(config_.num_train_timesteps));
    const double sigma_max = time_snr_shift(shift, 1.0);
    if (!std::isfinite(sigma_min) || !std::isfinite(sigma_max) || sigma_max <= 0.0) {
        return fail_ext(error, "FlowMatch scheduler shift produced invalid sigma bounds.");
    }

    sigmas_.clear();
    timesteps_.clear();
    sigmas_.reserve(static_cast<size_t>(num_inference_steps) + 1U);
    timesteps_.reserve(static_cast<size_t>(num_inference_steps));
    for (int i = 0; i < num_inference_steps; ++i) {
        const double t = num_inference_steps == 1
                ? sigma_max
                : sigma_max + (sigma_min - sigma_max) *
                        static_cast<double>(i) / static_cast<double>(num_inference_steps - 1);
        const double shifted = time_snr_shift(shift, t);
        sigmas_.push_back(shifted);
        timesteps_.push_back(shifted);
    }
    sigmas_.push_back(0.0);
    init_noise_sigma_ = 1.0;
    return true;
}

bool DiffusionScheduler::step_euler_ancestral(
        const SchedulerTensor& model_output,
        size_t schedule_index,
        const SchedulerTensor& sample,
        SchedulerStepResult* result,
        std::string* error,
        const SchedulerStepOptions& options) {
    const double sigma_from = sigmas_[schedule_index];
    const double sigma_to = sigmas_[schedule_index + 1];
    if (!(sigma_from > 0.0) || sigma_to < 0.0 ||
        !std::isfinite(sigma_from) || !std::isfinite(sigma_to)) {
        return fail_ext(error, "Euler Ancestral scheduler encountered an invalid sigma.");
    }

    SchedulerTensor predicted(sample.size());
    for (size_t i = 0; i < sample.size(); ++i) {
        if (config_.prediction_type == PredictionType::Epsilon) {
            predicted[i] = static_cast<float>(sample[i] - sigma_from * model_output[i]);
        } else if (config_.prediction_type == PredictionType::VPrediction) {
            const double normalizer = std::sqrt(sigma_from * sigma_from + 1.0);
            predicted[i] = static_cast<float>(
                    model_output[i] * (-sigma_from / normalizer) +
                    sample[i] / (sigma_from * sigma_from + 1.0));
        } else {
            predicted[i] = model_output[i];
        }
    }

    const double effective_eta = options.eta > 0.0f
            ? static_cast<double>(options.eta)
            : static_cast<double>(config_.ancestral_eta);
    const double sigma_up_raw = sigma_to > 0.0
            ? std::sqrt(std::max(
                      0.0,
                      (sigma_to * sigma_to * (sigma_from * sigma_from - sigma_to * sigma_to)) /
                              (sigma_from * sigma_from)))
            : 0.0;
    const double sigma_up = std::min(sigma_to, effective_eta * sigma_up_raw);
    const double sigma_down = std::sqrt(std::max(0.0, sigma_to * sigma_to - sigma_up * sigma_up));
    const double dt = sigma_down - sigma_from;

    SchedulerTensor noise;
    if (sigma_up > 0.0) {
        noise = resolve_step_noise(sample.size(), schedule_index, options, error);
        if (noise.empty()) return false;
    }

    SchedulerTensor previous(sample.size());
    for (size_t i = 0; i < sample.size(); ++i) {
        const double derivative = (sample[i] - predicted[i]) / sigma_from;
        double value = sample[i] + derivative * dt;
        if (sigma_up > 0.0) {
            value += noise[i] * sigma_up;
        }
        previous[i] = static_cast<float>(value);
    }
    if (!finite_tensor_ext(previous) || !finite_tensor_ext(predicted)) {
        return fail_ext(error, "Euler Ancestral scheduler produced a non-finite sample.");
    }

    result->previous_sample = std::move(previous);
    result->predicted_original_sample = std::move(predicted);
    result->timestep = timesteps_[schedule_index];
    result->previous_timestep = schedule_index + 1U < timesteps_.size()
            ? timesteps_[schedule_index + 1U]
            : -1.0;
    result->used_saved_sample = false;
    ++counter_;
    return true;
}

bool DiffusionScheduler::step_lcm(
        const SchedulerTensor& model_output,
        size_t schedule_index,
        const SchedulerTensor& sample,
        SchedulerStepResult* result,
        std::string* error,
        const SchedulerStepOptions& options) {
    const int64_t timestep = static_cast<int64_t>(std::llround(timesteps_[schedule_index]));
    if (timestep < 0 || timestep >= static_cast<int64_t>(alphas_cumprod_.size())) {
        return fail_ext(error, "LCM timestep is outside the training schedule.");
    }
    const bool final_step = schedule_index + 1U >= timesteps_.size();
    const int64_t prev_timestep = final_step
            ? -1
            : static_cast<int64_t>(std::llround(timesteps_[schedule_index + 1U]));
    const double alpha_prod_t = alphas_cumprod_[static_cast<size_t>(timestep)];
    const double alpha_prod_t_prev = prev_timestep >= 0
            ? alphas_cumprod_[static_cast<size_t>(prev_timestep)]
            : final_alpha_cumprod_;
    const double beta_prod_t = 1.0 - alpha_prod_t;
    const double beta_prod_t_prev = 1.0 - alpha_prod_t_prev;
    if (!(alpha_prod_t > 0.0) || !(alpha_prod_t_prev > 0.0) || beta_prod_t < 0.0 || beta_prod_t_prev < 0.0) {
        return fail_ext(error, "LCM scheduler encountered invalid alpha coefficients.");
    }

    // Boundary scaling for consistency distillation (timestep_scaling = 10.0, sigma_data = 0.5).
    constexpr double kTimestepScaling = 10.0;
    constexpr double kSigmaData = 0.5;
    const double scaled_t = static_cast<double>(timestep) * kTimestepScaling;
    const double c_skip = (kSigmaData * kSigmaData) / (scaled_t * scaled_t + kSigmaData * kSigmaData);
    const double c_out = scaled_t / std::sqrt(scaled_t * scaled_t + kSigmaData * kSigmaData);

    const double sqrt_alpha_t = std::sqrt(alpha_prod_t);
    const double sqrt_beta_t = std::sqrt(beta_prod_t);
    SchedulerTensor denoised(sample.size());
    for (size_t i = 0; i < sample.size(); ++i) {
        double x0 = 0.0;
        if (config_.prediction_type == PredictionType::Epsilon) {
            x0 = (sample[i] - sqrt_beta_t * model_output[i]) / sqrt_alpha_t;
        } else if (config_.prediction_type == PredictionType::VPrediction) {
            x0 = sqrt_alpha_t * sample[i] - sqrt_beta_t * model_output[i];
        } else {
            x0 = model_output[i];
        }
        denoised[i] = static_cast<float>(c_out * x0 + c_skip * sample[i]);
    }

    SchedulerTensor previous(sample.size());
    if (final_step) {
        previous = denoised;
    } else {
        const SchedulerTensor noise = resolve_step_noise(sample.size(), schedule_index, options, error);
        if (noise.empty()) return false;
        const double sqrt_alpha_prev = std::sqrt(alpha_prod_t_prev);
        const double sqrt_beta_prev = std::sqrt(beta_prod_t_prev);
        for (size_t i = 0; i < sample.size(); ++i) {
            previous[i] = static_cast<float>(sqrt_alpha_prev * denoised[i] + sqrt_beta_prev * noise[i]);
        }
    }
    if (!finite_tensor_ext(previous) || !finite_tensor_ext(denoised)) {
        return fail_ext(error, "LCM scheduler produced a non-finite sample.");
    }

    result->previous_sample = std::move(previous);
    result->predicted_original_sample = std::move(denoised);
    result->timestep = static_cast<double>(timestep);
    result->previous_timestep = static_cast<double>(prev_timestep);
    result->used_saved_sample = false;
    ++counter_;
    return true;
}

bool DiffusionScheduler::step_flow_match(
        const SchedulerTensor& model_output,
        size_t schedule_index,
        const SchedulerTensor& sample,
        SchedulerStepResult* result,
        std::string* error,
        const SchedulerStepOptions& options) {
    const double sigma_i = sigmas_[schedule_index];
    const double sigma_next = sigmas_[schedule_index + 1U];
    if (!(sigma_i > 0.0) || sigma_next < 0.0 ||
        !std::isfinite(sigma_i) || !std::isfinite(sigma_next)) {
        return fail_ext(error, "FlowMatch scheduler encountered an invalid sigma.");
    }

    SchedulerTensor denoised(sample.size());
    for (size_t i = 0; i < sample.size(); ++i) {
        denoised[i] = static_cast<float>(sample[i] - model_output[i] * sigma_i);
    }

    SchedulerTensor previous(sample.size());
    if (sigma_next <= 0.0) {
        previous = denoised;
    } else {
        const double eta = options.eta > 0.0f
                ? static_cast<double>(options.eta)
                : static_cast<double>(config_.ancestral_eta);
        const double downstep_ratio = 1.0 + (sigma_next / sigma_i - 1.0) * eta;
        const double sigma_down = sigma_next * downstep_ratio;
        const double alpha_next = 1.0 - sigma_next;
        const double alpha_down = 1.0 - sigma_down;
        const double sigma_down_over_i = sigma_down / sigma_i;
        const double renoise = (eta > 0.0 && alpha_down > 1e-8)
                ? std::sqrt(std::max(
                          0.0,
                          sigma_next * sigma_next -
                                  sigma_down * sigma_down * alpha_next * alpha_next /
                                          (alpha_down * alpha_down)))
                : 0.0;
        SchedulerTensor noise;
        if (eta > 0.0 && renoise > 0.0) {
            noise = resolve_step_noise(sample.size(), schedule_index, options, error);
            if (noise.empty()) return false;
        }
        const double alpha_scale = (eta > 0.0 && alpha_down > 1e-8) ? (alpha_next / alpha_down) : 1.0;
        for (size_t i = 0; i < sample.size(); ++i) {
            double value = sigma_down_over_i * sample[i] + (1.0 - sigma_down_over_i) * denoised[i];
            if (eta > 0.0 && renoise > 0.0) {
                value = alpha_scale * value + noise[i] * renoise;
            }
            previous[i] = static_cast<float>(value);
        }
    }
    if (!finite_tensor_ext(previous) || !finite_tensor_ext(denoised)) {
        return fail_ext(error, "FlowMatch scheduler produced a non-finite sample.");
    }

    result->previous_sample = std::move(previous);
    result->predicted_original_sample = std::move(denoised);
    result->timestep = timesteps_[schedule_index];
    result->previous_timestep = schedule_index + 1U < timesteps_.size()
            ? timesteps_[schedule_index + 1U]
            : 0.0;
    result->used_saved_sample = false;
    ++counter_;
    return true;
}

bool DiffusionScheduler::step_dpmpp_2m_sde(
        const SchedulerTensor& model_output,
        size_t schedule_index,
        const SchedulerTensor& sample,
        SchedulerStepResult* result,
        std::string* error,
        const SchedulerStepOptions& options) {
    SchedulerTensor noise;
    const double sigma_next = sigmas_[schedule_index + 1U];
    if (sigma_next > 0.0 || options.variance_noise != nullptr) {
        noise = resolve_step_noise(sample.size(), schedule_index, options, error);
        if (noise.empty()) return false;
    }
    return step_dpmpp_2m_core(
            model_output,
            schedule_index,
            sample,
            true,
            noise.empty() ? nullptr : &noise,
            result,
            error);
}

}  // namespace mca::diffusion
