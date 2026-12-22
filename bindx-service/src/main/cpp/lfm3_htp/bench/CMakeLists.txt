cmake_minimum_required(VERSION 3.22.2)
project(lfm3-htp-bench C CXX)

set(CMAKE_CXX_STANDARD 17)

set(COMMON_INCS
    ${CMAKE_CURRENT_SOURCE_DIR}/../common
    ${DSP_BUILD_DIR}
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/incs
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/rpcmem/inc
)

add_executable(lfm3_htp_bench
    lfm3_htp_bench.cpp
    ${DSP_BUILD_DIR}/lfm3_htp_iface_stub.c
)
target_include_directories(lfm3_htp_bench PRIVATE ${COMMON_INCS})
target_link_libraries(lfm3_htp_bench PRIVATE dl log)

add_executable(lfm3_stage1_test
    lfm3_stage1_test.cpp
    ${DSP_BUILD_DIR}/lfm3_htp_iface_stub.c
)
target_include_directories(lfm3_stage1_test PRIVATE ${COMMON_INCS})
target_link_libraries(lfm3_stage1_test PRIVATE dl log)

add_executable(lfm3_stage2_test
    lfm3_stage2_test.cpp
    ${DSP_BUILD_DIR}/lfm3_htp_iface_stub.c
)
target_include_directories(lfm3_stage2_test PRIVATE ${COMMON_INCS})
target_link_libraries(lfm3_stage2_test PRIVATE dl log)
