cmake_minimum_required(VERSION 3.22.1)
project(bindx_sd C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(SD_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../stable-diffusion.cpp)

set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(SD_WEBP OFF CACHE BOOL "" FORCE)
set(SD_WEBM OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

# Ensure 16KB page alignment on Android 15 / S25 devices
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    add_link_options(-Wl,-z,max-page-size=16384)
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
    set(SD_VULKAN ON CACHE BOOL "" FORCE)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
    set(HOST_C_COMPILER "C:/Users/levst/AppData/Local/Microsoft/WinGet/Packages/MartinStorsjo.LLVM-MinGW.UCRT_Microsoft.Winget.Source_8wekyb3d8bbwe/llvm-mingw-20260616-ucrt-x86_64/bin/clang.exe" CACHE FILEPATH "" FORCE)
    set(HOST_CXX_COMPILER "C:/Users/levst/AppData/Local/Microsoft/WinGet/Packages/MartinStorsjo.LLVM-MinGW.UCRT_Microsoft.Winget.Source_8wekyb3d8bbwe/llvm-mingw-20260616-ucrt-x86_64/bin/clang++.exe" CACHE FILEPATH "" FORCE)
else()
    set(SD_VULKAN OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
endif()

add_subdirectory(${SD_ROOT} ${CMAKE_CURRENT_BINARY_DIR}/sd_build)

add_library(
    bindx_sd
    SHARED
    ${CMAKE_CURRENT_SOURCE_DIR}/../sd_jni.cpp
)

target_include_directories(
    bindx_sd
    PRIVATE
    ${SD_ROOT}/include
)

find_library(log-lib log)

target_compile_options(bindx_sd PRIVATE -O3)
target_link_options(bindx_sd PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)

if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(bindx_sd PRIVATE -Wl,-z,max-page-size=16384)
endif()

target_link_libraries(bindx_sd PRIVATE ${log-lib} stable-diffusion)
