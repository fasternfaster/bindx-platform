cmake_minimum_required(VERSION 3.22.1)

project("bindx_sonic")

add_compile_options(-O3 -DNDEBUG)

find_library(
    log-lib
    log
)

add_library(
    bindx_sonic
    SHARED
    sonic/sonic.c
    sonic_jni.cpp
)

target_include_directories(
    bindx_sonic
    PRIVATE
    sonic
)

target_link_libraries(
    bindx_sonic
    PRIVATE
    ${log-lib}
)

if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(bindx_sonic PRIVATE -Wl,-z,max-page-size=16384)
endif()
