# BindX replacement for CMake's FindOpenCL, picked up through CMAKE_MODULE_PATH.
# ggml-opencl does find_package(OpenCL REQUIRED). Headers come from Khronos (fetched in
# BindxOpenCL.cmake) and the "library" is the dlopen shim target, not an ICD loader.
if(NOT BINDX_OPENCL_INCLUDE_DIR OR NOT TARGET bindx_cl_shim)
    message(FATAL_ERROR "FindOpenCL (BindX): include(cmake/BindxOpenCL.cmake) before add_subdirectory(llama.cpp).")
endif()
set(OpenCL_FOUND TRUE)
set(OpenCL_INCLUDE_DIR "${BINDX_OPENCL_INCLUDE_DIR}")
set(OpenCL_INCLUDE_DIRS "${BINDX_OPENCL_INCLUDE_DIR}")
set(OpenCL_LIBRARY bindx_cl_shim)
set(OpenCL_LIBRARIES bindx_cl_shim)