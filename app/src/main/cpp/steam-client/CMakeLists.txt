# ----------------------------------------------------------------------------
# steam-client
# Rust native Steam protocol client.
# ----------------------------------------------------------------------------

cmake_minimum_required(VERSION 3.22.1)

set(STEAM_CLIENT_VERSION_MAJOR 0)
set(STEAM_CLIENT_VERSION_MINOR 1)
set(STEAM_CLIENT_VERSION_PATCH 0)
set(STEAM_CLIENT_VERSION_STRING
    "${STEAM_CLIENT_VERSION_MAJOR}.${STEAM_CLIENT_VERSION_MINOR}.${STEAM_CLIENT_VERSION_PATCH}")

find_program(CARGO_EXECUTABLE cargo REQUIRED)

if(NOT CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "Rust steam-client currently supports arm64-v8a; got ${CMAKE_ANDROID_ARCH_ABI}")
endif()
if(NOT DEFINED ANDROID_NDK)
    message(FATAL_ERROR "ANDROID_NDK not defined; Rust steam-client must be built via Android Gradle/CMake")
endif()

set(STEAM_CLIENT_RUST_TARGET "aarch64-linux-android")
if(DEFINED ANDROID_PLATFORM)
    string(REGEX REPLACE "^android-" "" STEAM_CLIENT_ANDROID_API "${ANDROID_PLATFORM}")
elseif(DEFINED CMAKE_SYSTEM_VERSION)
    set(STEAM_CLIENT_ANDROID_API "${CMAKE_SYSTEM_VERSION}")
else()
    set(STEAM_CLIENT_ANDROID_API "26")
endif()

if(CMAKE_HOST_WIN32)
    set(STEAM_CLIENT_NDK_HOST_TAG "windows-x86_64")
    set(STEAM_CLIENT_LINKER_SUFFIX ".cmd")
    set(STEAM_CLIENT_AR_SUFFIX ".exe")
elseif(CMAKE_HOST_APPLE)
    set(STEAM_CLIENT_NDK_HOST_TAG "darwin-x86_64")
    set(STEAM_CLIENT_LINKER_SUFFIX "")
    set(STEAM_CLIENT_AR_SUFFIX "")
else()
    set(STEAM_CLIENT_NDK_HOST_TAG "linux-x86_64")
    set(STEAM_CLIENT_LINKER_SUFFIX "")
    set(STEAM_CLIENT_AR_SUFFIX "")
endif()

set(STEAM_CLIENT_RUST_DIR "${CMAKE_CURRENT_SOURCE_DIR}/rust")
file(GLOB_RECURSE STEAM_CLIENT_RUST_SOURCES CONFIGURE_DEPENDS
    "${STEAM_CLIENT_RUST_DIR}/src/*.rs")
set(STEAM_CLIENT_RUST_BUILD_INPUTS
    "${STEAM_CLIENT_RUST_DIR}/Cargo.toml"
    "${STEAM_CLIENT_RUST_DIR}/Cargo.lock"
    ${STEAM_CLIENT_RUST_SOURCES})
# Keep cargo's target tree outside the (long, space-containing) project path:
# clang on Windows fails to create temp files for ring's assembly otherwise.
if(CMAKE_HOST_WIN32 AND DEFINED ENV{TEMP})
    file(TO_CMAKE_PATH "$ENV{TEMP}/steam-client-target" STEAM_CLIENT_RUST_TARGET_DIR)
else()
    set(STEAM_CLIENT_RUST_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/rust-target")
endif()
set(STEAM_CLIENT_RUST_LIB
    "${STEAM_CLIENT_RUST_TARGET_DIR}/${STEAM_CLIENT_RUST_TARGET}/release/libsteam.so")
set(STEAM_CLIENT_RUST_OUT "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libsteam.so")
set(STEAM_CLIENT_RUST_LINKER
    "${ANDROID_NDK}/toolchains/llvm/prebuilt/${STEAM_CLIENT_NDK_HOST_TAG}/bin/${STEAM_CLIENT_RUST_TARGET}${STEAM_CLIENT_ANDROID_API}-clang${STEAM_CLIENT_LINKER_SUFFIX}")

add_custom_command(
    OUTPUT "${STEAM_CLIENT_RUST_OUT}"
    COMMAND "${CMAKE_COMMAND}" -E env
        "CARGO_TARGET_DIR=${STEAM_CLIENT_RUST_TARGET_DIR}"
        "TMP=${STEAM_CLIENT_RUST_TARGET_DIR}"
        "TEMP=${STEAM_CLIENT_RUST_TARGET_DIR}"
        "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=${STEAM_CLIENT_RUST_LINKER}"
        "CC_aarch64_linux_android=${STEAM_CLIENT_RUST_LINKER}"
        "AR_aarch64_linux_android=${ANDROID_NDK}/toolchains/llvm/prebuilt/${STEAM_CLIENT_NDK_HOST_TAG}/bin/llvm-ar${STEAM_CLIENT_AR_SUFFIX}"
        "${CARGO_EXECUTABLE}" rustc --locked --release --target "${STEAM_CLIENT_RUST_TARGET}" --lib --
        -Clink-arg=-Wl,-soname,libsteam.so
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different
        "${STEAM_CLIENT_RUST_LIB}"
        "${STEAM_CLIENT_RUST_OUT}"
    WORKING_DIRECTORY "${STEAM_CLIENT_RUST_DIR}"
    DEPENDS ${STEAM_CLIENT_RUST_BUILD_INPUTS}
    COMMENT "Building Rust steam-client for ${STEAM_CLIENT_RUST_TARGET}"
    VERBATIM
)

add_custom_target(steam_client_rust_build DEPENDS "${STEAM_CLIENT_RUST_OUT}")
add_library(steam SHARED IMPORTED GLOBAL)
set_target_properties(steam PROPERTIES
    IMPORTED_LOCATION "${STEAM_CLIENT_RUST_OUT}"
    IMPORTED_SONAME "libsteam.so")
add_dependencies(steam steam_client_rust_build)
