# Embedded Wayland compositor: runs a libwayland-server compositor in-process so games launched
# through Wine's winewayland.drv present into it. See docs/WAYLAND-DISPLAY.md for the design and
# CREDITS.md for attribution. Protocol glue is pre-generated in generated/ so no host
# wayland-scanner is needed at build time.
add_library(wnwayland SHARED
        src/compositor.c
        src/vk_present.c
        src/effects_chain.c
        src/vk_loader.c
        src/sc_layer.c
        src/ahb_swapchain.c
        src/waylandcomp_jni.c
        src/desktop_ext.c
        src/wl_clipboard.c
        src/wl_text_input.c
        src/wl_toplevel_icon.c
        src/wl_color_mgmt.c
        src/hdr_compose.c
        src/blend_pass.c
        src/framegen_bridge.c
        src/framegen_jni.c
        generated/color-management-v1-protocol.c
        generated/xdg-shell-protocol.c
        generated/linux-dmabuf-v1-protocol.c
        generated/viewporter-protocol.c
        generated/desktop-v1-protocol.c
        generated/presentation-time-protocol.c
        generated/pointer-constraints-unstable-v1-protocol.c
        generated/relative-pointer-unstable-v1-protocol.c
        generated/wlr-data-control-unstable-v1-protocol.c
        generated/text-input-unstable-v3-protocol.c
        generated/xdg-toplevel-icon-v1-protocol.c
        generated/ahb-v1-protocol.c
)

target_include_directories(wnwayland PRIVATE
        generated
        prebuilt/include
        src
        # Committed SPIR-V of the screen-effect chain (src/effects_chain.c, src/hdr_compose.c).
        shaders
        ${CMAKE_CURRENT_SOURCE_DIR}/../adrenotools/include
)

if(TARGET wfg)
    target_sources(wnwayland PRIVATE src/framegen_engine_wfg.c)
    target_compile_definitions(wnwayland PRIVATE VK_USE_PLATFORM_ANDROID_KHR)
    target_link_libraries(wnwayland PRIVATE wfg)
else()
    target_sources(wnwayland PRIVATE src/framegen_engine_stub.c)
endif()

add_library(wayland-server SHARED IMPORTED)
set_target_properties(wayland-server PROPERTIES IMPORTED_LOCATION
        ${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/lib/libwayland-server.so)

# Vulkan is loaded at runtime through adrenotools (Turnip), never linked: the compositor needs the
# driver's dma-buf import path, which the system Adreno driver lacks.
target_link_libraries(wnwayland PRIVATE
        wayland-server
        adrenotools
        c++_shared
        dl
        log
        android
)

# AGP packages libraries produced by the external native build. Copy the imported server and its
# libffi dependency next to libwnwayland.so so their DT_NEEDED entries resolve without relying on
# app/src/main/jniLibs. libffi.so is the Android arm64 build bundled by Bannerlator.
add_custom_command(TARGET wnwayland POST_BUILD
        COMMAND ${CMAKE_COMMAND} -E make_directory "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
        COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/lib/libwayland-server.so"
        "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libwayland-server.so"
        COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/lib/libffi.so"
        "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libffi.so"
)
