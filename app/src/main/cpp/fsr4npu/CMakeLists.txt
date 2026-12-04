cmake_minimum_required(VERSION 3.22.1)

if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    project(WinlatorFsr4Npu LANGUAGES C)
endif()

add_library(VkLayer_winlator_fsr4_npu SHARED
    fsr4_layer.c
    fsr4_pipeline.c
    fsr412_lite.c
    fsr411_full_gpu.c
    fsr3_gpu.c
    sgsr2_gpu.c
    fsr4_qnn.c
)

target_include_directories(VkLayer_winlator_fsr4_npu PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

target_compile_features(VkLayer_winlator_fsr4_npu PRIVATE c_std_11)

target_compile_definitions(VkLayer_winlator_fsr4_npu PRIVATE
    VK_USE_PLATFORM_ANDROID_KHR=1
)

target_compile_options(VkLayer_winlator_fsr4_npu PRIVATE
    -O2
    -Wall
    -Wextra
    -Wno-unused-function
    -Wno-missing-field-initializers
    -fvisibility=hidden
)

# Entry points referenced by the negotiation callback must resolve to this
# layer, rather than an identically named symbol in the Vulkan loader.
target_link_options(VkLayer_winlator_fsr4_npu PRIVATE
    "LINKER:-Bsymbolic"
    "LINKER:--no-undefined"
)

target_link_libraries(VkLayer_winlator_fsr4_npu PRIVATE
    android
    log
    dl
    m
)
