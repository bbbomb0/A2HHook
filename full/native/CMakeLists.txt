# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.18)
project(a2h_hook_full LANGUAGES C)

set(CMAKE_C_STANDARD 17)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS OFF)

set(A2H_STAGE_BIN_DIR "${CMAKE_SOURCE_DIR}/../build/stage/bin" CACHE PATH "Staging directory for stripped ARM64 binaries")

set(A2H_COMPILE_OPTIONS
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

set(A2H_LINK_OPTIONS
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

set(A2H_COMMON_SOURCES
    core/json_io.c
    core/elf_analyzer.c
    core/tier0_speaker.c
    core/tier1_offsets.c
    core/alsa_telemetry.c
    core/ptrace_tx.c
    core/config_store.c
    core/policy.c
    core/state_json.c
    core/ipc.c
    backends/speaker_stock.c
    backends/background_dsp.c
    backends/bluetooth_dsp.c
    backends/usb_dsp.c
    backends/registry.c
)

add_library(a2h_core STATIC ${A2H_COMMON_SOURCES})
target_include_directories(a2h_core PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/include")
target_compile_definitions(a2h_core PRIVATE _GNU_SOURCE)
target_compile_options(a2h_core PRIVATE ${A2H_COMPILE_OPTIONS})

add_executable(a2hd daemon/a2hd.c)
target_link_libraries(a2hd PRIVATE a2h_core)
target_compile_definitions(a2hd PRIVATE _GNU_SOURCE)
target_compile_options(a2hd PRIVATE ${A2H_COMPILE_OPTIONS})
target_link_options(a2hd PRIVATE ${A2H_LINK_OPTIONS})

add_executable(a2hctl cli/a2hctl.c)
target_link_libraries(a2hctl PRIVATE a2h_core)
target_compile_definitions(a2hctl PRIVATE _GNU_SOURCE)
target_compile_options(a2hctl PRIVATE ${A2H_COMPILE_OPTIONS})
target_link_options(a2hctl PRIVATE ${A2H_LINK_OPTIONS})

foreach(tgt a2hd a2hctl)
    add_custom_command(TARGET ${tgt} POST_BUILD
        COMMAND "${CMAKE_STRIP}" --strip-all "$<TARGET_FILE:${tgt}>"
        COMMAND "${CMAKE_OBJCOPY}" --remove-section=.comment --remove-section=.note.gnu.build-id "$<TARGET_FILE:${tgt}>"
        COMMAND ${CMAKE_COMMAND} -E make_directory "${A2H_STAGE_BIN_DIR}"
        COMMAND ${CMAKE_COMMAND} -E copy "$<TARGET_FILE:${tgt}>" "${A2H_STAGE_BIN_DIR}/${tgt}"
        COMMENT "Stripping and staging ${tgt} -> ${A2H_STAGE_BIN_DIR}/${tgt}"
        VERBATIM
    )
endforeach()

if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/dsp/CMakeLists.txt")
    add_subdirectory(dsp)
endif()
