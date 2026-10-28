// Link-time OpenCL entry points for the ggml-opencl backend, resolved from the device's
// own libOpenCL.so at load time (no Khronos ICD loader, no libOpenCL.so in the APK).
//
// Why: ggml-opencl links the cl* symbols directly. Linking a real libOpenCL.so would make
// libbindx_llama.so fail to load on devices without one, and packaging an ICD loader would
// shadow the vendor library. Each cl* symbol here is a 3-instruction trampoline through a
// pointer filled from dlopen("libOpenCL.so") (allowed on Android 12+ by the manifest's
// <uses-native-library android:name="libOpenCL.so">). When the vendor library is absent,
// every pointer targets bindx_cl_unavailable(), which returns CL_PLATFORM_NOT_FOUND_KHR, so
// ggml-opencl finds no platform and registers no GPU device. Nothing falls back silently:
// bindx_cl_vendor_loaded() and the "BINDX_CL" log lines say which case it is.
//
// arm64 only. The trampolines are AArch64 assembly.
#include <android/log.h>
#include <dlfcn.h>

#include <cstddef>

#define TAG "BindXOpenCL"

#if !defined(__aarch64__)
#error "cl_dlopen_shim.cpp is arm64-only; configure GGML_OPENCL for arm64-v8a only."
#endif

namespace {

constexpr long kClPlatformNotFoundKhr = -1001;

}  // namespace

extern "C" {

__attribute__((visibility("hidden"))) long bindx_cl_unavailable(void) {
    return kClPlatformNotFoundKhr;
}

#define BINDX_CL(name) \
    __attribute__((visibility("hidden"))) void* bindx_cl_ptr_##name = reinterpret_cast<void*>(bindx_cl_unavailable);
#include "cl_symbols.def"
#undef BINDX_CL

}  // extern "C"

#define BINDX_CL(name)                                                            \
    __asm__(".text\n"                                                             \
            ".p2align 2\n"                                                        \
            ".globl " #name "\n"                                                  \
            ".hidden " #name "\n"                                                 \
            ".type " #name ",%function\n" #name ":\n"                             \
            "    adrp x16, bindx_cl_ptr_" #name "\n"                              \
            "    ldr  x16, [x16, :lo12:bindx_cl_ptr_" #name "]\n"                 \
            "    br   x16\n"                                                      \
            ".size " #name ", .-" #name "\n");
#include "cl_symbols.def"
#undef BINDX_CL

static bool g_vendor_loaded = false;

extern "C" __attribute__((visibility("hidden"))) bool bindx_cl_vendor_loaded(void) {
    return g_vendor_loaded;
}

__attribute__((constructor)) static void bindx_cl_resolve(void) {
    void* handle = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (handle == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "BINDX_CL vendor libOpenCL.so not loadable: %s", dlerror());
        return;
    }
    size_t missing = 0;
#define BINDX_CL(name)                                                                        \
    if (void* sym = dlsym(handle, #name)) {                                                   \
        bindx_cl_ptr_##name = sym;                                                            \
    } else {                                                                                  \
        ++missing;                                                                            \
        __android_log_print(ANDROID_LOG_WARN, TAG, "BINDX_CL symbol missing in vendor lib: %s", #name); \
    }
#include "cl_symbols.def"
#undef BINDX_CL
    g_vendor_loaded = true;
    __android_log_print(ANDROID_LOG_INFO, TAG, "BINDX_CL vendor libOpenCL.so loaded, missing symbols=%zu", missing);
}