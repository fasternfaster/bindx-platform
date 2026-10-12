#pragma once

#include <cmath>
#include <cstddef>
#include <cstdint>
#include <vector>

/**
 * Latent Consistency Model scheduler (ENG-05.7), matching diffusers LCMScheduler defaults:
 * scaled_linear betas 0.00085..0.012 over 1000 steps, original_inference_steps 50,
 * timestep_scaling 10, epsilon prediction.
 */
class LcmScheduler {
public:
    static constexpr int kTrainSteps = 1000;
    static constexpr int kOriginalSteps = 50;
    static constexpr float kTimestepScaling = 10.0f;
    static constexpr float kSigmaData = 0.5f;

    std::vector<float> alphasCumprod;
    std::vector<int64_t> timesteps;

    /**
     * maxTimestep caps the schedule at the largest timestep the UNet input can carry. A uint16
     * timestep with scale 0.0122 saturates at 801, so the schedule starts at 799 instead of 999.
     */
    explicit LcmScheduler(int numSteps, int64_t maxTimestep = kTrainSteps - 1) {
        alphasCumprod.resize(kTrainSteps);
        const double betaStart = std::sqrt(0.00085);
        const double betaEnd = std::sqrt(0.012);
        double prod = 1.0;
        for (int i = 0; i < kTrainSteps; ++i) {
            const double b = betaStart + (betaEnd - betaStart) * i / (kTrainSteps - 1);
            prod *= 1.0 - b * b;
            alphasCumprod[static_cast<size_t>(i)] = static_cast<float>(prod);
        }
        if (numSteps < 1) numSteps = 1;
        if (numSteps > kOriginalSteps) numSteps = kOriginalSteps;
        const int c = kTrainSteps / kOriginalSteps;
        std::vector<int64_t> origin;
        for (int i = kOriginalSteps; i >= 1; --i) {
            const int64_t t = static_cast<int64_t>(i * c - 1);
            if (t <= maxTimestep) origin.push_back(t);
        }
        if (origin.empty()) origin.push_back(static_cast<int64_t>(c - 1));
        const int originCount = static_cast<int>(origin.size());
        if (numSteps > originCount) numSteps = originCount;
        // diffusers: floor(linspace(0, 50, numSteps, endpoint=False)) into the reversed origin schedule.
        for (int i = 0; i < numSteps; ++i) {
            const size_t index = static_cast<size_t>(std::floor(static_cast<double>(i) * originCount / numSteps));
            timesteps.push_back(origin[index]);
        }
    }

    /**
     * One LCM step. sample is updated in place to x_{t_prev}. noise is a fresh N(0,1) buffer,
     * used for every step except the last.
     */
    void step(size_t stepIndex, float* sample, const float* eps, const float* noise, size_t n) const {
        const int64_t t = timesteps[stepIndex];
        const float a = alphasCumprod[static_cast<size_t>(t)];
        const float sa = std::sqrt(a);
        const float s1a = std::sqrt(1.0f - a);
        const float st = static_cast<float>(t) * kTimestepScaling;
        const float sd2 = kSigmaData * kSigmaData;
        const float cSkip = sd2 / (st * st + sd2);
        const float cOut = st / std::sqrt(st * st + sd2);
        const bool last = stepIndex + 1 >= timesteps.size();
        float aPrev = 1.0f;
        if (!last) aPrev = alphasCumprod[static_cast<size_t>(timesteps[stepIndex + 1])];
        const float saPrev = std::sqrt(aPrev);
        const float s1aPrev = std::sqrt(1.0f - aPrev);
        for (size_t i = 0; i < n; ++i) {
            const float x0 = (sample[i] - s1a * eps[i]) / sa;
            const float denoised = cOut * x0 + cSkip * sample[i];
            sample[i] = last ? denoised : saPrev * denoised + s1aPrev * noise[i];
        }
    }
};
