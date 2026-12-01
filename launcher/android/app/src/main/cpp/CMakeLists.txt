# SPDX-License-Identifier: GPL-3.0-only
# Native Moonlight streaming core for LULU Remote single-APK Android client.
# Builds moonlight-common-c (with mbedTLS crypto) + libopus + JNI bridge from source.

cmake_minimum_required(VERSION 3.22.1)
project(lulu_stream LANGUAGES C)

include(FetchContent)

set(FETCHCONTENT_UPDATES_DISCONNECTED ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# 1. mbedTLS (crypto backend for moonlight-common-c; official release tarball
#    includes pre-generated PSA/error tables so no Python/Jinja2 step is needed)
set(ENABLE_TESTING OFF CACHE BOOL "" FORCE)
set(ENABLE_PROGRAMS OFF CACHE BOOL "" FORCE)
set(MBEDTLS_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GEN_FILES OFF CACHE BOOL "" FORCE)
FetchContent_Declare(
    mbedtls
    URL https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.2/mbedtls-3.6.2.tar.bz2
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)

# 2. libopus (low-latency audio decoder)
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
FetchContent_Declare(
    opus
    GIT_REPOSITORY https://github.com/xiph/opus.git
    GIT_TAG v1.5.2
    GIT_SHALLOW TRUE
)

# 3. moonlight-common-c (includes enet and nanors submodules)
set(USE_MBEDTLS ON CACHE BOOL "" FORCE)
FetchContent_Declare(
    moonlight_common_c
    GIT_REPOSITORY https://github.com/moonlight-stream/moonlight-common-c.git
    GIT_TAG ff760406382ab819c1d371e954ac6a3de4f9984a
    GIT_SUBMODULES "enet;nanors"
)

FetchContent_MakeAvailable(mbedtls opus moonlight_common_c)

# moonlight-common-c uses -Werror; relax clang warnings that vary across NDK revisions.
if (TARGET moonlight-common-c)
    target_compile_options(moonlight-common-c PRIVATE -Wno-error)
    target_include_directories(moonlight-common-c PRIVATE ${mbedtls_SOURCE_DIR}/include)
endif()

add_library(
    lulu_stream
    SHARED
    lulu_stream_jni.c
)

target_compile_options(lulu_stream PRIVATE -Wall -Wextra -Wno-unused-parameter)

target_include_directories(
    lulu_stream
    PRIVATE
    ${moonlight_common_c_SOURCE_DIR}/src
    ${opus_SOURCE_DIR}/include
)

find_library(log-lib log)

target_link_libraries(
    lulu_stream
    PRIVATE
    moonlight-common-c
    mbedcrypto
    opus
    ${log-lib}
)
