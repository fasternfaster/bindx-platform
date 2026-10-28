cmake_minimum_required(VERSION 3.22.1)

project("bindx_native")

# libonnxruntime.so comes from the ONNX Runtime AARs via the Gradle extractOnnxRuntime task.
if(NOT BINDX_ORT_JNI_DIR OR NOT EXISTS "${BINDX_ORT_JNI_DIR}/${ANDROID_ABI}/libonnxruntime.so")
    message(FATAL_ERROR "libonnxruntime.so missing under BINDX_ORT_JNI_DIR=${BINDX_ORT_JNI_DIR}; build through Gradle (extractOnnxRuntime).")
endif()

set(LLAMA_STANDALONE OFF CACHE BOOL "llama standalone" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "llama tests" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "llama examples" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "llama tools" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "llama server" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "llama common" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "llama openssl" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "build shared" FORCE)

# Ensure native inference engine is heavily optimized (-O3) regardless of APK debug variant
add_compile_options(-O3 -DNDEBUG)

# Disable GGML_HEXAGON operator offload; pivot to full-graph QnnEngine
set(GGML_HEXAGON OFF CACHE BOOL "Disable hexagon operator offload" FORCE)

# 16KB page alignment for Android 15+ (S25 Ultra, Pixel 9, …).
set(GGML_OPENMP OFF CACHE BOOL "NDK libomp.so is 4KB-aligned; keep off for 16KB devices" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    add_link_options(-Wl,-z,max-page-size=16384)
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # Enable Arm KleidiAI optimized microkernels for CPU fallback
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "enable KleidiAI" FORCE)

    # CPU ISA for the llama.cpp CPU kernels. Without this the build is baseline armv8-a, so
    # the dotprod and i8mm (SMMLA) matmul kernels are compiled out. Snapdragon 8 Elite
    # (Oryon, ARMv9.2-A) has dotprod, fp16 and i8mm. loadModelNative checks AT_HWCAP before
    # loading, so a CPU without them gets a clear error instead of SIGILL.
    set(GGML_CPU_ARM_ARCH "armv8.6-a+fp16+dotprod+i8mm" CACHE STRING "ggml CPU arch for arm64" FORCE)

    # GPU: OpenCL on Adreno, loaded from the device's own libOpenCL.so at run time through
    # a dlopen shim (opencl/cl_dlopen_shim.cpp). Vulkan stays off (INFRA-10: Adreno 830
    # driver compiler bugs). Hexagon is not built here (see the GGML_HEXAGON note above).
    include(cmake/BindxOpenCL.cmake)
endif()

if(ANDROID_ABI STREQUAL "x86_64")
    # Enable AVX2 and FMA SIMD intrinsics for x86_64 emulator on modern host CPUs
    set(GGML_AVX2 ON CACHE BOOL "enable AVX2" FORCE)
    set(GGML_FMA ON CACHE BOOL "enable FMA" FORCE)
    set(GGML_F16C ON CACHE BOOL "enable F16C" FORCE)
    add_compile_options(-mavx2 -mfma -mf16c)
endif()

# Vision projectors (VIS-01.3). Standalone libmtmd: no llama tools, no ffmpeg video.
set(LLAMA_BUILD_MTMD ON CACHE BOOL "llama: build tools/mtmd" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "mtmd video" FORCE)

# llama-common is a static lib linked into libbindx_llama.so.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

add_subdirectory(llama.cpp)

find_library(
    log-lib
    log
)

find_library(
    dl-lib
    dl
)

# Target 1: bindx_llama (libbindx_llama.so)
add_library(
    bindx_llama
    SHARED
    llama_engine.cpp
)

target_include_directories(
    bindx_llama
    PRIVATE
    llama.cpp
    llama.cpp/common
    llama.cpp/include
    llama.cpp/ggml/include
    llama.cpp/tools/mtmd
)

target_link_libraries(
    bindx_llama
    PRIVATE
    mtmd
    llama-common
    llama
    ggml
    ${log-lib}
    ${dl-lib}
)

if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(bindx_llama PRIVATE -Wl,-z,max-page-size=16384)
endif()

# Lane 2 SIGPIPE mask (GAP-IPC-04 phase 1). No llama dependency.
add_library(
    bindx_ipc
    SHARED
    pipe_signal.cpp
)

target_link_libraries(
    bindx_ipc
    PRIVATE
    ${log-lib}
)

if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(bindx_ipc PRIVATE -Wl,-z,max-page-size=16384)
endif()

# Target 2: bindx_qnn (libbindx_qnn.so)
if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/qnn/include/QnnInterface.h")
    message(FATAL_ERROR
        "Qualcomm QNN headers are missing at qnn/include/QnnInterface.h. "
        "Copy them from the QAIRT SDK. See qnn/README.md.")
endif()
add_library(
    bindx_qnn
    SHARED
    qnn/qnn_engine.cpp
    qnn/clip_tokenizer_jni.cpp
)

target_include_directories(
    bindx_qnn
    PRIVATE
    qnn/include
)

target_link_libraries(
    bindx_qnn
    PRIVATE
    ${log-lib}
    ${dl-lib}
)

if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(bindx_qnn PRIVATE -Wl,-z,max-page-size=16384)
endif()

# Target 3: bindx_stt (libbindx_stt.so)
add_library(
    bindx_stt
    SHARED
    stt_jni.cpp
)

target_include_directories(
    bindx_stt
    PRIVATE
    sherpa-onnx/include
)

target_link_libraries(
    bindx_stt
    PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libsherpa-onnx-c-api.so
    ${BINDX_ORT_JNI_DIR}/${ANDROID_ABI}/libonnxruntime.so
    ${log-lib}
)

if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(bindx_stt PRIVATE -Wl,-z,max-page-size=16384)
endif()


# Isolated whisper.cpp JNI (.so). Must use whisper.cpp's own ggml
set(WHISPER_JNI_SRC ${CMAKE_CURRENT_SOURCE_DIR}/whisper_jni)
set(WHISPER_JNI_BIN ${CMAKE_BINARY_DIR}/whisper-jni-${ANDROID_ABI})
set(WHISPER_JNI_SO ${WHISPER_JNI_BIN}/libbindx_whisper.so)
add_custom_command(
    OUTPUT ${WHISPER_JNI_SO}
    COMMAND ${CMAKE_COMMAND}
        -G "${CMAKE_GENERATOR}"
        -S ${WHISPER_JNI_SRC}
        -B ${WHISPER_JNI_BIN}
        -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
        -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM}
        -DANDROID_NDK=${ANDROID_NDK}
        -DCMAKE_BUILD_TYPE=${CMAKE_BUILD_TYPE}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
        -DANDROID_STL=c++_static
    COMMAND ${CMAKE_COMMAND} --build ${WHISPER_JNI_BIN} --parallel 1 --config "${CMAKE_BUILD_TYPE}"
    COMMAND ${CMAKE_COMMAND} -E make_directory "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}"
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        ${WHISPER_JNI_SO}
        "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libbindx_whisper.so"
    DEPENDS
        ${CMAKE_CURRENT_SOURCE_DIR}/whisper_jni.cpp
        ${WHISPER_JNI_SRC}/CMakeLists.txt
    COMMENT "Building isolated libbindx_whisper.so"
    USES_TERMINAL
    VERBATIM
)
add_custom_target(bindx_whisper_so ALL DEPENDS ${WHISPER_JNI_SO})
add_dependencies(bindx_llama bindx_whisper_so)
add_dependencies(bindx_qnn bindx_whisper_so)

# Isolated stable-diffusion.cpp JNI (.so)
# BINDX_BUILD_SD defaults OFF: pause Vulkan SD + nested KleidiAI (Windows path-length).
# Re-enable via gradle.properties bindx.buildSd=true (passes -DBINDX_BUILD_SD=ON).
option(BINDX_BUILD_SD "Build isolated libbindx_sd.so (Vulkan stable-diffusion.cpp)" OFF)
if(BINDX_BUILD_SD)
    set(SD_JNI_SRC ${CMAKE_CURRENT_SOURCE_DIR}/sd_jni)
    set(SD_JNI_BIN ${CMAKE_BINARY_DIR}/sd-jni-${ANDROID_ABI})
    set(SD_JNI_SO ${SD_JNI_BIN}/libbindx_sd.so)
    add_custom_target(bindx_sd_so ALL
        COMMAND ${CMAKE_COMMAND}
            -G "${CMAKE_GENERATOR}"
            -S ${SD_JNI_SRC}
            -B ${SD_JNI_BIN}
            -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
            -DANDROID_ABI=${ANDROID_ABI}
            -DANDROID_PLATFORM=android-28
            -DANDROID_NDK=${ANDROID_NDK}
            -DCMAKE_BUILD_TYPE=${CMAKE_BUILD_TYPE}
            -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
            -DANDROID_STL=c++_static
        COMMAND ${CMAKE_COMMAND} --build ${SD_JNI_BIN} --parallel 4 --config "${CMAKE_BUILD_TYPE}"
        COMMAND ${CMAKE_COMMAND} -E make_directory "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}"
        COMMAND ${CMAKE_COMMAND} -E copy_if_different
            ${SD_JNI_SO}
            "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libbindx_sd.so"
        COMMENT "Building isolated libbindx_sd.so"
        USES_TERMINAL
        VERBATIM
    )
    add_dependencies(bindx_llama bindx_sd_so)
    add_dependencies(bindx_qnn bindx_sd_so)
else()
    message(STATUS "BINDX_BUILD_SD=OFF: skipping libbindx_sd.so (Vulkan SD / nested KleidiAI)")
endif()
