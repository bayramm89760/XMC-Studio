cmake_minimum_required(VERSION 3.22.1)
project("xmcstudio" LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 1. Oboe Kütüphanesi
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/oboe ${CMAKE_CURRENT_BINARY_DIR}/oboe)

# LAME's LGPL-licensed MP3 encoder, pinned to 3.99.5.
set(LAME_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/lame-3.99.5)
add_library(xmc-lame STATIC
        ${LAME_DIR}/bitstream.c
        ${LAME_DIR}/fft.c
        ${LAME_DIR}/id3tag.c
        ${LAME_DIR}/mpglib_interface.c
        ${LAME_DIR}/presets.c
        ${LAME_DIR}/quantize.c
        ${LAME_DIR}/reservoir.c
        ${LAME_DIR}/tables.c
        ${LAME_DIR}/util.c
        ${LAME_DIR}/VbrTag.c
        ${LAME_DIR}/encoder.c
        ${LAME_DIR}/gain_analysis.c
        ${LAME_DIR}/lame.c
        ${LAME_DIR}/newmdct.c
        ${LAME_DIR}/psymodel.c
        ${LAME_DIR}/quantize_pvt.c
        ${LAME_DIR}/set_get.c
        ${LAME_DIR}/takehiro.c
        ${LAME_DIR}/vbrquantize.c
        ${LAME_DIR}/version.c
)
target_include_directories(xmc-lame PUBLIC ${LAME_DIR})
target_compile_options(xmc-lame PRIVATE -ffast-math)
target_compile_definitions(xmc-lame PRIVATE STDC_HEADERS HAVE_STDINT_H HAVE_INTTYPES_H)

# sfizz — SFZ sampler engine (BSD-3), static build, minimal features
set(SFIZZ_JACK OFF CACHE BOOL "" FORCE)
set(SFIZZ_RENDER OFF CACHE BOOL "" FORCE)
set(SFIZZ_BENCHMARKS OFF CACHE BOOL "" FORCE)
set(SFIZZ_TESTS OFF CACHE BOOL "" FORCE)
set(SFIZZ_DEMOS OFF CACHE BOOL "" FORCE)
set(SFIZZ_DEVTOOLS OFF CACHE BOOL "" FORCE)
set(SFIZZ_SHARED OFF CACHE BOOL "" FORCE)
set(SFIZZ_USE_SNDFILE OFF CACHE BOOL "" FORCE)
set(SFIZZ_GIT_SUBMODULE_CHECK OFF CACHE BOOL "" FORCE)
set(ENABLE_LTO OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/third_party/sfizz ${CMAKE_BINARY_DIR}/sfizz)

# 2. Ana Native Kütüphane
add_library(
        xmc-native
        SHARED
        audio_engine.cpp
        jni_bridge.cpp
        mp3_lame_jni.cpp
        oboe_test.cpp
)

target_include_directories(xmc-native PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${CMAKE_CURRENT_SOURCE_DIR}/oboe/include
)

target_link_libraries(
        xmc-native
        oboe
        xmc-lame
        sfizz::static
        android
        jnigraphics
        log
        OpenSLES
        m
)