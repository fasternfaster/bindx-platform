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
 * - eta = 0                       (deterministic DDIM)
 *
 * ENG-05.2.4: prior spacing used 999/n which drifted from HF trailing and made
 * step-count A/B harder to interpret; last step used alphasCumprod[0] (~0.999)
 * instead of 1.0.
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
            // Predict original sample x_0
            float predX0 = (sample[i] - sqrtOneMinusAlphaT * noisePred[i]) / sqrtAlphaT;
            // Direction pointing to x_t (eta = 0.0)
            float dirXt = sqrtOneMinusAlphaTPrev * noisePred[i];
            // x_{t-1}
            prevSample[i] = sqrtAlphaTPrev * predX0 + dirXt;
        }
    }
};
