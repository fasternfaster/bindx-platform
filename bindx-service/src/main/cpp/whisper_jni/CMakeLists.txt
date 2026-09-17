# Isolated whisper.cpp JNI .so â€” own CMake so ggml targets do not collide with llama.cpp.
cmake_minimum_required(VERSION 3.22.1)
project(bindx_whisper C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(WHISPER_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../whisper.cpp)
set(GGML_CPU ON CACHE BOOL "" FORCE)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "static ggml into bindx_whisper" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)

include(FetchContent)
FetchContent_Declare(ggml SOURCE_DIR ${WHISPER_ROOT}/ggml)
FetchContent_MakeAvailable(ggml)

add_library(
    bindx_whisper
    SHARED
    ${CMAKE_CURRENT_SOURCE_DIR}/../whisper_jni.cpp
    ${WHISPER_ROOT}/src/whisper.cpp
)

target_compile_definitions(bindx_whisper PUBLIC GGML_USE_CPU)
target_include_directories(
    bindx_whisper
    PRIVATE
    ${WHISPER_ROOT}
    ${WHISPER_ROOT}/src
    ${WHISPER_ROOT}/include
    ${WHISPER_ROOT}/ggml/include
    ${WHISPER_ROOT}/ggml/src
    ${WHISPER_ROOT}/ggml/src/ggml-cpu
)

find_library(log-lib log)

# Keep JNI symbols default-visible; hide the rest via --exclude-libs.
target_compile_options(bindx_whisper PRIVATE -O3)
target_link_options(bindx_whisper PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)

# 16KB pages â€” see parent cpp/CMakeLists.txt. Do not drop this when adding sources.
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(bindx_whisper PRIVATE -Wl,-z,max-page-size=16384)
endif()

target_link_libraries(bindx_whisper PRIVATE ${log-lib} android ggml)
