// Part of qnn_engine.cpp. #included there so the engine stays one translation unit.
// Not compiled on its own.

    bool loadDiffusionModelFromDir(const std::string& modelDir) {
        std::lock_guard<std::mutex> lock(mutex_);
        unloadDiffusionModelLocked();

        if (!resolveQnnSymbols()) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "QNN HTP symbols could not be resolved for diffusion model.");
            return false;
        }

        // Strip file suffix if a model file URI was passed rather than directory
        std::string dir = modelDir;
        if (dir.rfind(".bin") != std::string::npos || dir.rfind(".json") != std::string::npos) {
            size_t lastSlash = dir.find_last_of("/\\");
            if (lastSlash != std::string::npos) {
                dir = dir.substr(0, lastSlash);
            }
        }

        __android_log_print(ANDROID_LOG_INFO, TAG, "Loading QNN Stable Diffusion model from directory: %s", dir.c_str());

        auto readDiffusionManifest = [](const std::string& path, std::string& out) -> bool {
            std::ifstream in(path);
            if (!in.is_open()) return false;
            out.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
            return !out.empty();
        };
        std::string metadataJson;
        if (!readDiffusionManifest(dir + "/bindx.json", metadataJson)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Missing bindx.json in %s", dir.c_str());
            return false;
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN diffusion manifest %s/bindx.json", dir.c_str());
        DiffusionStageFiles stageFiles;
        std::string stageError;
        if (!resolveDiffusionStageFiles(metadataJson, stageFiles, stageError)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN diffusion model %s: %s", dir.c_str(), stageError.c_str());
            return false;
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN diffusion stage files: text_encoder=%s unet=%s vae=%s",
            stageFiles.textEncoder.c_str(), stageFiles.unet.c_str(), stageFiles.vae.c_str());

        // 1. Text Encoder
        std::string tePath = dir + "/" + stageFiles.textEncoder;
        std::vector<std::string> teCandidateGraphs = {
            "stable_diffusion_v1_5_text_encoder", "text_encoder", "textEncoder", "model"
        };
        if (!loadBinaryAndRetrieveGraph(tePath, teCandidateGraphs,
                                        diffusion_.textEncoderBuf, diffusion_.textEncoderSize,
                                        diffusion_.textEncoderContext, diffusion_.textEncoderGraph,
                                        diffusion_.textEncoderSysCtx,
                                        diffusion_.textEncoderInputs, diffusion_.textEncoderOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN text_encoder from %s", tePath.c_str());
            unloadDiffusionModelLocked();
            return false;
        }

        // 2. UNet
        std::string unetPath = dir + "/" + stageFiles.unet;
        std::vector<std::string> unetCandidateGraphs = {
            "stable_diffusion_v1_5_unet", "unet", "model"
        };
        if (!loadBinaryAndRetrieveGraph(unetPath, unetCandidateGraphs,
                                        diffusion_.unetBuf, diffusion_.unetSize,
                                        diffusion_.unetContext, diffusion_.unetGraph,
                                        diffusion_.unetSysCtx,
                                        diffusion_.unetInputs, diffusion_.unetOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN unet from %s", unetPath.c_str());
            unloadDiffusionModelLocked();
            return false;
        }

        // 3. VAE
        std::string vaePath = dir + "/" + stageFiles.vae;
        std::vector<std::string> vaeCandidateGraphs = {
            "stable_diffusion_v1_5_vae", "vae", "vae_decoder", "model"
        };
        if (!loadBinaryAndRetrieveGraph(vaePath, vaeCandidateGraphs,
                                        diffusion_.vaeBuf, diffusion_.vaeSize,
                                        diffusion_.vaeContext, diffusion_.vaeGraph,
                                        diffusion_.vaeSysCtx,
                                        diffusion_.vaeInputs, diffusion_.vaeOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN vae from %s", vaePath.c_str());
            unloadDiffusionModelLocked();
            return false;
        }

        return finalizeDiffusionLoadLocked(dir, metadataJson);
    }

    bool loadDiffusionModelFromFds(
        const std::string& label,
        const std::string& metadataJson,
        int teFd,
        int unetFd,
        int vaeFd
    ) {
        std::lock_guard<std::mutex> lock(mutex_);
        unloadDiffusionModelLocked();

        if (!resolveQnnSymbols()) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "QNN HTP symbols could not be resolved for diffusion model.");
            return false;
        }

        std::vector<std::string> teCandidateGraphs = {
            "stable_diffusion_v1_5_text_encoder", "text_encoder", "textEncoder", "model"
        };
        if (!loadBinaryFromFd(teFd, label + "/text_encoder", teCandidateGraphs,
                              diffusion_.textEncoderBuf, diffusion_.textEncoderSize,
                              diffusion_.textEncoderContext, diffusion_.textEncoderGraph,
                              diffusion_.textEncoderSysCtx,
                              diffusion_.textEncoderInputs, diffusion_.textEncoderOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN text_encoder from fd=%d", teFd);
            unloadDiffusionModelLocked();
            return false;
        }

        std::vector<std::string> unetCandidateGraphs = {
            "stable_diffusion_v1_5_unet", "unet", "model"
        };
        if (!loadBinaryFromFd(unetFd, label + "/unet", unetCandidateGraphs,
                              diffusion_.unetBuf, diffusion_.unetSize,
                              diffusion_.unetContext, diffusion_.unetGraph,
                              diffusion_.unetSysCtx,
                              diffusion_.unetInputs, diffusion_.unetOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN unet from fd=%d", unetFd);
            unloadDiffusionModelLocked();
            return false;
        }

        std::vector<std::string> vaeCandidateGraphs = {
            "stable_diffusion_v1_5_vae", "vae", "vae_decoder", "model"
        };
        if (!loadBinaryFromFd(vaeFd, label + "/vae", vaeCandidateGraphs,
                              diffusion_.vaeBuf, diffusion_.vaeSize,
                              diffusion_.vaeContext, diffusion_.vaeGraph,
                              diffusion_.vaeSysCtx,
                              diffusion_.vaeInputs, diffusion_.vaeOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN vae from fd=%d", vaeFd);
            unloadDiffusionModelLocked();
            return false;
        }

        return finalizeDiffusionLoadLocked(label, metadataJson);
    }

    bool finalizeDiffusionLoadLocked(const std::string& modelDirLabel, const std::string& metadataJson) {
        diffusion_.isLoaded = true;
        diffusion_.modelDir = modelDirLabel;
        diffusion_.isNchw = false;

        std::vector<uint32_t> vaeOutDims;
        if (!diffusion_.vaeOutputs.empty() && getTensorDimensions(diffusion_.vaeOutputs[0], vaeOutDims) && vaeOutDims.size() == 4) {
            diffusion_.isNchw = (vaeOutDims[1] == 3 && vaeOutDims[2] == 512 && vaeOutDims[3] == 512);
        }
        // IMG-01.7: schedule comes from bindx.json "architecture" (e.g. sdxs_1step, sd15_lcm_4step).
        {
            static const std::regex archKey("\"architecture\"\\s*:\\s*\"([^\"]*)\"");
            static const std::regex stepCount("_(\\d+)step");
            std::smatch m;
            diffusion_.architecture = std::regex_search(metadataJson, m, archKey) ? m[1].str() : std::string();
            std::string arch = diffusion_.architecture;
            std::transform(arch.begin(), arch.end(), arch.begin(), ::tolower);
            diffusion_.defaultSteps = 15;
            diffusion_.isLcm = arch.find("lcm") != std::string::npos;
            std::smatch sm;
            if (std::regex_search(arch, sm, stepCount)) diffusion_.defaultSteps = std::stoi(sm[1].str());
            diffusion_.isSingleStep = diffusion_.defaultSteps == 1;
        }
        __android_log_print(ANDROID_LOG_INFO, TAG,
            "QNN Stable Diffusion multi-graph context successfully resident! architecture=%s isNchw=%d isSingleStep=%d isLcm=%d defaultSteps=%d",
            diffusion_.architecture.empty() ? "(none)" : diffusion_.architecture.c_str(),
            diffusion_.isNchw ? 1 : 0, diffusion_.isSingleStep ? 1 : 0, diffusion_.isLcm ? 1 : 0, diffusion_.defaultSteps);
        return true;
    }

    // IMG-01.2.1: progressCb(step0, total, rgbaOrNull, rgbaBytes) -> continue?
    // rgba is 512*512*4 ARGB when a preview was decoded this step; nullptr for progress-only.
    using DiffusionProgressCb = std::function<bool(int /*step*/, int /*total*/, const uint8_t* /*rgba*/, size_t /*n*/)>;

    bool decodeLatentToRgba(
        const std::vector<float>& sampleFp32,
        std::vector<uint8_t>& outRgba,
        bool logStats
    ) {
        if (!diffusion_.vaeGraph) return false;
        float vaeInScale = 0.00034003707696683705f;
        int32_t vaeInOffset = -34382;
        float vaeOutScale = 0.000015259021893143654f;
        int32_t vaeOutOffset = 0;
        for (const auto& in : diffusion_.vaeInputs) {
            float s; int32_t o;
            if (getTensorScaleOffset(in, s, o)) { vaeInScale = s; vaeInOffset = o; break; }
        }
        for (const auto& out : diffusion_.vaeOutputs) {
            float s; int32_t o;
            if (getTensorScaleOffset(out, s, o)) { vaeOutScale = s; vaeOutOffset = o; break; }
        }
        if (logStats) {
            float mn = sampleFp32[0], mx = sampleFp32[0];
            double sum = 0.0;
            for (float v : sampleFp32) {
                mn = std::min(mn, v);
                mx = std::max(mx, v);
                sum += v;
            }
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "IMG-01.2.4 VAE in: scale=%.8g offset=%d out_scale=%.8g out_offset=%d "
                "latent_fp32 min=%.4f max=%.4f mean=%.4f (no /0.18215; baked into AI Hub VAE)",
                vaeInScale, vaeInOffset, vaeOutScale, vaeOutOffset,
                mn, mx, static_cast<float>(sum / sampleFp32.size()));
        }
        std::vector<uint16_t> vaeLatentUint16(64 * 64 * 4);
        for (size_t i = 0; i < sampleFp32.size(); ++i) {
            vaeLatentUint16[i] = quantizeScalarU16(sampleFp32[i], vaeInScale, vaeInOffset);
        }
        std::vector<uint16_t> vaeOutputImage(512 * 512 * 3);
        for (auto& in : diffusion_.vaeInputs) {
            setTensorClientBuf(in, vaeLatentUint16.data(), vaeLatentUint16.size() * sizeof(uint16_t));
        }
        for (auto& out : diffusion_.vaeOutputs) {
            setTensorClientBuf(out, vaeOutputImage.data(), vaeOutputImage.size() * sizeof(uint16_t));
        }
        Qnn_ErrorHandle_t vaeErr = qnnGraphExecuteFn_(
            diffusion_.vaeGraph,
            diffusion_.vaeInputs.data(), diffusion_.vaeInputs.size(),
            diffusion_.vaeOutputs.data(), diffusion_.vaeOutputs.size(),
            nullptr, nullptr
        );
        if (vaeErr != QNN_SUCCESS) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN VAE execution failed: %llu", (unsigned long long)vaeErr);
            return false;
        }
        const auto vaeBounds = std::minmax_element(vaeOutputImage.begin(), vaeOutputImage.end());
        double channelSums[3] = {0.0, 0.0, 0.0};
        size_t zeroCount = 0;
        size_t maxCount = 0;
        double rowMeanMin = std::numeric_limits<double>::max();
        double rowMeanMax = std::numeric_limits<double>::lowest();
        double maxAdjacentRowMeanDelta = 0.0;
        double previousRowMean = 0.0;
        size_t fullyBlackPixelCount = 0;
        size_t zeroByXModulo8[8] = {};
        size_t zeroByYModulo8[8] = {};

        std::vector<uint32_t> vaeOutDims;
        bool isNchw = diffusion_.isNchw;
        if (!diffusion_.vaeOutputs.empty() && getTensorDimensions(diffusion_.vaeOutputs[0], vaeOutDims) && vaeOutDims.size() == 4) {
            if (vaeOutDims[1] == 3 && vaeOutDims[2] == 512 && vaeOutDims[3] == 512) {
                isNchw = true;
            }
        }
        const bool isBipolar = isNchw || (static_cast<float>(vaeOutOffset) * vaeOutScale < -0.2f);
        const size_t planeSize = 512 * 512;

        auto toU8 = [&](uint16_t q) -> uint8_t {
            float v = (static_cast<int32_t>(q) + vaeOutOffset) * vaeOutScale;
            if (isBipolar) {
                v = (v + 1.0f) * 0.5f;
            }
            v = std::clamp(v, 0.0f, 1.0f);
            return static_cast<uint8_t>(std::lround(v * 255.0f));
        };

        for (size_t y = 0; y < 512; ++y) {
            double rowSum = 0.0;
            for (size_t x = 0; x < 512; ++x) {
                const size_t pixel = y * 512 + x;
                bool fullyBlack = true;
                for (size_t channel = 0; channel < 3; ++channel) {
                    const uint16_t quantized = isNchw
                        ? vaeOutputImage[channel * planeSize + pixel]
                        : vaeOutputImage[pixel * 3 + channel];
                    float v = (static_cast<int32_t>(quantized) + vaeOutOffset) * vaeOutScale;
                    if (isBipolar) v = (v + 1.0f) * 0.5f;
                    const float decoded = std::clamp(v, 0.0f, 1.0f);
                    channelSums[channel] += decoded;
                    rowSum += decoded;
                    zeroCount += quantized == 0 ? 1 : 0;
                    maxCount += quantized == std::numeric_limits<uint16_t>::max() ? 1 : 0;
                    if (quantized == 0) {
                        ++zeroByXModulo8[x % 8];
                        ++zeroByYModulo8[y % 8];
                    }
                    fullyBlack = fullyBlack && quantized == 0;
                }
                if (fullyBlack) ++fullyBlackPixelCount;
            }
            const double rowMean = rowSum / (512.0 * 3.0);
            rowMeanMin = std::min(rowMeanMin, rowMean);
            rowMeanMax = std::max(rowMeanMax, rowMean);
            if (y > 0) maxAdjacentRowMeanDelta = std::max(maxAdjacentRowMeanDelta, std::abs(rowMean - previousRowMean));
            previousRowMean = rowMean;
        }
        const auto xModuloBounds = std::minmax_element(zeroByXModulo8, zeroByXModulo8 + 8);
        const auto yModuloBounds = std::minmax_element(zeroByYModulo8, zeroByYModulo8 + 8);
        __android_log_print(ANDROID_LOG_INFO, TAG,
            "IMG-01.1.1 VAE output q_min=%u q_max=%u channel_mean=[%.5g,%.5g,%.5g] "
            "q_zero=%zu q_maxed=%zu black_pixels=%zu zero_xmod8=[%zu,%zu] zero_ymod8=[%zu,%zu] "
            "row_mean=[%.5g,%.5g] max_adjacent_row_mean_delta=%.5g isNchw=%d isBipolar=%d",
            static_cast<unsigned int>(*vaeBounds.first), static_cast<unsigned int>(*vaeBounds.second),
            channelSums[0] / (512.0 * 512.0), channelSums[1] / (512.0 * 512.0),
            channelSums[2] / (512.0 * 512.0), zeroCount, maxCount, fullyBlackPixelCount,
            *xModuloBounds.first, *xModuloBounds.second, *yModuloBounds.first, *yModuloBounds.second,
            rowMeanMin, rowMeanMax, maxAdjacentRowMeanDelta, isNchw ? 1 : 0, isBipolar ? 1 : 0);
        outRgba.resize(512 * 512 * 4);
        for (size_t y = 0; y < 512; ++y) {
            for (size_t x = 0; x < 512; ++x) {
                const size_t pixel = y * 512 + x;
                uint16_t qR, qG, qB;
                if (isNchw) {
                    qR = vaeOutputImage[0 * planeSize + pixel];
                    qG = vaeOutputImage[1 * planeSize + pixel];
                    qB = vaeOutputImage[2 * planeSize + pixel];
                } else {
                    qR = vaeOutputImage[pixel * 3 + 0];
                    qG = vaeOutputImage[pixel * 3 + 1];
                    qB = vaeOutputImage[pixel * 3 + 2];
                }
                outRgba[pixel * 4 + 0] = toU8(qR);
                outRgba[pixel * 4 + 1] = toU8(qG);
                outRgba[pixel * 4 + 2] = toU8(qB);
                outRgba[pixel * 4 + 3] = 255;
            }
        }
        return true;
    }

    // Target: Dequantized UNet output buffer v_out (NHWC: 1 x 64 x 64 x 4)
    static void apply_fpn_cancellation(float* v_out, int height = 64, int width = 64, int channels = 4, int step = -1) {
        const int spatial_size = height * width;
        const int half_spatial = spatial_size / 2;

        for (int c = 0; c < channels; ++c) {
            // --- 1. Horizontal / Column Offset (Delta X) ---
            float sum_even_col = 0.0f, sum_odd_col = 0.0f;
            for (int h = 0; h < height; ++h) {
                for (int w = 0; w < width; ++w) {
                    float val = v_out[(h * width + w) * channels + c];
                    if (w % 2 == 0) sum_even_col += val;
                    else sum_odd_col += val;
                }
            }
            float delta_x = (sum_odd_col - sum_even_col) / static_cast<float>(half_spatial);
            if (std::abs(delta_x) > 0.015f) {
                if (step == 0 || step == 1 || step == 19) {
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "IMG-01.2.4 FPN cancel step=%d c=%d delta_x=%.5f", step, c, delta_x);
                }
                for (int h = 0; h < height; ++h) {
                    for (int w = 1; w < width; w += 2) {
                        v_out[(h * width + w) * channels + c] -= delta_x;
                    }
                }
            }

            // --- 2. Vertical / Row Offset (Delta Y) ---
            float sum_even_row = 0.0f, sum_odd_row = 0.0f;
            for (int h = 0; h < height; ++h) {
                for (int w = 0; w < width; ++w) {
                    float val = v_out[(h * width + w) * channels + c];
                    if (h % 2 == 0) sum_even_row += val;
                    else sum_odd_row += val;
                }
            }
            float delta_y = (sum_odd_row - sum_even_row) / static_cast<float>(half_spatial);
            if (std::abs(delta_y) > 0.015f) {
                if (step == 0 || step == 1 || step == 19) {
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "IMG-01.2.4 FPN cancel step=%d c=%d delta_y=%.5f", step, c, delta_y);
                }
                for (int h = 1; h < height; h += 2) {
                    for (int w = 0; w < width; ++w) {
                        v_out[(h * width + w) * channels + c] -= delta_y;
                    }
                }
            }
        }
    }

    // text_emb buffer: [1, 77, 1024]
    // active_token_count = number of tokens including <start> and <end> tokens
    static void apply_prompt_token_weighting(float* text_emb, int active_token_count, float boost_factor = 1.25f) {
        if (active_token_count <= 0 || active_token_count > 77) return;

        // Scale only semantically active tokens; leave pad tokens untouched
        for (int t = 0; t < active_token_count; ++t) {
            for (int d = 0; d < 1024; ++d) {
                text_emb[t * 1024 + d] *= boost_factor;
            }
        }
    }

    bool generateImage(
        const std::string& prompt,
        int steps,
        int64_t seed,
        float cfgScale,
        const std::string& negativePrompt,
        std::vector<uint8_t>& outRgba,
        bool inspectAllSteps = false,
        DiffusionProgressCb progressCb = nullptr,
        const std::string& debugLatentDumpPath = ""
    ) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!diffusion_.isLoaded || !diffusion_.textEncoderGraph || !diffusion_.unetGraph || !diffusion_.vaeGraph) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Cannot generate image: QNN diffusion model not loaded");
            return false;
        }

        if (steps <= 0) steps = diffusion_.defaultSteps;

        auto startOverall = std::chrono::steady_clock::now();
        outRgba.resize(512 * 512 * 4);

        // ---------------------------------------------------------
        // Stage 1: Text Encoder Graph Execution
        // ---------------------------------------------------------
        auto startTe = std::chrono::steady_clock::now();
        size_t tokenCount = 0;
        size_t textEmbeddingCount = 0;
        size_t unetTextEmbeddingCount = 0;
        std::vector<uint32_t> textEncoderShape;
        std::vector<uint32_t> unetTextShape;
        if (diffusion_.textEncoderInputs.size() != 1 || diffusion_.textEncoderOutputs.size() != 1 ||
            diffusion_.unetInputs.empty()) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Unsupported QNN diffusion graph tensor layout");
            return false;
        }
        const bool hasTokenShape = getTensorElementCount(diffusion_.textEncoderInputs[0], tokenCount);
        const bool hasTextEncoderShape = getTensorDimensions(diffusion_.textEncoderOutputs[0], textEncoderShape) &&
            getTensorElementCount(diffusion_.textEncoderOutputs[0], textEmbeddingCount);
        bool hasUnetTextShape = false;
        for (const auto& input : diffusion_.unetInputs) {
            if (strstr(getTensorName(input), "text_emb")) {
                hasUnetTextShape = getTensorDimensions(input, unetTextShape) &&
                    getTensorElementCount(input, unetTextEmbeddingCount);
                break;
            }
        }
        if (!hasTokenShape || !hasTextEncoderShape || !hasUnetTextShape ||
            textEncoderShape != unetTextShape || textEmbeddingCount != unetTextEmbeddingCount) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                "Incompatible QNN diffusion tensor shapes: tokens=%zu text_encoder=%zu unet_text_emb=%zu",
                tokenCount, textEmbeddingCount, unetTextEmbeddingCount);
            return false;
        }

        const bool isSd21 = (textEncoderShape.size() == 3 && textEncoderShape[2] == 1024);
        if (isSd21) {
            if (cfgScale <= 0.0f) {
                cfgScale = 4.0f;
            }
            if (!negativePrompt.empty() && cfgScale > 3.5f) {
                __android_log_print(ANDROID_LOG_INFO, TAG,
                    "IMG-01.2.4 Capping SD 2.1 CFG scale from %.1f to 3.5 due to active negative prompt", cfgScale);
                cfgScale = 3.5f;
            }
        } else {
            if (cfgScale <= 0.0f) cfgScale = (diffusion_.isSingleStep || diffusion_.isLcm) ? 1.0f : 7.5f;
        }

        const int32_t padToken = isSd21 ? 0 : 49407;
        std::vector<int32_t> condTokens = ClipFastTokenizer::getInstance().encodePrompt(prompt, tokenCount, padToken);
        std::vector<int32_t> uncondTokens = ClipFastTokenizer::getInstance().encodePrompt(negativePrompt, tokenCount, padToken);
        int activeTokenCount = 0;
        for (size_t i = 0; i < condTokens.size(); ++i) {
            if (condTokens[i] == 49407) {
                activeTokenCount = static_cast<int>(i + 1);
                break;
            }
        }
        if (activeTokenCount == 0) activeTokenCount = static_cast<int>(condTokens.size());
        if (condTokens.size() != tokenCount || uncondTokens.size() != tokenCount) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                "Tokenizer returned unexpected sequence sizes: conditional=%zu unconditional=%zu expected=%zu",
                condTokens.size(), uncondTokens.size(), tokenCount);
            return false;
        }
        {
            // IMG-01.2.4: log CLIP ids so phone A/B can confirm "a</w>"==320 etc.
            std::string tokDump;
            const size_t nShow = std::min(condTokens.size(), static_cast<size_t>(12));
            for (size_t i = 0; i < nShow; ++i) {
                if (i) tokDump += ',';
                tokDump += std::to_string(condTokens[i]);
            }
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "IMG-01.2.4 CLIP tokens (first %zu): [%s] pad=%d (expect a</w>=320)",
                nShow, tokDump.c_str(), padToken);
        }

        std::vector<uint16_t> condRawTextEmb(textEmbeddingCount);
        for (auto& in : diffusion_.textEncoderInputs) {
            setTensorClientBuf(in, condTokens.data(), condTokens.size() * sizeof(int32_t));
        }
        for (auto& out : diffusion_.textEncoderOutputs) {
            setTensorClientBuf(out, condRawTextEmb.data(), condRawTextEmb.size() * sizeof(uint16_t));
        }
        Qnn_ErrorHandle_t teErr = qnnGraphExecuteFn_(
            diffusion_.textEncoderGraph,
            diffusion_.textEncoderInputs.data(),
            diffusion_.textEncoderInputs.size(),
            diffusion_.textEncoderOutputs.data(),
            diffusion_.textEncoderOutputs.size(),
            nullptr, nullptr
        );
        if (teErr != QNN_SUCCESS) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN text_encoder (cond) failed: %llu", (unsigned long long)teErr);
            return false;
        }

        std::vector<uint16_t> uncondRawTextEmb(textEmbeddingCount);
        if (cfgScale > 1.0f) {
            for (auto& in : diffusion_.textEncoderInputs) {
                setTensorClientBuf(in, uncondTokens.data(), uncondTokens.size() * sizeof(int32_t));
            }
            for (auto& out : diffusion_.textEncoderOutputs) {
                setTensorClientBuf(out, uncondRawTextEmb.data(), uncondRawTextEmb.size() * sizeof(uint16_t));
            }
            Qnn_ErrorHandle_t uteErr = qnnGraphExecuteFn_(
                diffusion_.textEncoderGraph,
                diffusion_.textEncoderInputs.data(),
                diffusion_.textEncoderInputs.size(),
                diffusion_.textEncoderOutputs.data(),
                diffusion_.textEncoderOutputs.size(),
                nullptr, nullptr
            );
            if (uteErr != QNN_SUCCESS) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN text_encoder (uncond) failed: %llu", (unsigned long long)uteErr);
                return false;
            }
        }
        auto endTe = std::chrono::steady_clock::now();
        double teMs = std::chrono::duration<double, std::milli>(endTe - startTe).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN text_encoder completed in %.2f ms", teMs);

        // Convert text embeddings to UNet input quantization.
        // Metadata defaults = SD1.5 AI Hub w8a16; prefer live QNN tensor scale/offset.
        // QNN: float = (q + offset) * scale  with offset typically = -zero_point.
        float teOutScale = 0.0009303585393354297f;
        int32_t teOutOffset = -30063;
        float unetTextScale = 0.0009331560577265918f;
        int32_t unetTextOffset = -30103;
        for (const auto& out : diffusion_.textEncoderOutputs) {
            float s; int32_t o;
            if (getTensorScaleOffset(out, s, o)) { teOutScale = s; teOutOffset = o; break; }
        }
        for (const auto& in : diffusion_.unetInputs) {
            if (strstr(getTensorName(in), "text_emb")) {
                float s; int32_t o;
                if (getTensorScaleOffset(in, s, o)) { unetTextScale = s; unetTextOffset = o; }
                break;
            }
        }
        std::vector<float> condTextEmbFp32(unetTextEmbeddingCount);
        std::vector<float> uncondTextEmbFp32(unetTextEmbeddingCount);
        for (size_t i = 0; i < unetTextEmbeddingCount; ++i) {
            condTextEmbFp32[i] = (static_cast<int32_t>(condRawTextEmb[i]) + teOutOffset) * teOutScale;
            if (cfgScale > 1.0f) {
                uncondTextEmbFp32[i] = (static_cast<int32_t>(uncondRawTextEmb[i]) + teOutOffset) * teOutScale;
            }
        }

        if (isSd21) {
            apply_prompt_token_weighting(condTextEmbFp32.data(), activeTokenCount, 1.0f);
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "IMG-01.2.4 Applied prompt token weighting (1.0x) to %d active tokens", activeTokenCount);
        }

        std::vector<uint16_t> unetCondTextEmb(unetTextEmbeddingCount);
        std::vector<uint16_t> unetUncondTextEmb(unetTextEmbeddingCount);
        for (size_t i = 0; i < unetTextEmbeddingCount; ++i) {
            unetCondTextEmb[i] = quantizeScalarU16(condTextEmbFp32[i], unetTextScale, unetTextOffset);
            if (cfgScale > 1.0f) {
                unetUncondTextEmb[i] = quantizeScalarU16(uncondTextEmbFp32[i], unetTextScale, unetTextOffset);
            }
        }

        // ---------------------------------------------------------
        // Stage 2: UNet Denoising Loop
        // ---------------------------------------------------------
        auto startUnet = std::chrono::steady_clock::now();
        // IMG-01.2.4: resolve UNet quant params from tensor metadata (SD1.5 AI Hub fallbacks).
        // QNN offset = -zero_point. Legacy hardcoded path used zp with (q - zp)*scale.
        float timestepScale = 0.014770733192563057f;
        int32_t timestepOffset = 0;
        bool timestepQuantFromMeta = false;
        float latentInScale = 0.00024176308943424374f;
        int32_t latentInOffset = -33983;
        float unetOutScale = 0.0001881735515780747f;
        int32_t unetOutOffset = -32340;
        Qnn_DataType_t timestepDataType = QNN_DATATYPE_UNDEFINED;
        for (const auto& in : diffusion_.unetInputs) {
            const char* name = getTensorName(in);
            if (strstr(name, "timestep")) {
                timestepDataType = getTensorDataType(in);
                float s = 0.0f;
                int32_t o = 0;
                if (getTensorScaleOffset(in, s, o)) {
                    timestepScale = s;
                    timestepOffset = o;
                    timestepQuantFromMeta = true;
                }
            } else if (strstr(name, "latent")) {
                float s = 0.0f;
                int32_t o = 0;
                if (getTensorScaleOffset(in, s, o)) {
                    latentInScale = s;
                    latentInOffset = o;
                }
            }
        }
        for (const auto& out : diffusion_.unetOutputs) {
            float s = 0.0f;
            int32_t o = 0;
            if (getTensorScaleOffset(out, s, o)) {
                unetOutScale = s;
                unetOutOffset = o;
                break;
            }
        }
        // IMG-01.7: largest timestep the UNet input can carry; a quantized uint16 timestep saturates above it.
        int64_t maxTimestep = 999;
        if (timestepQuantFromMeta && timestepDataType == QNN_DATATYPE_UFIXED_POINT_16) {
            maxTimestep = std::min<int64_t>(999, static_cast<int64_t>(std::floor((65535.0f + static_cast<float>(timestepOffset)) * timestepScale)));
        }
        DPMSolverMultistepScheduler dpmScheduler;
        DdimScheduler ddimScheduler(steps);
        LcmScheduler lcmScheduler(steps, maxTimestep);
        std::vector<int64_t> timesteps;
        if (diffusion_.isLcm) {
            timesteps = lcmScheduler.timesteps;
        } else if (isSd21) {
            DPMSolverMultistepScheduler::Config dpmCfg;
            dpmCfg.prediction_type = DPMSolverMultistepScheduler::PredictionType::V_PREDICTION;
            dpmCfg.solver_order = 2;
            dpmCfg.max_timestep_clamp = 951;
            dpmCfg.enable_clamping = true;
            dpmCfg.clamp_min = -3.5f;
            dpmCfg.clamp_max = 3.5f;
            dpmScheduler = DPMSolverMultistepScheduler(dpmCfg);
            dpmScheduler.set_timesteps(steps, 64 * 64 * 4);
            timesteps = dpmScheduler.timesteps();
        } else {
            DdimSchedulerConfig schedulerConfig;
            ddimScheduler = DdimScheduler(steps, schedulerConfig);
            timesteps.assign(ddimScheduler.timesteps.begin(), ddimScheduler.timesteps.end());
        }

        {
            std::string tsDump;
            tsDump.reserve(static_cast<size_t>(steps) * 6);
            for (int i = 0; i < steps; ++i) {
                if (i) tsDump += ',';
                tsDump += std::to_string(timesteps[static_cast<size_t>(i)]);
            }
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "IMG-01.2.4 %s schedule steps=%d cfg=%.2f timestep_dtype=0x%04x timestep_scale=%.8g offset=%d meta=%d "
                "max_timestep=%lld latent_in_scale=%.8g latent_in_offset=%d unet_out_scale=%.8g unet_out_offset=%d timesteps=[%s]",
                diffusion_.isLcm ? "LCM" : isSd21 ? "DPM-Solver++ (2M)" : "DDIM",
                steps, cfgScale, static_cast<unsigned int>(timestepDataType),
                timestepScale, timestepOffset, timestepQuantFromMeta ? 1 : 0,
                static_cast<long long>(maxTimestep), latentInScale, latentInOffset, unetOutScale, unetOutOffset, tsDump.c_str());
        }

        // Initialize Gaussian noise latents
        uint64_t actualSeed = 0;
        if (seed > 0) {
            actualSeed = static_cast<uint64_t>(seed);
        } else {
            std::random_device rd;
            actualSeed = (static_cast<uint64_t>(rd()) << 32) ^ static_cast<uint64_t>(rd());
            if (actualSeed == 0) {
                actualSeed = static_cast<uint64_t>(std::chrono::high_resolution_clock::now().time_since_epoch().count());
            }
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "IMG-01.2.4 Initialized latent RNG with seed=%llu (requested=%lld)",
                            (unsigned long long)actualSeed, (long long)seed);
        std::mt19937_64 rng(actualSeed);
        std::normal_distribution<float> dist(0.0f, 1.0f);
        std::vector<float> sampleFp32(64 * 64 * 4);
        for (size_t i = 0; i < sampleFp32.size(); ++i) {
            sampleFp32[i] = dist(rng);
        }

        std::vector<uint16_t> latentUint16(64 * 64 * 4);
        std::vector<uint16_t> unetOutCond(64 * 64 * 4);
        std::vector<uint16_t> unetOutUncond(64 * 64 * 4);
        std::vector<float> noisePredCond(64 * 64 * 4);
        std::vector<float> noisePredCombined(64 * 64 * 4);
        std::vector<float> prevSample(64 * 64 * 4);

        std::vector<int32_t> timestepInt32Vec(64, 0);
        std::vector<int64_t> timestepInt64Vec(64, 0);
        std::vector<float> timestepFp32Vec(64, 0.0f);
        std::vector<uint16_t> timestepValVec(64, 0);

        for (int s = 0; s < steps; ++s) {
            int64_t t = timesteps[static_cast<size_t>(s)];
            std::fill(timestepInt32Vec.begin(), timestepInt32Vec.end(), static_cast<int32_t>(t));
            std::fill(timestepInt64Vec.begin(), timestepInt64Vec.end(), static_cast<int64_t>(t));
            std::fill(timestepFp32Vec.begin(), timestepFp32Vec.end(), static_cast<float>(t));
            uint16_t timestepVal = 0;
            if (timestepQuantFromMeta) {
                timestepVal = quantizeScalarU16(static_cast<float>(t), timestepScale, timestepOffset);
                // uint16 scale~0.01477 caps dequant at ~968; t=999/979 both saturate to 65535
                const float maxRep = (65535.0f + static_cast<float>(timestepOffset)) * timestepScale;
                if (static_cast<float>(t) > maxRep + 0.5f && s == 0) {
                    __android_log_print(ANDROID_LOG_WARN, TAG,
                        "IMG-01.2.4 timestep quant saturates: t=%lld > max_representable=%.2f (scale=%.8g) - early steps share q=65535",
                        static_cast<long long>(t), maxRep, timestepScale);
                }
            } else {
                timestepVal = static_cast<uint16_t>(t);
            }
            std::fill(timestepValVec.begin(), timestepValVec.end(), timestepVal);

            // Quantize current sample to UNet input latent (NHWC [1,64,64,4], elementwise-safe)
            for (size_t i = 0; i < sampleFp32.size(); ++i) {
                latentUint16[i] = quantizeScalarU16(sampleFp32[i], latentInScale, latentInOffset);
            }

            if (s == 0) {
                auto logStats = [](const char* name, const std::vector<float>& vec) {
                    float mn = vec[0], mx = vec[0];
                    double sum = 0.0;
                    for (float v : vec) { mn = std::min(mn, v); mx = std::max(mx, v); sum += v; }
                    double mean = sum / static_cast<double>(vec.size());
                    double sq = 0.0;
                    for (float v : vec) { double d = v - mean; sq += d * d; }
                    double stddev = std::sqrt(sq / static_cast<double>(vec.size()));
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "IMG-01.2.4 %s: min=%.4f max=%.4f mean=%.4f stddev=%.4f",
                        name, mn, mx, static_cast<float>(mean), static_cast<float>(stddev));
                };
                logStats("condTextEmbFp32", condTextEmbFp32);
                logStats("sampleFp32", sampleFp32);
            }

            // 1. Conditional UNet evaluation
            for (auto& in : diffusion_.unetInputs) {
                const char* tName = getTensorName(in);
                if (strstr(tName, "timestep")) {
                    Qnn_DataType_t dt = getTensorDataType(in);
                    if (dt == QNN_DATATYPE_INT_32 || (dt == QNN_DATATYPE_UNDEFINED && !timestepQuantFromMeta)) {
                        setTensorClientBuf(in, timestepInt32Vec.data(), sizeof(int32_t));
                    } else if (dt == QNN_DATATYPE_INT_64) {
                        setTensorClientBuf(in, timestepInt64Vec.data(), sizeof(int64_t));
                    } else if (dt == QNN_DATATYPE_FLOAT_32) {
                        setTensorClientBuf(in, timestepFp32Vec.data(), sizeof(float));
                    } else {
                        setTensorClientBuf(in, timestepValVec.data(), sizeof(uint16_t));
                    }
                } else if (strstr(tName, "latent")) {
                    setTensorClientBuf(in, latentUint16.data(), latentUint16.size() * sizeof(uint16_t));
                } else if (strstr(tName, "text_emb")) {
                    setTensorClientBuf(in, unetCondTextEmb.data(), unetCondTextEmb.size() * sizeof(uint16_t));
                }
            }
            if (s == 0) {
                for (size_t idx = 0; idx < diffusion_.unetInputs.size(); ++idx) {
                    const auto& in = diffusion_.unetInputs[idx];
                    const void* ptr = (in.version == QNN_TENSOR_VERSION_1) ? in.v1.clientBuf.data : in.v2.clientBuf.data;
                    uint32_t sz = (in.version == QNN_TENSOR_VERSION_1) ? in.v1.clientBuf.dataSize : in.v2.clientBuf.dataSize;
                    uint32_t id = (in.version == QNN_TENSOR_VERSION_1) ? in.v1.id : in.v2.id;
                    int32_t val0 = (sz >= 4 && ptr) ? *reinterpret_cast<const int32_t*>(ptr) : -1;
                    uint16_t uval0 = (sz >= 2 && ptr) ? *reinterpret_cast<const uint16_t*>(ptr) : 0;
                    std::vector<uint32_t> dims;
                    getTensorDimensions(in, dims);
                    std::string dimStr;
                    for (size_t d = 0; d < dims.size(); ++d) { if (d) dimStr += ','; dimStr += std::to_string(dims[d]); }
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "IMG-01.2.4 UNet input[%zu]: name='%s' id=%u ver=%d dt=0x%04x dims=[%s] ptr=%p size=%u val32=%d uval16=%u",
                        idx, getTensorName(in), id, in.version, static_cast<unsigned int>(getTensorDataType(in)),
                        dimStr.c_str(), ptr, sz, val0, uval0);
                }
            }
            for (auto& out : diffusion_.unetOutputs) {
                setTensorClientBuf(out, unetOutCond.data(), unetOutCond.size() * sizeof(uint16_t));
            }
            Qnn_ErrorHandle_t uErr = qnnGraphExecuteFn_(
                diffusion_.unetGraph,
                diffusion_.unetInputs.data(), diffusion_.unetInputs.size(),
                diffusion_.unetOutputs.data(), diffusion_.unetOutputs.size(),
                nullptr, nullptr
            );
            if (uErr != QNN_SUCCESS) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN UNet step %d (cond) failed: %llu", s, (unsigned long long)uErr);
                return false;
            }

            for (size_t i = 0; i < sampleFp32.size(); ++i) {
                noisePredCond[i] = (static_cast<int32_t>(unetOutCond[i]) + unetOutOffset) * unetOutScale;
            }

            // IMG-01.2.4 debug stage dump: exact quantized buffers handed to the UNet plus raw TE/UNet
            // outputs, for replay through the same context binary in the HTP simulator.
            // Gated: only when debug.bindx.sd_dump=1 (adb shell setprop debug.bindx.sd_dump 1).
            if (s == 0 && isStageDumpEnabled()) {
                const std::string dumpDir = "/sdcard/Android/data/org.bindx.runtime/files/";
                auto dumpRaw = [&](const char* name, const void* data, size_t bytes) {
                    std::ofstream f(dumpDir + name, std::ios::binary | std::ios::trunc);
                    if (f) f.write(reinterpret_cast<const char*>(data), static_cast<std::streamsize>(bytes));
                    __android_log_print(ANDROID_LOG_INFO, TAG, "IMG-01.2.4 stage dump %s bytes=%zu ok=%d",
                        name, bytes, f ? 1 : 0);
                };
                dumpRaw("te_out_raw_u16.raw", condRawTextEmb.data(), condRawTextEmb.size() * sizeof(uint16_t));
                dumpRaw("unet_in_text_emb_u16.raw", unetCondTextEmb.data(), unetCondTextEmb.size() * sizeof(uint16_t));
                dumpRaw("unet_in_latent_u16.raw", latentUint16.data(), latentUint16.size() * sizeof(uint16_t));
                dumpRaw("unet_in_timestep_i32.raw", timestepInt32Vec.data(), sizeof(int32_t));
                dumpRaw("unet_out_raw_u16.raw", unetOutCond.data(), unetOutCond.size() * sizeof(uint16_t));
                __android_log_print(ANDROID_LOG_INFO, TAG,
                    "IMG-01.2.4 stage dump quant: te_out scale=%.9g offset=%d unet_text scale=%.9g offset=%d "
                    "latent scale=%.9g offset=%d unet_out scale=%.9g offset=%d",
                    teOutScale, teOutOffset, unetTextScale, unetTextOffset,
                    latentInScale, latentInOffset, unetOutScale, unetOutOffset);
            }

            // 2. Unconditional UNet evaluation for CFG
            if (cfgScale > 1.0f) {
                for (auto& in : diffusion_.unetInputs) {
                    const char* tName = getTensorName(in);
                    if (strstr(tName, "text_emb")) {
                        setTensorClientBuf(in, unetUncondTextEmb.data(), unetUncondTextEmb.size() * sizeof(uint16_t));
                    }
                }
                for (auto& out : diffusion_.unetOutputs) {
                    setTensorClientBuf(out, unetOutUncond.data(), unetOutUncond.size() * sizeof(uint16_t));
                }
                Qnn_ErrorHandle_t uuErr = qnnGraphExecuteFn_(
                    diffusion_.unetGraph,
                    diffusion_.unetInputs.data(), diffusion_.unetInputs.size(),
                    diffusion_.unetOutputs.data(), diffusion_.unetOutputs.size(),
                    nullptr, nullptr
                );
                if (uuErr != QNN_SUCCESS) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN UNet step %d (uncond) failed: %llu", s, (unsigned long long)uuErr);
                    return false;
                }

                for (size_t i = 0; i < sampleFp32.size(); ++i) {
                    float noisePredUncond = (static_cast<int32_t>(unetOutUncond[i]) + unetOutOffset) * unetOutScale;
                    // standard CFG: eps = eps_u + scale * (eps_c - eps_u)
                    noisePredCombined[i] = noisePredUncond + cfgScale * (noisePredCond[i] - noisePredUncond);
                }
            } else {
                noisePredCombined = noisePredCond;
            }

            // Directive 1: 2D Fixed-Pattern Noise (FPN) Cancellation on v_out
            if (isSd21) {
                apply_fpn_cancellation(noisePredCombined.data(), 64, 64, 4, s);
            }

            if (s == 0) {
                auto logFloatStats = [](const char* label, const std::vector<float>& values) {
                    const auto bounds = std::minmax_element(values.begin(), values.end());
                    double sum = 0.0;
                    for (float value : values) sum += value;
                    const double mean = sum / static_cast<double>(values.size());
                    double squaredDeviation = 0.0;
                    for (float value : values) {
                        const double centered = static_cast<double>(value) - mean;
                        squaredDeviation += centered * centered;
                    }
                    const double standardDeviation = std::sqrt(squaredDeviation / static_cast<double>(values.size()));
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "IMG-01.1.1 %s step=1 min=%+.5g max=%+.5g mean=%+.5g stddev=%.5g",
                        label, *bounds.first, *bounds.second, mean, standardDeviation);
                };
                const auto rawBounds = std::minmax_element(unetOutCond.begin(), unetOutCond.end());
                double rawSum = 0.0;
                for (uint16_t value : unetOutCond) rawSum += value;
                const double rawMean = rawSum / static_cast<double>(unetOutCond.size());
                double rawSquaredDeviation = 0.0;
                for (uint16_t value : unetOutCond) {
                    const double centered = static_cast<double>(value) - rawMean;
                    rawSquaredDeviation += centered * centered;
                }
                const double rawStandardDeviation = std::sqrt(rawSquaredDeviation / static_cast<double>(unetOutCond.size()));
                __android_log_print(ANDROID_LOG_INFO, TAG,
                    "IMG-01.1.1 raw_unet_output step=1 dtype=0x%04x q_min=%u q_max=%u q_mean=%.5g q_stddev=%.5g",
                    static_cast<unsigned int>(getTensorDataType(diffusion_.unetOutputs[0])),
                    static_cast<unsigned int>(*rawBounds.first), static_cast<unsigned int>(*rawBounds.second),
                    rawMean, rawStandardDeviation);
                logFloatStats("model_output", noisePredCombined);
                const float alphaBar = isSd21 ? (dpmScheduler.alpha_t()[static_cast<size_t>(t)] * dpmScheduler.alpha_t()[static_cast<size_t>(t)])
                                              : diffusion_.isLcm ? lcmScheduler.alphasCumprod[static_cast<size_t>(t)]
                                   : ddimScheduler.alphasCumprod[static_cast<size_t>(t)];
                const float sqrtAlpha = std::sqrt(alphaBar);
                const float sqrtOneMinusAlpha = std::sqrt(1.0f - alphaBar);
                std::vector<float> predictedCleanEpsilon(sampleFp32.size());
                std::vector<float> predictedCleanVelocity(sampleFp32.size());
                for (size_t i = 0; i < sampleFp32.size(); ++i) {
                    predictedCleanEpsilon[i] = (sampleFp32[i] - sqrtOneMinusAlpha * noisePredCombined[i]) / sqrtAlpha;
                    predictedCleanVelocity[i] = sqrtAlpha * sampleFp32[i] - sqrtOneMinusAlpha * noisePredCombined[i];
                }
                __android_log_print(ANDROID_LOG_INFO, TAG,
                    "IMG-01.1.1 alpha_bar step=1 t=%lld value=%.8g", static_cast<long long>(t), alphaBar);
                logFloatStats("pred_x0_epsilon", predictedCleanEpsilon);
                logFloatStats("pred_x0_v", predictedCleanVelocity);
                std::ofstream fSample("/sdcard/Android/data/org.bindx.runtime/files/sample_dump.raw", std::ios::binary);
                if (fSample) fSample.write(reinterpret_cast<const char*>(sampleFp32.data()), sampleFp32.size() * sizeof(float));
                std::ofstream fNoise("/sdcard/Android/data/org.bindx.runtime/files/noise_dump.raw", std::ios::binary);
                if (fNoise) fNoise.write(reinterpret_cast<const char*>(noisePredCombined.data()), noisePredCombined.size() * sizeof(float));
            }

            // 3. Reverse step (DPM-Solver++ 2M for SD 2.1, DDIM for SD 1.5)
            if (diffusion_.isLcm) {
                std::vector<float> stepNoise(sampleFp32.size());
                for (float& v : stepNoise) v = dist(rng);
                lcmScheduler.step(static_cast<size_t>(s), sampleFp32.data(), noisePredCombined.data(), stepNoise.data(), sampleFp32.size());
            } else if (isSd21) {
                dpmScheduler.step(noisePredCombined.data(), t, sampleFp32.data(), sampleFp32.size());
            } else {
                std::vector<float> stepNoise;
                if (ddimScheduler.config.eta > 0.0f) {
                    stepNoise.resize(sampleFp32.size());
                    for (size_t i = 0; i < stepNoise.size(); ++i) {
                        stepNoise[i] = dist(rng);
                    }
                }
                ddimScheduler.step(s, sampleFp32.data(), noisePredCombined.data(), prevSample.data(), sampleFp32.size(),
                                   ddimScheduler.config.eta > 0.0f ? stepNoise.data() : nullptr);
                sampleFp32 = prevSample;
            }
            if (true) {
                const auto bounds = std::minmax_element(sampleFp32.begin(), sampleFp32.end());
                double sum = 0.0;
                for (float value : sampleFp32) sum += value;
                const double mean = sum / static_cast<double>(sampleFp32.size());
                double squaredDeviation = 0.0;
                for (float value : sampleFp32) {
                    const double centered = static_cast<double>(value) - mean;
                    squaredDeviation += centered * centered;
                }
                const double standardDeviation = std::sqrt(squaredDeviation / static_cast<double>(sampleFp32.size()));
                __android_log_print(ANDROID_LOG_INFO, TAG,
                    "IMG-01.1.1 latent step=%d/%d min=%+.5g max=%+.5g mean=%+.5g stddev=%.5g",
                    s + 1, steps, *bounds.first, *bounds.second, mean, standardDeviation);
            }

            // IMG-01.2.1: stream progress every step; decode preview sparsely (or every step if inspectAllSteps)
            if (progressCb) {
                const int interval = std::max(1, steps / 5);
                const bool wantPreview = inspectAllSteps
                    || ((s + 1) % interval == 0)
                    || (s == 0);
                // Skip duplicate of final VAE when not inspecting all (final decode still runs below)
                const bool doPreview = wantPreview && (inspectAllSteps || s < steps - 1);
                std::vector<uint8_t> previewRgba;
                const uint8_t* previewPtr = nullptr;
                size_t previewN = 0;
                if (doPreview) {
                    if (decodeLatentToRgba(sampleFp32, previewRgba, /*logStats=*/false)) {
                        previewPtr = previewRgba.data();
                        previewN = previewRgba.size();
                        __android_log_print(ANDROID_LOG_INFO, TAG,
                            "IMG-01.2.1 preview step=%d/%d inspectAll=%d", s + 1, steps, inspectAllSteps ? 1 : 0);
                    }
                }
                if (!progressCb(s, steps, previewPtr, previewN)) {
                    __android_log_print(ANDROID_LOG_WARN, TAG, "IMG-01.2.1 progress callback aborted at step %d", s);
                    return false;
                }
            }
        }

        auto endUnet = std::chrono::steady_clock::now();
        double unetMs = std::chrono::duration<double, std::milli>(endUnet - startUnet).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN UNet %d steps (CFG=%.1f) completed in %.2f ms", steps, cfgScale, unetMs);

        if (!debugLatentDumpPath.empty() && textEncoderShape.size() == 3 && textEncoderShape[2] == 1024) {
            std::ofstream latentDump(debugLatentDumpPath, std::ios::binary | std::ios::trunc);
            if (latentDump) {
                latentDump.write(
                    reinterpret_cast<const char*>(sampleFp32.data()),
                    static_cast<std::streamsize>(sampleFp32.size() * sizeof(float)));
                latentDump.flush();
                if (latentDump) {
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "IMG-01.1.1 wrote final FP32 latent dump (%zu bytes)",
                        sampleFp32.size() * sizeof(float));
                } else {
                    __android_log_print(ANDROID_LOG_WARN, TAG, "IMG-01.1.1 failed writing final FP32 latent dump");
                }
            } else {
                __android_log_print(ANDROID_LOG_WARN, TAG, "IMG-01.1.1 unable to open final FP32 latent dump path");
            }
        }

        // ---------------------------------------------------------
        // Stage 3: VAE Decoder Graph Execution (final delivery)
        // AI Hub VaeDecoderQuantizable already bakes latent/0.18215 — do not double-scale.
        // ---------------------------------------------------------
        auto startVae = std::chrono::steady_clock::now();
        if (!decodeLatentToRgba(sampleFp32, outRgba, /*logStats=*/true)) {
            return false;
        }
        auto endVae = std::chrono::steady_clock::now();
        double vaeMs = std::chrono::duration<double, std::milli>(endVae - startVae).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN VAE decoder completed in %.2f ms", vaeMs);

        auto endOverall = std::chrono::steady_clock::now();
        double totalMs = std::chrono::duration<double, std::milli>(endOverall - startOverall).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, ">>> QNN Diffusion Latency: text_enc=%.2fms unet=%.2fms vae=%.2fms TOTAL=%.2fms <<<",
                            teMs, unetMs, vaeMs, totalMs);
        return true;
    }
