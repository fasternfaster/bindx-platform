cmake_minimum_required(VERSION 3.22.1)
project("bindx_tensorfold_jni")

add_library(
    bindx_tensorfold_jni
    SHARED
    tensorfold_jni.cpp
)

find_library(log-lib log)

target_link_libraries(
    bindx_tensorfold_jni
    dl
    ${log-lib}
)

target_link_options(
    bindx_tensorfold_jni
    PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
