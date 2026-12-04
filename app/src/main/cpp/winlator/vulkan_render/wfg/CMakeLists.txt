set(WFG_SHADER_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/include/shaders")
set(WFG_SHADER_OUTPUT_DIR "${CMAKE_CURRENT_BINARY_DIR}/shaders")
set(WFG_SHADER_CONVERTER "${CMAKE_CURRENT_SOURCE_DIR}/bin2c.cmake")

if(NOT GLSLANG_VALIDATOR)
    message(FATAL_ERROR "WFG requires the glslangValidator configured by the native build")
endif()

file(GLOB WFG_SHADER_SOURCES CONFIGURE_DEPENDS "${WFG_SHADER_SOURCE_DIR}/*.comp")
if(NOT WFG_SHADER_SOURCES)
    message(FATAL_ERROR "No WFG compute shaders found in ${WFG_SHADER_SOURCE_DIR}")
endif()

file(MAKE_DIRECTORY "${WFG_SHADER_OUTPUT_DIR}")
set(WFG_SHADER_HEADERS)
foreach(shader IN LISTS WFG_SHADER_SOURCES)
    get_filename_component(base "${shader}" NAME_WE)
    set(symbol "${base}_comp")
    set(spv "${WFG_SHADER_OUTPUT_DIR}/${symbol}.spv")
    set(header "${spv}.h")

    add_custom_command(
        OUTPUT "${header}"
        BYPRODUCTS "${spv}"
        COMMAND "${CMAKE_COMMAND}" -E make_directory "${WFG_SHADER_OUTPUT_DIR}"
        COMMAND "${GLSLANG_VALIDATOR}" -V --target-env vulkan1.1 -Os
                "${shader}" -o "${spv}"
        COMMAND "${CMAKE_COMMAND}"
                "-DINPUT_FILE=${spv}"
                "-DOUTPUT_FILE=${header}"
                "-DVAR_NAME=${symbol}"
                -P "${WFG_SHADER_CONVERTER}"
        DEPENDS "${shader}" "${WFG_SHADER_CONVERTER}"
        COMMENT "Compiling WFG shader ${base}.comp -> shaders/${symbol}.spv.h"
        VERBATIM
    )
    list(APPEND WFG_SHADER_HEADERS "${header}")
endforeach()

add_custom_target(wfg_shaders DEPENDS ${WFG_SHADER_HEADERS})
set(WFG_SHADER_HEADERS "${WFG_SHADER_HEADERS}" PARENT_SCOPE)

add_library(wfg STATIC
        src/vkr_dis.c
        wfg_vk_adapter.cpp
)
add_dependencies(wfg wfg_shaders)

set_target_properties(wfg PROPERTIES
        POSITION_INDEPENDENT_CODE ON
        C_STANDARD 11
        C_STANDARD_REQUIRED ON
        CXX_STANDARD 17
        CXX_STANDARD_REQUIRED ON
)

target_compile_options(wfg PRIVATE -O2 -Wall -Wextra -fvisibility=hidden)
target_compile_definitions(wfg PUBLIC VK_USE_PLATFORM_ANDROID_KHR)
target_include_directories(wfg
        PUBLIC
            "${CMAKE_CURRENT_SOURCE_DIR}/include"
            "${CMAKE_CURRENT_BINARY_DIR}"
        PRIVATE
            "${CMAKE_CURRENT_SOURCE_DIR}"
            "${CMAKE_CURRENT_SOURCE_DIR}/src"
            "${CMAKE_CURRENT_SOURCE_DIR}/.."
)
target_link_libraries(wfg PRIVATE log m)
