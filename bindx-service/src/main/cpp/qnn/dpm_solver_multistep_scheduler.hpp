#pragma once

#include <vector>
#include <cmath>
#include <cstdint>
#include <algorithm>
#include <stdexcept>
#include <cstring>

/**
 * DPMSolverMultistepScheduler (DPM-Solver++ 2M, Data-Prediction Form)
 * 
 * Matches Hugging Face Diffusers DPMSolverMultistepScheduler with:
 *   - algorithm_type = "dpmsolver++"
 *   - solver_order = 2
 *   - prediction_type = "v_prediction" (or "epsilon")
 *   - timestep_spacing = "leading"
 */
class DPMSolverMultistepScheduler {
public:
    enum class PredictionType {
        V_PREDICTION,
        EPSILON,
        SAMPLE
    };

    struct Config {
        int num_train_timesteps = 1000;
        float beta_start = 0.00085f;
        float beta_end = 0.012f;
        PredictionType prediction_type = PredictionType::V_PREDICTION;
        int solver_order = 2;
        int steps_offset = 1;
        int max_timestep_clamp = 951; // Guards against QNN uint16 saturation
        bool enable_clamping = true;
        float clamp_min = -3.5f;
        float clamp_max = 3.5f;
    };

    DPMSolverMultistepScheduler() : config_() {
        init_betas();
    }

    explicit DPMSolverMultistepScheduler(const Config& config)
        : config_(config) {
        init_betas();
    }

    /**
     * Precomputes leading timesteps and resets solver history buffers.
     */
    void set_timesteps(int num_inference_steps, size_t latent_size = 16384) {
        if (num_inference_steps <= 0) {
            throw std::invalid_argument("num_inference_steps must be positive");
        }

        num_inference_steps_ = num_inference_steps;
        timesteps_.clear();
        timesteps_.reserve(num_inference_steps);

        // Leading timestep spacing matching Diffusers
        float step_ratio = static_cast<float>(config_.num_train_timesteps) / 
                           static_cast<float>(num_inference_steps);

        for (int i = 0; i < num_inference_steps; ++i) {
            int64_t t = std::round((num_inference_steps - 1 - i) * step_ratio) + config_.steps_offset;
            if (config_.max_timestep_clamp > 0 && t > config_.max_timestep_clamp) {
                t = config_.max_timestep_clamp;
            }
            timesteps_.push_back(t);
        }

        // Reset order-2 multistep history
        step_index_ = 0;
        history_count_ = 0;
        last_h_ = 0.0f;

        // Preallocate working buffers
        latent_size_ = latent_size;
        prev_x0_.assign(latent_size, 0.0f);
        curr_x0_.assign(latent_size, 0.0f);
        d_buffer_.assign(latent_size, 0.0f);
    }

    /**
     * Executes one step of the second-order DPM-Solver++ update.
     * 
     * @param model_output Pointer to UNet output buffer (v_theta or epsilon).
     * @param timestep Current timestep (e.g., timesteps()[step_index]).
     * @param sample In/Out pointer to latents x_t (overwritten with x_{t_next}).
     * @param num_elements Number of floats in the latent tensor (e.g., 64 * 64 * 4).
     */
    void step(const float* model_output, int64_t timestep, float* sample, size_t num_elements) {
        if (num_elements != latent_size_) {
            latent_size_ = num_elements;
            prev_x0_.resize(num_elements);
            curr_x0_.resize(num_elements);
            d_buffer_.resize(num_elements);
        }

        // Target timestep for next step (terminal boundary connects to t = 0)
        int64_t prev_timestep = 0;
        if (step_index_ + 1 < static_cast<int>(timesteps_.size())) {
            prev_timestep = timesteps_[step_index_ + 1];
        }

        // Extract alpha/sigma/log-SNR parameters
        float alpha_t = alpha_t_[timestep];
        float sigma_t = sigma_t_[timestep];
        float lambda_t = lambda_t_[timestep];

        float alpha_s = alpha_t_[prev_timestep];
        float sigma_s = sigma_t_[prev_timestep];
        float lambda_s = lambda_t_[prev_timestep];

        // h = lambda_s - lambda_t > 0 (since prev_timestep < timestep)
        float h = lambda_s - lambda_t;

        // 1. Convert UNet prediction to clean latent x0
        compute_pred_x0(model_output, sample, curr_x0_.data(), alpha_t, sigma_t, num_elements);

        // 2. Select first-order vs. second-order multistep update
        if (history_count_ == 0 || config_.solver_order < 2) {
            // First-order Euler step in data space
            float exp_neg_h = std::exp(-h);
            float c_sample = (sigma_s / sigma_t);
            float c_x0 = alpha_s * (1.0f - exp_neg_h);

            for (size_t i = 0; i < num_elements; ++i) {
                sample[i] = c_sample * sample[i] + c_x0 * curr_x0_[i];
            }
        } else {
            // Second-order multistep (Adams-Bashforth extrapolation on x0)
            float h_0 = last_h_;
            float r_0 = h_0 / h;
            float factor = 1.0f / (2.0f * r_0);

            // D = (1 + 1 / (2 * r_0)) * curr_x0 - (1 / (2 * r_0)) * prev_x0
            float w_curr = 1.0f + factor;
            float w_prev = factor;

            for (size_t i = 0; i < num_elements; ++i) {
                d_buffer_[i] = w_curr * curr_x0_[i] - w_prev * prev_x0_[i];
            }

            float exp_neg_h = std::exp(-h);
            float c_sample = (sigma_s / sigma_t);
            float c_d = alpha_s * (1.0f - exp_neg_h);

            for (size_t i = 0; i < num_elements; ++i) {
                sample[i] = c_sample * sample[i] + c_d * d_buffer_[i];
            }
        }

        // 3. Latent bounds: clamp intermediate steps, dynamic thresholding on terminal step
        if (config_.enable_clamping) {
            if (step_index_ == num_inference_steps_ - 1) {
                apply_dynamic_thresholding(sample, num_elements, config_.clamp_max, step_index_);
            } else {
                for (size_t i = 0; i < num_elements; ++i) {
                    sample[i] = std::clamp(sample[i], config_.clamp_min, config_.clamp_max);
                }
            }
        }

        // 4. Update history
        std::memcpy(prev_x0_.data(), curr_x0_.data(), num_elements * sizeof(float));
        last_h_ = h;
        history_count_ = std::min(history_count_ + 1, config_.solver_order);
        step_index_++;
    }

    static void apply_dynamic_thresholding(float* sample, size_t num_elements, float threshold = 3.5f, int step = -1) {
        float max_abs = 0.0f;
        for (size_t i = 0; i < num_elements; ++i) {
            max_abs = std::max(max_abs, std::abs(sample[i]));
        }

        if (max_abs > threshold) {
            float factor = threshold / max_abs;
            __android_log_print(ANDROID_LOG_INFO, "BindXQnn",
                "ENG-05.2.4 Dynamic thresholding step=%d max_abs=%.4f factor=%.4f", step, max_abs, factor);
            for (size_t i = 0; i < num_elements; ++i) {
                sample[i] *= factor;
            }
        }
    }

    const std::vector<int64_t>& timesteps() const { return timesteps_; }
    int step_index() const { return step_index_; }
    const std::vector<float>& alphas_cumprod() const { return alphas_cumprod_; }
    const std::vector<float>& alpha_t() const { return alpha_t_; }
    const std::vector<float>& sigma_t() const { return sigma_t_; }
    const std::vector<float>& lambda_t() const { return lambda_t_; }

private:
    void init_betas() {
        int n = config_.num_train_timesteps;
        alphas_cumprod_.resize(n);
        alpha_t_.resize(n);
        sigma_t_.resize(n);
        lambda_t_.resize(n);

        // Scaled-linear schedule
        float sqrt_beta_start = std::sqrt(config_.beta_start);
        float sqrt_beta_end = std::sqrt(config_.beta_end);
        float cumprod = 1.0f;

        for (int i = 0; i < n; ++i) {
            float frac = static_cast<float>(i) / static_cast<float>(n - 1);
            float beta = sqrt_beta_start + frac * (sqrt_beta_end - sqrt_beta_start);
            beta = beta * beta;
            float alpha = 1.0f - beta;
            cumprod *= alpha;

            alphas_cumprod_[i] = cumprod;
            alpha_t_[i] = std::sqrt(cumprod);
            sigma_t_[i] = std::sqrt(1.0f - cumprod);
            lambda_t_[i] = 0.5f * std::log(cumprod / (1.0f - cumprod));
        }
    }

    inline void compute_pred_x0(
        const float* model_out,
        const float* sample,
        float* x0_out,
        float alpha_t,
        float sigma_t,
        size_t n
    ) {
        switch (config_.prediction_type) {
            case PredictionType::V_PREDICTION:
                // x0 = alpha_t * x_t - sigma_t * v_t
                for (size_t i = 0; i < n; ++i) {
                    x0_out[i] = alpha_t * sample[i] - sigma_t * model_out[i];
                }
                break;

            case PredictionType::EPSILON:
                // x0 = (x_t - sigma_t * eps) / alpha_t
                for (size_t i = 0; i < n; ++i) {
                    x0_out[i] = (sample[i] - sigma_t * model_out[i]) / alpha_t;
                }
                break;

            case PredictionType::SAMPLE:
                std::memcpy(x0_out, model_out, n * sizeof(float));
                break;
        }
    }

    Config config_;
    int num_inference_steps_ = 0;
    int step_index_ = 0;
    int history_count_ = 0;
    float last_h_ = 0.0f;
    size_t latent_size_ = 16384;

    std::vector<int64_t> timesteps_;
    std::vector<float> alphas_cumprod_;
    std::vector<float> alpha_t_;
    std::vector<float> sigma_t_;
    std::vector<float> lambda_t_;

    std::vector<float> prev_x0_;
    std::vector<float> curr_x0_;
    std::vector<float> d_buffer_;
};
