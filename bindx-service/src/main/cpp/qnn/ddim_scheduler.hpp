#pragma once

#include <vector>
#include <cmath>
#include <algorithm>
#include <cstdint>

class DdimScheduler {
public:
    int numSteps;
    std::vector<float> alphasCumprod;
    std::vector<int> timesteps;

    explicit DdimScheduler(int steps = 20) : numSteps(steps) {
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

        timesteps.resize(numSteps);
        for (int i = 0; i < numSteps; ++i) {
            float t = 999.0f - static_cast<float>(i) * (999.0f / static_cast<float>(numSteps));
            timesteps[i] = std::clamp(static_cast<int>(std::round(t)), 0, 999);
        }
    }

    void step(
        int stepIdx,
        const float* sample,
        const float* noisePred,
        float* prevSample,
        size_t size
    ) {
        int t = timesteps[stepIdx];
        int prevT = (stepIdx + 1 < numSteps) ? timesteps[stepIdx + 1] : 0;

        float alphaProdT = alphasCumprod[t];
        float alphaProdTPrev = (stepIdx + 1 == numSteps) ? alphasCumprod[0] : alphasCumprod[prevT];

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
