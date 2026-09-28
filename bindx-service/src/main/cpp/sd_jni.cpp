#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include "stable-diffusion.h"

#define TAG "BindXSd"

static void sd_log_to_android(enum sd_log_level_t level, const char* text, void* /* data */) {
    if (!text) return;
    int android_level = ANDROID_LOG_INFO;
    switch (level) {
        case SD_LOG_DEBUG: android_level = ANDROID_LOG_DEBUG; break;
        case SD_LOG_VERBOSE: android_level = ANDROID_LOG_VERBOSE; break;
        case SD_LOG_INFO: android_level = ANDROID_LOG_INFO; break;
        case SD_LOG_WARN: android_level = ANDROID_LOG_WARN; break;
        case SD_LOG_ERROR: android_level = ANDROID_LOG_ERROR; break;
        default: android_level = ANDROID_LOG_INFO; break;
    }
    std::string s(text);
    while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) {
        s.pop_back();
    }
    if (!s.empty()) {
        __android_log_print(android_level, TAG, "[SD] %s", s.c_str());
    }
}

static void sd_progress_to_android(int step, int steps, float time, void* /* data */) {
    __android_log_print(ANDROID_LOG_INFO, TAG, "[SD Progress] step %d/%d (%.2fs)", step, steps, time);
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_StableDiffusionEngine_nativeInit(
    JNIEnv* env,
    jobject /* this */,
    jstring jmodel_path,
    jint n_threads
) {
    if (!jmodel_path) return 0;
    const char* path = env->GetStringUTFChars(jmodel_path, nullptr);
    if (!path) return 0;

    sd_set_log_callback(sd_log_to_android, nullptr);
    sd_set_progress_callback(sd_progress_to_android, nullptr);

    sd_ctx_params_t ctx_params;
    sd_ctx_params_init(&ctx_params);
    ctx_params.model_path = path;
    ctx_params.n_threads = (n_threads > 0) ? n_threads : 8;
    ctx_params.enable_mmap = true;
    ctx_params.backend = "vae=CPU";
    ctx_params.params_backend = "vae=CPU";

    __android_log_print(ANDROID_LOG_INFO, TAG, "new_sd_ctx path=%s threads=%d backend=%s",
                        path, ctx_params.n_threads, ctx_params.backend);
    sd_ctx_t* ctx = new_sd_ctx(&ctx_params);
    env->ReleaseStringUTFChars(jmodel_path, path);

    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "new_sd_ctx failed for %s", path);
        return 0;
    }
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_StableDiffusionEngine_nativeFree(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong ctx_ptr
) {
    auto* ctx = reinterpret_cast<sd_ctx_t*>(ctx_ptr);
    if (ctx) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "free_sd_ctx");
        free_sd_ctx(ctx);
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_bindx_runtime_engine_StableDiffusionEngine_nativeTxt2Img(
    JNIEnv* env,
    jobject /* this */,
    jlong ctx_ptr,
    jstring jprompt,
    jstring jneg_prompt,
    jint steps,
    jint width,
    jint height,
    jlong seed
) {
    auto* ctx = reinterpret_cast<sd_ctx_t*>(ctx_ptr);
    if (!ctx || !jprompt) return nullptr;

    const char* prompt = env->GetStringUTFChars(jprompt, nullptr);
    const char* neg_prompt = jneg_prompt ? env->GetStringUTFChars(jneg_prompt, nullptr) : "";

    sd_img_gen_params_t gen_params;
    sd_img_gen_params_init(&gen_params);
    gen_params.prompt = prompt;
    gen_params.negative_prompt = neg_prompt;
    gen_params.width = (width > 0) ? width : 512;
    gen_params.height = (height > 0) ? height : 512;
    gen_params.sample_params.sample_steps = (steps > 0) ? steps : 1;
    gen_params.sample_params.sample_method = EULER_SAMPLE_METHOD;
    gen_params.sample_params.guidance.txt_cfg = 1.0f; // Turbo distilled guidance
    gen_params.seed = (seed >= 0) ? seed : -1;
    gen_params.batch_count = 1;

    __android_log_print(ANDROID_LOG_INFO, TAG, "generate_image prompt='%s' steps=%d %dx%d",
                        prompt, gen_params.sample_params.sample_steps, gen_params.width, gen_params.height);

    sd_image_t* images_out = nullptr;
    int num_images_out = 0;
    bool ok = generate_image(ctx, &gen_params, &images_out, &num_images_out);

    env->ReleaseStringUTFChars(jprompt, prompt);
    if (jneg_prompt) env->ReleaseStringUTFChars(jneg_prompt, neg_prompt);

    if (!ok || !images_out || num_images_out == 0 || !images_out[0].data) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "generate_image failed");
        if (images_out) free_sd_images(images_out, num_images_out);
        return nullptr;
    }

    uint32_t w = images_out[0].width;
    uint32_t h = images_out[0].height;
    uint32_t ch = images_out[0].channel;
    uint8_t* src = images_out[0].data;

    // Convert to RGBA (4 bytes per pixel)
    jsize rgba_len = w * h * 4;
    jbyteArray result = env->NewByteArray(rgba_len);
    if (!result) {
        free_sd_images(images_out, num_images_out);
        return nullptr;
    }

    std::vector<uint8_t> rgba_buf(rgba_len);
    for (uint32_t i = 0; i < w * h; ++i) {
        if (ch == 3) {
            rgba_buf[i * 4 + 0] = src[i * 3 + 0]; // R
            rgba_buf[i * 4 + 1] = src[i * 3 + 1]; // G
            rgba_buf[i * 4 + 2] = src[i * 3 + 2]; // B
            rgba_buf[i * 4 + 3] = 255;            // A
        } else if (ch == 4) {
            rgba_buf[i * 4 + 0] = src[i * 4 + 0];
            rgba_buf[i * 4 + 1] = src[i * 4 + 1];
            rgba_buf[i * 4 + 2] = src[i * 4 + 2];
            rgba_buf[i * 4 + 3] = src[i * 4 + 3];
        }
    }

    env->SetByteArrayRegion(result, 0, rgba_len, reinterpret_cast<jbyte*>(rgba_buf.data()));
    free_sd_images(images_out, num_images_out);
    return result;
}
