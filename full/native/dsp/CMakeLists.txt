# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.18)

# Supports both standalone build and inclusion via native/CMakeLists.txt add_subdirectory(dsp)
if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    project(a2h_dsp LANGUAGES C)
    set(CMAKE_C_STANDARD 17)
    set(CMAKE_C_STANDARD_REQUIRED ON)
    set(CMAKE_C_EXTENSIONS OFF)
    set(A2H_DSP_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../include")
    set(A2H_STAGE_BIN_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../build/stage/bin"
        CACHE PATH "Staging directory for stripped ARM64 binaries")
else()
    set(A2H_DSP_INCLUDE_DIR "${CMAKE_SOURCE_DIR}/include")
    if(NOT DEFINED A2H_STAGE_BIN_DIR)
        set(A2H_STAGE_BIN_DIR "${CMAKE_SOURCE_DIR}/../build/stage/bin")
    endif()
endif()

set(A2H_DSP_COMPILE_OPTIONS
    -Oz
    -g0
    -flto
    -Wall -Wextra -Werror
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
    -fmerge-all-constants
    -fomit-frame-pointer
    -fno-ident
    -fno-unwind-tables
    -fno-asynchronous-unwind-tables
)

set(A2H_DSP_LINK_OPTIONS
    -flto
    -Wl,-O2
    -Wl,--lto-O3
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
    -Wl,--gc-sections
    -Wl,--icf=safe
    -Wl,--as-needed
    -Wl,--pack-dyn-relocs=android+relr
    -Wl,-z,relro,-z,now
    -Wl,--no-eh-frame-hdr
    -Wl,--build-id=none
    -Wl,-mllvm,-enable-machine-outliner=always
    -Wl,-s
)

add_executable(a2h_dsp
    dsp_core.c
    alsa_lease.c
    sink_tdm.c
    sink_owt_ff.c
    a2h_dsp.c
)

target_include_directories(a2h_dsp PRIVATE
    "${A2H_DSP_INCLUDE_DIR}"
    "${CMAKE_CURRENT_SOURCE_DIR}"
)

target_compile_definitions(a2h_dsp PRIVATE _GNU_SOURCE)
target_compile_options(a2h_dsp PRIVATE ${A2H_DSP_COMPILE_OPTIONS})
target_link_options(a2h_dsp PRIVATE ${A2H_DSP_LINK_OPTIONS})
target_link_libraries(a2h_dsp PRIVATE m)

add_custom_command(TARGET a2h_dsp POST_BUILD
    COMMAND "${CMAKE_STRIP}" --strip-all "$<TARGET_FILE:a2h_dsp>"
    COMMAND "${CMAKE_OBJCOPY}" --remove-section=.comment --remove-section=.note.gnu.build-id "$<TARGET_FILE:a2h_dsp>"
    COMMAND ${CMAKE_COMMAND} -E make_directory "${A2H_STAGE_BIN_DIR}"
    COMMAND ${CMAKE_COMMAND} -E copy "$<TARGET_FILE:a2h_dsp>" "${A2H_STAGE_BIN_DIR}/a2h_dsp"
    COMMENT "Stripping and staging a2h_dsp -> ${A2H_STAGE_BIN_DIR}/a2h_dsp"
    VERBATIM
)
