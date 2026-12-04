if(NOT DEFINED INPUT_FILE OR NOT DEFINED OUTPUT_FILE OR NOT DEFINED VAR_NAME)
    message(FATAL_ERROR "bin2c.cmake requires INPUT_FILE, OUTPUT_FILE, and VAR_NAME")
endif()

file(READ "${INPUT_FILE}" hex_data HEX)
string(LENGTH "${hex_data}" hex_length)
math(EXPR byte_count "${hex_length} / 2")
math(EXPR remainder "${byte_count} % 4")
if(byte_count EQUAL 0 OR NOT remainder EQUAL 0)
    message(FATAL_ERROR "${INPUT_FILE} is not a non-empty, word-aligned SPIR-V module")
endif()

set(words "")
set(line_words "")
set(words_per_line 0)
set(offset 0)
while(offset LESS hex_length)
    string(SUBSTRING "${hex_data}" ${offset} 2 b0)
    math(EXPR offset "${offset} + 2")
    string(SUBSTRING "${hex_data}" ${offset} 2 b1)
    math(EXPR offset "${offset} + 2")
    string(SUBSTRING "${hex_data}" ${offset} 2 b2)
    math(EXPR offset "${offset} + 2")
    string(SUBSTRING "${hex_data}" ${offset} 2 b3)
    math(EXPR offset "${offset} + 2")

    string(APPEND line_words "0x${b3}${b2}${b1}${b0}, ")
    math(EXPR words_per_line "${words_per_line} + 1")
    if(words_per_line EQUAL 8)
        string(APPEND words "    ${line_words}\n")
        set(line_words "")
        set(words_per_line 0)
    endif()
endwhile()
if(words_per_line GREATER 0)
    string(APPEND words "    ${line_words}\n")
endif()

file(WRITE "${OUTPUT_FILE}"
"// Generated from ${INPUT_FILE}; do not edit.
#pragma once
#include <stdint.h>
#include <stddef.h>

static const uint32_t ${VAR_NAME}[] = {
${words}};
static const size_t ${VAR_NAME}_size = sizeof(${VAR_NAME});
")
