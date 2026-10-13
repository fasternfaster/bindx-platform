#pragma once

#include <vector>
#include <cmath>
#include <algorithm>
#include <cstdint>

/**
 * DDIM scheduler aligned with HuggingFace Diffusers DDIMScheduler defaults for SD 1.5:
 * - beta_schedule = "scaled_linear" (sqrt-interpolated betas)
 * - num_train_timesteps = 1000
 * - timestep_spacing = "trailing"  (arange(1000, 0, -step_ratio) then -1)
 * - set_alpha_to_one = true        (final alpha_cumprod_t_prev = 1.0)
 * - clip_sample = false            (SD1.5 scheduler_config.json; true crushed high-CFG trajectories)
 * - eta = 0                       (deterministic DDIM)
 * - prediction_type = "epsilon"
 *
 * IMG-01.2.4: HF trailing spacing + set_alpha_to_one=true (final alpha=1.0).
 * clip_sample must stay false - SD1.5 scheduler_config and Qualcomm demos; clamping
 * pred_x0 to [-1,1] at CFG~7.5 over many steps collapses subject (15-step squirrel ok,
 * 50-step becomes unrelated scene). Color/contrast is a separate VAE-scale bug.
 */
enum class DdimTimestepSpacing {
    Trailing,
    Leading
};

enum class DdimPredictionType {
    Epsilon,
    VPrediction
};

struct DdimSchedulerConfig {
    DdimTimestepSpacing timestepSpacing = DdimTimestepSpacing::Trailing;
    DdimPredictionType predictionType = DdimPredictionType::Epsilon;
    int stepsOffset = 0;
    bool setAlphaToOne = true;
    float eta = 0.0f;
};

class DdimScheduler {
public:
    int numSteps;
    DdimSchedulerConfig config;
    std::vector<float> alphasCumprod;
    std::vector<int> timesteps;

    explicit DdimScheduler(int steps = 20, DdimSchedulerConfig schedulerConfig = {})
        : numSteps(std::max(1, steps)), config(schedulerConfig) {
        alphasCumprod.resize(1000);
        float betaStart = 0.00085f;
        float betaEnd = 0.012f;
        float sqrtBetaStart = std::sqrt(betaStart);
        float sqrtBetaEnd = std::sqrt(betaEnd);

        double prod = 1.0;
        for (int i = 0; i < 1000; ++i) {
            float t = static_cast<float>(i) / 999.0f;
            float beta = std::pow(sqrtBetaStart + t * (sqrtBetaEnd - sqrtBetaStart), 2.0f);
            float alpha = 1.0f - beta;
            prod *= alpha;
            alphasCumprod[i] = static_cast<float>(prod);
        }

        timesteps.resize(static_cast<size_t>(numSteps));
        if (config.timestepSpacing == DdimTimestepSpacing::Leading) {
            const int stepRatio = 1000 / numSteps;
            for (int i = 0; i < numSteps; ++i) {
                timesteps[static_cast<size_t>(i)] = std::clamp(
                    (numSteps - 1 - i) * stepRatio + config.stepsOffset, 0, 999);
            }
        } else {
            const float stepRatio = 1000.0f / static_cast<float>(numSteps);
            for (int i = 0; i < numSteps; ++i) {
                float raw = 1000.0f - static_cast<float>(i) * stepRatio;
                timesteps[static_cast<size_t>(i)] =
                    std::clamp(static_cast<int>(std::round(raw)) - 1 + config.stepsOffset, 0, 999);
            }
        }
    }

    void step(
        int stepIdx,
        const float* sample,
        const float* modelOutput,
        float* prevSample,
        size_t size,
        const float* noise = nullptr
    ) {
        int t = timesteps[static_cast<size_t>(stepIdx)];
        int prevT = (stepIdx + 1 < numSteps) ? timesteps[static_cast<size_t>(stepIdx + 1)] : 0;

        float alphaProdT = alphasCumprod[static_cast<size_t>(t)];
        float alphaProdTPrev = (stepIdx + 1 >= numSteps && config.setAlphaToOne) ? 1.0f
                                                         : alphasCumprod[static_cast<size_t>(prevT)];

        float sqrtAlphaT = std::sqrt(alphaProdT);
        float sqrtOneMinusAlphaT = std::sqrt(1.0f - alphaProdT);
        float sqrtAlphaTPrev = std::sqrt(alphaProdTPrev);

        // Diffusers formula (16): variance = ((1 - a_prev)/(1 - a)) * (1 - a / a_prev)
        float stdDevT = 0.0f;
        if (config.eta > 0.0f && stepIdx + 1 < numSteps && alphaProdTPrev > 0.0f) {
            float var = ((1.0f - alphaProdTPrev) / (1.0f - alphaProdT)) * (1.0f - (alphaProdT / alphaProdTPrev));
            if (var > 0.0f) {
                stdDevT = config.eta * std::sqrt(var);
            }
        }
        float dirXtCoeff = std::sqrt(std::max(0.0f, 1.0f - alphaProdTPrev - stdDevT * stdDevT));

        for (size_t i = 0; i < size; ++i) {
            float predX0 = 0.0f;
            float predEpsilon = 0.0f;
            if (config.predictionType == DdimPredictionType::VPrediction) {
                predX0 = sqrtAlphaT * sample[i] - sqrtOneMinusAlphaT * modelOutput[i];
                predEpsilon = sqrtAlphaT * modelOutput[i] + sqrtOneMinusAlphaT * sample[i];
            } else {
                predX0 = (sample[i] - sqrtOneMinusAlphaT * modelOutput[i]) / sqrtAlphaT;
                predEpsilon = modelOutput[i];
            }
            float dirXt = dirXtCoeff * predEpsilon;
            float val = sqrtAlphaTPrev * predX0 + dirXt;
            if (stdDevT > 0.0f && noise != nullptr) {
                val += stdDevT * noise[i];
            }
            if (config.predictionType == DdimPredictionType::VPrediction) {
                val = std::clamp(val, -3.5f, 3.5f);
            }
            prevSample[i] = val;
        }
    }
};
