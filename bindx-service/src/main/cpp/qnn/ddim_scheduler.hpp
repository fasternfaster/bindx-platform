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
 * ENG-05.2.4: HF trailing spacing + set_alpha_to_one=true (final alpha=1.0).
 * clip_sample must stay false - SD1.5 scheduler_config and Qualcomm demos; clamping
 * pred_x0 to [-1,1] at CFG~7.5 over many steps collapses subject (15-step squirrel ok,
 * 50-step becomes unrelated scene). Color/contrast is a separate VAE-scale bug.
 */
class DdimScheduler {
public:
    int numSteps;
    std::vector<float> alphasCumprod;
    std::vector<int> timesteps;

    explicit DdimScheduler(int steps = 20) : numSteps(std::max(1, steps)) {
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

        // HF trailing: timesteps = round(arange(num_train, 0, -step_ratio)) - 1
        const float stepRatio = 1000.0f / static_cast<float>(numSteps);
        timesteps.resize(static_cast<size_t>(numSteps));
        for (int i = 0; i < numSteps; ++i) {
            float raw = 1000.0f - static_cast<float>(i) * stepRatio;
            timesteps[static_cast<size_t>(i)] =
                std::clamp(static_cast<int>(std::round(raw)) - 1, 0, 999);
        }
    }

    void step(
        int stepIdx,
        const float* sample,
        const float* noisePred,
        float* prevSample,
        size_t size
    ) {
        int t = timesteps[static_cast<size_t>(stepIdx)];
        int prevT = (stepIdx + 1 < numSteps) ? timesteps[static_cast<size_t>(stepIdx + 1)] : 0;

        float alphaProdT = alphasCumprod[static_cast<size_t>(t)];
        // HF set_alpha_to_one=true: final previous alpha is 1.0
        float alphaProdTPrev = (stepIdx + 1 >= numSteps) ? 1.0f
                                                         : alphasCumprod[static_cast<size_t>(prevT)];

        float sqrtAlphaT = std::sqrt(alphaProdT);
        float sqrtOneMinusAlphaT = std::sqrt(1.0f - alphaProdT);
        float sqrtAlphaTPrev = std::sqrt(alphaProdTPrev);
        float sqrtOneMinusAlphaTPrev = std::sqrt(std::max(0.0f, 1.0f - alphaProdTPrev));

        for (size_t i = 0; i < size; ++i) {
            // Predict original sample x_0 (epsilon prediction type)
            float predX0 = (sample[i] - sqrtOneMinusAlphaT * noisePred[i]) / sqrtAlphaT;
            // SD1.5: clip_sample=false - do not clamp pred_x0 (high-CFG + many steps needs full range)
            // Direction pointing to x_t (eta = 0.0)
            float dirXt = sqrtOneMinusAlphaTPrev * noisePred[i];
            // x_{t-1}
            prevSample[i] = sqrtAlphaTPrev * predX0 + dirXt;
        }
    }
};
