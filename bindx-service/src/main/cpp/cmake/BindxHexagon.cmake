# Hexagon NPU backend for llama.cpp on Snapdragon (arm64-v8a only).
# Compiles ggml-hexagon host library + QAIC-generated FastRPC stub into a static lib
# linked into libbindx_llama.so; the DSP skel (libggml-htp-v79.so) is packaged in jniLibs.

add_library(bindx_ggml_hexagon STATIC
    ${CMAKE_CURRENT_SOURCE_DIR}/hexagon/htp_iface_stub.c
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/ggml-hexagon.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/htp-kparams.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/htp-opnode.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/htp-fusion.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/htp-lower.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/htp-repack.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/htp-drv.cpp
)

set_target_properties(bindx_ggml_hexagon PROPERTIES POSITION_INDEPENDENT_CODE ON)

target_include_directories(bindx_ggml_hexagon PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/hexagon
    ${CMAKE_CURRENT_SOURCE_DIR}/hexagon/incs
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon/htp
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/include
)

target_include_directories(bindx_ggml_hexagon SYSTEM PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/hexagon/incs/stddef
)

target_link_libraries(bindx_ggml_hexagon PRIVATE
    ggml-base
    log
    dl
)
