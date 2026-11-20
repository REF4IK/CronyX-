# ----------------------------------------------------------------------------
# x11-rust
# Native X11 server (Rust). Replaces the Java XServer when the container opts in.
# ----------------------------------------------------------------------------

cmake_minimum_required(VERSION 3.22.1)

find_program(CARGO_EXECUTABLE cargo REQUIRED)

if(NOT CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "Rust x11 server currently supports arm64-v8a; got ${CMAKE_ANDROID_ARCH_ABI}")
endif()
if(NOT DEFINED ANDROID_NDK)
    message(FATAL_ERROR "ANDROID_NDK not defined; Rust x11 server must be built via Android Gradle/CMake")
endif()

set(X11RUST_TARGET "aarch64-linux-android")
if(DEFINED ANDROID_PLATFORM)
    string(REGEX REPLACE "^android-" "" X11RUST_ANDROID_API "${ANDROID_PLATFORM}")
elseif(DEFINED CMAKE_SYSTEM_VERSION)
    set(X11RUST_ANDROID_API "${CMAKE_SYSTEM_VERSION}")
else()
    set(X11RUST_ANDROID_API "26")
endif()

if(CMAKE_HOST_WIN32)
    set(X11RUST_NDK_HOST_TAG "windows-x86_64")
    set(X11RUST_LINKER_SUFFIX ".cmd")
    set(X11RUST_AR_SUFFIX ".exe")
elseif(CMAKE_HOST_APPLE)
    set(X11RUST_NDK_HOST_TAG "darwin-x86_64")
    set(X11RUST_LINKER_SUFFIX "")
    set(X11RUST_AR_SUFFIX "")
else()
    set(X11RUST_NDK_HOST_TAG "linux-x86_64")
    set(X11RUST_LINKER_SUFFIX "")
    set(X11RUST_AR_SUFFIX "")
endif()

set(X11RUST_RUST_DIR "${CMAKE_CURRENT_SOURCE_DIR}/rust")
file(GLOB_RECURSE X11RUST_RUST_SOURCES CONFIGURE_DEPENDS
    "${X11RUST_RUST_DIR}/src/*.rs")
set(X11RUST_RUST_BUILD_INPUTS
    "${X11RUST_RUST_DIR}/Cargo.toml"
    "${X11RUST_RUST_DIR}/Cargo.lock"
    ${X11RUST_RUST_SOURCES})
# Long/space-containing project path breaks clang temp files on Windows.
if(CMAKE_HOST_WIN32 AND DEFINED ENV{TEMP})
    file(TO_CMAKE_PATH "$ENV{TEMP}/x11-rust-target" X11RUST_RUST_TARGET_DIR)
else()
    set(X11RUST_RUST_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/rust-target")
endif()
set(X11RUST_RUST_LIB
    "${X11RUST_RUST_TARGET_DIR}/${X11RUST_TARGET}/release/libx11rust.so")
set(X11RUST_RUST_OUT "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libx11rust.so")
set(X11RUST_RUST_LINKER
    "${ANDROID_NDK}/toolchains/llvm/prebuilt/${X11RUST_NDK_HOST_TAG}/bin/${X11RUST_TARGET}${X11RUST_ANDROID_API}-clang${X11RUST_LINKER_SUFFIX}")

add_custom_command(
    OUTPUT "${X11RUST_RUST_OUT}"
    COMMAND "${CMAKE_COMMAND}" -E env
        "CARGO_TARGET_DIR=${X11RUST_RUST_TARGET_DIR}"
        "TMP=${X11RUST_RUST_TARGET_DIR}"
        "TEMP=${X11RUST_RUST_TARGET_DIR}"
        "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=${X11RUST_RUST_LINKER}"
        "CC_aarch64_linux_android=${X11RUST_RUST_LINKER}"
        "AR_aarch64_linux_android=${ANDROID_NDK}/toolchains/llvm/prebuilt/${X11RUST_NDK_HOST_TAG}/bin/llvm-ar${X11RUST_AR_SUFFIX}"
        "${CARGO_EXECUTABLE}" rustc --locked --release --target "${X11RUST_TARGET}" --lib --
        -Clink-arg=-Wl,-soname,libx11rust.so
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different
        "${X11RUST_RUST_LIB}"
        "${X11RUST_RUST_OUT}"
    WORKING_DIRECTORY "${X11RUST_RUST_DIR}"
    DEPENDS ${X11RUST_RUST_BUILD_INPUTS}
    COMMENT "Building Rust x11 server for ${X11RUST_TARGET}"
    VERBATIM
)

add_custom_target(x11rust_build ALL DEPENDS "${X11RUST_RUST_OUT}")
add_library(x11rust SHARED IMPORTED GLOBAL)
set_target_properties(x11rust PROPERTIES
    IMPORTED_LOCATION "${X11RUST_RUST_OUT}"
    IMPORTED_SONAME "libx11rust.so")
add_dependencies(x11rust x11rust_build)