#include <jni.h>

#include "pipe_signal.h"

JNIEXPORT jint JNI_OnLoad(JavaVM* /* vm */, void* /* reserved */) {
    bindx_ignore_sigpipe();
    __android_log_print(ANDROID_LOG_INFO, "BindXIpc", "SIGPIPE ignored");
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_worker_WorkerSignalMask_ignoreSigpipe(
    JNIEnv* /* env */,
    jclass /* clazz */
) {
    bindx_ignore_sigpipe();
}
