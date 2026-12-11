# Vulkan for llama.cpp on Adreno (arm64 only), experimental, opt-in with -Pbindx.vulkan=true.
# INFRA-10 retired Vulkan for the image engine on Adreno 830 driver compiler bugs; this lane
# exists to test the MoE expert cache, which only runs on a GPU backend.
# Headers are fetched (the NDK ones are older than the ggml-vulkan sources need); the loader is
# the NDK libvulkan.so and the shader compiler is the NDK glslc.
include(FetchContent)
FetchContent_Declare(
    bindx_vulkan_headers
    URL https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/v1.4.309.tar.gz
    URL_HASH SHA256=437925ada160d86ed763d29dcb9318c1bb0d024d7deaf77bc7c170b8eb6b6f10
)
FetchContent_Declare(
    bindx_spirv_headers
    URL https://github.com/KhronosGroup/SPIRV-Headers/archive/refs/tags/vulkan-sdk-1.4.309.0.tar.gz
    URL_HASH SHA256=a96f8b4f2dfb18f7432e5c523e220ab0075372a9509e0c25fbff21c76af0de7c
)
FetchContent_GetProperties(bindx_vulkan_headers)
if(NOT bindx_vulkan_headers_POPULATED)
    FetchContent_Populate(bindx_vulkan_headers)
endif()
FetchContent_MakeAvailable(bindx_spirv_headers)

# ggml-vulkan calls find_package(SPIRV-Headers CONFIG REQUIRED). The target already exists from
# the subdirectory above, so point the lookup at an empty package config.
file(WRITE "${CMAKE_BINARY_DIR}/bindx_spirv_stub/SPIRV-HeadersConfig.cmake" "")
set(SPIRV-Headers_DIR "${CMAKE_BINARY_DIR}/bindx_spirv_stub" CACHE PATH "stub" FORCE)

set(_bindx_host_tag "${ANDROID_HOST_TAG}")
if(NOT _bindx_host_tag)
    set(_bindx_host_tag "windows-x86_64")
endif()
set(_bindx_ndk_prebuilt "${CMAKE_ANDROID_NDK}/toolchains/llvm/prebuilt/${_bindx_host_tag}")
set(Vulkan_INCLUDE_DIR "${bindx_vulkan_headers_SOURCE_DIR}/include" CACHE PATH "Vulkan headers" FORCE)
# The API 27 stub lacks the Vulkan 1.1 entry points ggml-vulkan links against; they exist on any device that runs this lane.
set(Vulkan_LIBRARY "${_bindx_ndk_prebuilt}/sysroot/usr/lib/aarch64-linux-android/28/libvulkan.so" CACHE FILEPATH "NDK libvulkan" FORCE)
find_program(BINDX_GLSLC glslc HINTS "${CMAKE_ANDROID_NDK}/shader-tools/${_bindx_host_tag}" NO_DEFAULT_PATH REQUIRED)
set(Vulkan_GLSLC_EXECUTABLE "${BINDX_GLSLC}" CACHE FILEPATH "NDK glslc" FORCE)
set(GGML_VULKAN ON CACHE BOOL "ggml Vulkan (Adreno)" FORCE)

# Host compiler for vulkan-shaders-gen: first gcc or clang on PATH (the MinGW build the repo
# already needs for host tools), with the NDK Ninja as its make program.
find_program(BINDX_HOST_C NAMES gcc clang NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(BINDX_HOST_CXX NAMES g++ clang++ NO_CMAKE_FIND_ROOT_PATH REQUIRED)
# configure_file copies these into a cmake script. A Windows path with backslashes is an invalid escape.
file(TO_CMAKE_PATH "${BINDX_HOST_C}" _bindx_host_c)
file(TO_CMAKE_PATH "${BINDX_HOST_CXX}" _bindx_host_cxx)
file(TO_CMAKE_PATH "${CMAKE_MAKE_PROGRAM}" _bindx_host_make)
configure_file("${CMAKE_CURRENT_LIST_DIR}/BindxVulkanHost.cmake.in" "${CMAKE_BINARY_DIR}/bindx-vulkan-host.cmake" @ONLY)
set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN "${CMAKE_BINARY_DIR}/bindx-vulkan-host.cmake" CACHE FILEPATH "host toolchain" FORCE)