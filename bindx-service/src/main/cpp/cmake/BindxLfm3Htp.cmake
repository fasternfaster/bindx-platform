# Dedicated LFM3 + DFlash2 Hexagon HTP host library (arm64-v8a only).
# Links into libbindx_llama.so alongside bindx_ggml_hexagon; the DSP skel
# (liblfm3_htp_v79.so) is packaged in bindx-service/src/main/jniLibs/arm64-v8a/.

add_library(bindx_lfm3_htp STATIC
    ${CMAKE_CURRENT_SOURCE_DIR}/lfm3_htp/host/lfm3_htp_iface_stub.c
    ${CMAKE_CURRENT_SOURCE_DIR}/lfm3_htp/host/lfm3_htp_session.cpp
)

set_target_properties(bindx_lfm3_htp PROPERTIES POSITION_INDEPENDENT_CODE ON)

target_include_directories(bindx_lfm3_htp PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/lfm3_htp/common
    ${CMAKE_CURRENT_SOURCE_DIR}/lfm3_htp/host
    ${CMAKE_CURRENT_SOURCE_DIR}/hexagon
    ${CMAKE_CURRENT_SOURCE_DIR}/hexagon/incs
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/src/ggml-hexagon
)

target_include_directories(bindx_lfm3_htp SYSTEM PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/hexagon/incs/stddef
)

target_link_libraries(bindx_lfm3_htp PRIVATE
    bindx_ggml_hexagon
    log
    dl
)
