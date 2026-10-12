// JNI entry for the CLIP BPE tokenizer shared by the QNN context-bin path and the ORT EPContext path.
#include <jni.h>
#include <string>
#include <vector>
#include "clip_tokenizer_fast.hpp"

extern "C" JNIEXPORT jintArray JNICALL
Java_org_bindx_runtime_engine_ClipTokenizer_encodeNative(JNIEnv* env, jobject /*thiz*/, jstring prompt, jint maxLen) {
    const char* chars = env->GetStringUTFChars(prompt, nullptr);
    std::string text = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(prompt, chars);
    std::vector<int32_t> ids = ClipFastTokenizer::getInstance().encodePrompt(text, static_cast<size_t>(maxLen), 49407);
    jintArray out = env->NewIntArray(static_cast<jsize>(ids.size()));
    env->SetIntArrayRegion(out, 0, static_cast<jsize>(ids.size()), reinterpret_cast<const jint*>(ids.data()));
    return out;
}
