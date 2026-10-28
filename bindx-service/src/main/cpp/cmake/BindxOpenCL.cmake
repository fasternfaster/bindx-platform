# OpenCL for llama.cpp on Adreno (arm64 only): Khronos headers + the dlopen shim.
include(FetchContent)
FetchContent_Declare(
    bindx_opencl_headers
    URL https://github.com/KhronosGroup/OpenCL-Headers/archive/refs/tags/v2024.10.24.tar.gz
    URL_HASH SHA256=159f2a550592bae49859fee83d372acd152328fdf95c0dcd8b9409f8fad5db93
)
FetchContent_GetProperties(bindx_opencl_headers)
if(NOT bindx_opencl_headers_POPULATED)
    FetchContent_Populate(bindx_opencl_headers)
endif()
set(BINDX_OPENCL_INCLUDE_DIR "${bindx_opencl_headers_SOURCE_DIR}" CACHE INTERNAL "OpenCL headers")

add_library(bindx_cl_shim STATIC ${CMAKE_CURRENT_SOURCE_DIR}/opencl/cl_dlopen_shim.cpp)
target_include_directories(bindx_cl_shim PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/opencl)
target_link_libraries(bindx_cl_shim PRIVATE ${CMAKE_DL_LIBS} log)
set_target_properties(bindx_cl_shim PROPERTIES POSITION_INDEPENDENT_CODE ON)

list(PREPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_SOURCE_DIR}/cmake")
set(GGML_OPENCL ON CACHE BOOL "ggml OpenCL (Adreno)" FORCE)
set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "embed OpenCL kernels" FORCE)
set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "Adreno matmul kernels" FORCE)