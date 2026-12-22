cmake_minimum_required(VERSION 3.22.1)

project("bindx_native")

# Every path this build reads that is not in git is declared in native_prerequisites.json
# and verified before any dependency is configured, so a missing or stale prerequisite
# names itself, its provenance class, and the command that supplies it.
include(cmake/BindxNativePrerequisites.cmake)
bindx_check_native_prerequisites()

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
    include(cmake/BindxHexagon.cmake)
    include(cmake/BindxLfm3Htp.cmake)
    if(BINDX_VULKAN)
        include(cmake/BindxVulkan.cmake)
    endif()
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
    $<$<STREQUAL:${ANDROID_ABI},arm64-v8a>:${CMAKE_CURRENT_SOURCE_DIR}/lfm3_htp/host>
)

target_link_libraries(
    bindx_llama
    PRIVATE
    mtmd
    llama-common
    llama
    ggml
    $<$<STREQUAL:${ANDROID_ABI},arm64-v8a>:bindx_ggml_hexagon>
    $<$<STREQUAL:${ANDROID_ABI},arm64-v8a>:bindx_lfm3_htp>
    ${log-lib}
    ${dl-lib}
)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(bindx_llama PRIVATE BINDX_GGML_HEXAGON=1 BINDX_LFM3_HTP=1)
endif()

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
    ${BINDX_ORT_HEADERS_DIR}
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


# Isolated whisper.cpp JNI (.so). Must use whisper.cpp's own ggml.
#
# This is a class-3 build output (docs/spec/SPEC_INFRA.md#req-infra-12): it is written
# under the build directory and packaged through a Gradle jniLibs srcDir. It is never
# copied into src/main/jniLibs/, because the build also reads that directory as a
# link-time input (bindx_stt links the Sherpa prebuilt there by path). One directory
# being input and output on the same run is how a stale file decides what ships.
set(WHISPER_JNI_SRC ${CMAKE_CURRENT_SOURCE_DIR}/whisper_jni)
set(WHISPER_JNI_BIN ${CMAKE_BINARY_DIR}/whisper-jni-${ANDROID_ABI})
set(WHISPER_JNI_SO ${WHISPER_JNI_BIN}/libbindx_whisper.so)
if(NOT BINDX_JNILIBS_OUT)
    set(BINDX_JNILIBS_OUT ${CMAKE_BINARY_DIR}/bindx-jniLibs)
endif()

# The nested project compiles whisper.cpp's own sources, so the outer command has to see
# them too. Measured 2026-11-13 with only whisper_jni.cpp and its CMakeLists declared:
# touching whisper.cpp/src/whisper.cpp ran neither the nested build nor the copy, and
# assembleDebug reported success while packaging an 85-minute-old libbindx_whisper.so.
file(GLOB_RECURSE BINDX_WHISPER_INPUTS CONFIGURE_DEPENDS
    ${CMAKE_CURRENT_SOURCE_DIR}/whisper_jni.cpp
    ${WHISPER_JNI_SRC}/*
    ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp/src/*
    ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp/include/*
    ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp/ggml/src/*
    ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp/ggml/include/*)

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
    COMMAND ${CMAKE_COMMAND} -E make_directory "${BINDX_JNILIBS_OUT}/${ANDROID_ABI}"
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        ${WHISPER_JNI_SO}
        "${BINDX_JNILIBS_OUT}/${ANDROID_ABI}/libbindx_whisper.so"
    BYPRODUCTS ${BINDX_JNILIBS_OUT}/${ANDROID_ABI}/libbindx_whisper.so
    DEPENDS
        ${BINDX_WHISPER_INPUTS}
    COMMENT "Building isolated libbindx_whisper.so"
    USES_TERMINAL
    VERBATIM
)
add_custom_target(bindx_whisper_so ALL DEPENDS ${WHISPER_JNI_SO})
add_dependencies(bindx_llama bindx_whisper_so)
add_dependencies(bindx_qnn bindx_whisper_so)

