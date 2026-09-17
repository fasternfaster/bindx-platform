cmake_minimum_required(VERSION 3.22.1)

project("bindx_native")

set(LLAMA_STANDALONE OFF CACHE BOOL "llama standalone" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "llama tests" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "llama examples" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "llama tools" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "llama server" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "llama common" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "build shared" FORCE)

# Ensure native inference engine is heavily optimized (-O3) regardless of APK debug variant
add_compile_options(-O3 -DNDEBUG)

# 16KB page alignment for Android 15+ (S25 Ultra, Pixel 9, â€¦).
# Our .so files MUST use 0x4000 LOAD align or the device shows
# "16 KB page size compatibility" and Play will reject the bundle.
#
# This flag covers bindx_native + llama/ggml objects in THIS cmake graph.
# Isolated whisper is linked in whisper_jni/CMakeLists.txt (same flag).
# Transitive prebuilts are NOT covered. NDK libomp.so is 4KB-aligned and
# triggered the S25 "16 KB compatibility" warning â€” so OpenMP stays OFF.
# llama.cpp uses its own thread pool; do not re-enable GGML_OPENMP unless
# you ship a 16KB-aligned OpenMP runtime.
# Before shipping a new native dep, check EVERY arm64 .so:
#   llvm-readelf -l path/to/libfoo.so | findstr Align
# LOAD Align must be 0x4000, not 0x1000. If a prebuilt is 4KB, do not package it.
set(GGML_OPENMP OFF CACHE BOOL "NDK libomp.so is 4KB-aligned; keep off for 16KB devices" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    add_link_options(-Wl,-z,max-page-size=16384)
endif()

if(ANDROID_ABI STREQUAL "x86_64")
    # Enable AVX2 and FMA SIMD intrinsics for x86_64 emulator on modern host CPUs
    set(GGML_AVX2 ON CACHE BOOL "enable AVX2" FORCE)
    set(GGML_FMA ON CACHE BOOL "enable FMA" FORCE)
    set(GGML_F16C ON CACHE BOOL "enable F16C" FORCE)
    add_compile_options(-mavx2 -mfma -mf16c)
endif()

add_subdirectory(llama.cpp)


add_library(
    bindx_native
    SHARED
    native_engine.cpp
)

find_library(
    log-lib
    log
)

find_library(
    dl-lib
    dl
)

target_include_directories(
    bindx_native
    PRIVATE
    llama.cpp/include
    llama.cpp/ggml/include
)

target_link_libraries(
    bindx_native
    PRIVATE
    llama
    ggml
    ${log-lib}
    ${dl-lib}
)

# Isolated whisper.cpp JNI (.so). Must use whisper.cpp's own ggml â€” llama.cpp's
# ggml is too new (missing GGML_KQ_MASK_PAD). Nested cmake so target names
# do not collide. --parallel 1 avoids OOM alongside llama.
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
add_dependencies(bindx_native bindx_whisper_so)
