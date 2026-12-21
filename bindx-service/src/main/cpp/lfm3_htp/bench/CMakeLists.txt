cmake_minimum_required(VERSION 3.22.2)
project(lfm3-htp-bench C CXX)

set(CMAKE_CXX_STANDARD 17)

add_executable(lfm3_htp_bench
    lfm3_htp_bench.cpp
    ${DSP_BUILD_DIR}/lfm3_htp_iface_stub.c
)

target_include_directories(lfm3_htp_bench PRIVATE
    ${DSP_BUILD_DIR}
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/incs
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/rpcmem/inc
)

target_link_libraries(lfm3_htp_bench PRIVATE dl log)
