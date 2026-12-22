cmake_minimum_required(VERSION 3.22.2)
project(lfm3-htp C CXX ASM)

set(GGML_HEX_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../llama.cpp/ggml/src/ggml-hexagon")
set(GGML_HTP_DIR "${GGML_HEX_DIR}/htp")

include_directories(
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/incs
    ${GGML_HEX_DIR}/../../include
    ${GGML_HEX_DIR}/..
    ${GGML_HEX_DIR}
    ${GGML_HTP_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/../common
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_BINARY_DIR})

if (CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
    set(QAIC_EXE "${HEXAGON_SDK_ROOT}/ipc/fastrpc/qaic/WinNT/qaic.exe")
else()
    set(QAIC_EXE "${HEXAGON_SDK_ROOT}/ipc/fastrpc/qaic/Ubuntu/qaic")
endif()

set(IDL_SKEL "${CMAKE_CURRENT_BINARY_DIR}/lfm3_htp_iface_skel.c")
set(IDL_STUB "${CMAKE_CURRENT_BINARY_DIR}/lfm3_htp_iface_stub.c")
set(IDL_HDR  "${CMAKE_CURRENT_BINARY_DIR}/lfm3_htp_iface.h")

add_custom_command(
    OUTPUT ${IDL_SKEL} ${IDL_STUB} ${IDL_HDR}
    COMMAND ${QAIC_EXE} -mdll -o ${CMAKE_CURRENT_BINARY_DIR}
        -I${HEXAGON_SDK_ROOT}/incs
        -I${HEXAGON_SDK_ROOT}/incs/stddef
        -I${HEXAGON_SDK_ROOT}/ipc/fastrpc/incs
        ${CMAKE_CURRENT_SOURCE_DIR}/lfm3_htp_iface.idl
    DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/lfm3_htp_iface.idl
    COMMENT "Generating FastRPC skel/stub/header from lfm3_htp_iface.idl"
    VERBATIM
)

set(HTP_LIB lfm3_htp_${DSP_VERSION})

add_library(${HTP_LIB} SHARED
    lfm3_htp_main.c
    lfm3_forward.c
    lfm3_dflash2.c
    ${IDL_SKEL}
    ${GGML_HTP_DIR}/work-queue.c
    ${GGML_HTP_DIR}/dma-queue.c
    ${GGML_HTP_DIR}/dma-proxy.c
    ${GGML_HTP_DIR}/hmx-queue.c
    ${GGML_HTP_DIR}/htp-tensor.c
    ${GGML_HTP_DIR}/matmul-ops.c
    ${GGML_HTP_DIR}/matmul-hmx-w8a8.c
    ${GGML_HTP_DIR}/matmul-hmx-f16.c
    ${GGML_HTP_DIR}/matmul-hvx.c
)

target_compile_definitions(${HTP_LIB} PRIVATE NDEBUG=1)

if (NOT Python3_EXECUTABLE)
    find_package(Python3 REQUIRED COMPONENTS Interpreter)
endif()

add_custom_command(TARGET ${HTP_LIB} POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E echo "Adding SWIV section $<TARGET_FILE_NAME:${HTP_LIB}>"
    COMMAND ${Python3_EXECUTABLE} ${GGML_HTP_DIR}/htp-swiv.py -i $<TARGET_FILE:${HTP_LIB}> -o $<TARGET_FILE:${HTP_LIB}>
    VERBATIM)
