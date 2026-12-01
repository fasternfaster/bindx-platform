# Patched `liblitertlm_jni.so` (`v0.19.1`)

Upstream `com.google.ai.edge.litertlm:litertlm-android:0.19.1` only accepts filesystem paths in `LiteRtLmJni.nativeCreateEngine`, which fails with `EACCES` on Android 11+ SAF `/proc/self/fd/N` paths when `MANAGE_EXTERNAL_STORAGE` is not held.

`litertlm-v0.19.1-saf-fd.patch` patches `google-ai-edge/LiteRT-LM` tag `v0.19.1` so `nativeCreateEngine` accepts `fd:<n>:<logical_name>`, duplicates the descriptor with `F_DUPFD_CLOEXEC`, wraps it in `litert::ScopedFile`, and passes it to `ModelAssets::Create`. It also switches Android's GPU accelerator target to `ml_drift_cl_gl_accelerator` (OpenCL + OpenGL) so `liblitertlm_jni.so` requires no non-system shared libraries.

## Rebuilding `arm64-v8a` and `x86_64` (Linux / WSL2)

```bash
git clone --depth 1 --branch v0.19.1 https://github.com/google-ai-edge/LiteRT-LM.git ~/litert-lm
cd ~/litert-lm
git lfs pull --include="prebuilt/**"
git apply /path/to/engine-litert/patches/litertlm-v0.19.1-saf-fd.patch

export ANDROID_NDK_HOME=/path/to/android-ndk-r27c
for cfg_abi in "android_arm64:arm64-v8a" "android_x86_64:x86_64"; do
  cfg="${cfg_abi%%:*}"
  abi="${cfg_abi##*:}"
  bazel build --config="$cfg" -c opt \
    --define=LITERT_LM_FST_CONSTRAINTS_DISABLED=1 \
    --linkopt=-Wl,-z,max-page-size=16384 \
    //kotlin/java/com/google/ai/edge/litertlm/jni:litertlm_jni
  cp -f bazel-bin/kotlin/java/com/google/ai/edge/litertlm/jni/liblitertlm_jni.so \
    /path/to/engine-litert/src/main/jniLibs/$abi/liblitertlm_jni.so
  "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
    /path/to/engine-litert/src/main/jniLibs/$abi/liblitertlm_jni.so
done
```
