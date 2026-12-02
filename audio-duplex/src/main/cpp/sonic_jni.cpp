#include <jni.h>
#include <cstdint>
#include <vector>
#include "sonic.h"

namespace {

jbyteArray drainAvailableToBytes(JNIEnv* env, sonicStream stream, int numChannels) {
    if (stream == nullptr || numChannels <= 0) {
        return env->NewByteArray(0);
    }
    const int availSamples = sonicSamplesAvailable(stream);
    if (availSamples <= 0) {
        return env->NewByteArray(0);
    }
    const size_t totalShorts = static_cast<size_t>(availSamples) * static_cast<size_t>(numChannels);
    std::vector<short> outBuf(totalShorts);
    const int readSamples = sonicReadShortFromStream(stream, outBuf.data(), availSamples);
    if (readSamples <= 0) {
        return env->NewByteArray(0);
    }
    const jsize outBytes = static_cast<jsize>(readSamples * numChannels * static_cast<int>(sizeof(short)));
    jbyteArray result = env->NewByteArray(outBytes);
    if (result == nullptr) {
        return nullptr;
    }
    env->SetByteArrayRegion(result, 0, outBytes, reinterpret_cast<const jbyte*>(outBuf.data()));
    return result;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_audio_duplex_SonicTimeStretcher_nativeCreate(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jint sampleRate,
    jint numChannels,
    jfloat speed
) {
    if (sampleRate <= 0 || numChannels <= 0) {
        return 0;
    }
    sonicStream stream = sonicCreateStream(sampleRate, numChannels);
    if (stream == nullptr) {
        return 0;
    }
    sonicSetSpeed(stream, speed);
    return reinterpret_cast<jlong>(stream);
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_audio_duplex_SonicTimeStretcher_nativeSetSpeed(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jlong handle,
    jfloat speed
) {
    auto* stream = reinterpret_cast<sonicStream>(handle);
    if (stream != nullptr) {
        sonicSetSpeed(stream, speed);
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_bindx_audio_duplex_SonicTimeStretcher_nativeWriteAndRead(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jbyteArray pcmBytes
) {
    auto* stream = reinterpret_cast<sonicStream>(handle);
    if (stream == nullptr || pcmBytes == nullptr) {
        return env->NewByteArray(0);
    }
    const jsize byteLen = env->GetArrayLength(pcmBytes);
    const int numChannels = sonicGetNumChannels(stream);
    const int frameBytes = numChannels * static_cast<int>(sizeof(short));
    if (byteLen < frameBytes || frameBytes <= 0) {
        return env->NewByteArray(0);
    }
    const int numSamples = byteLen / frameBytes;
    const jsize usableBytes = static_cast<jsize>(numSamples * frameBytes);
    std::vector<short> inBuf(static_cast<size_t>(numSamples) * static_cast<size_t>(numChannels));
    env->GetByteArrayRegion(pcmBytes, 0, usableBytes, reinterpret_cast<jbyte*>(inBuf.data()));
    if (env->ExceptionCheck()) {
        return nullptr;
    }
    if (sonicWriteShortToStream(stream, inBuf.data(), numSamples) == 0) {
        return env->NewByteArray(0);
    }
    return drainAvailableToBytes(env, stream, numChannels);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_bindx_audio_duplex_SonicTimeStretcher_nativeFlush(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle
) {
    auto* stream = reinterpret_cast<sonicStream>(handle);
    if (stream == nullptr) {
        return env->NewByteArray(0);
    }
    sonicFlushStream(stream);
    const int numChannels = sonicGetNumChannels(stream);
    return drainAvailableToBytes(env, stream, numChannels);
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_audio_duplex_SonicTimeStretcher_nativeDestroy(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jlong handle
) {
    auto* stream = reinterpret_cast<sonicStream>(handle);
    if (stream != nullptr) {
        sonicDestroyStream(stream);
    }
}
