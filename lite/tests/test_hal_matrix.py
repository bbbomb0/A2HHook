#!/usr/bin/env python3
"""Automated 15-HAL matrix + K90 negative control + ARM64 matcher disassembly verification."""
from __future__ import annotations

import ctypes as C
import hashlib
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]          # .../A2HHook_v2
WORKSPACE = ROOT.parent                              # .../K80UU
NDK = WORKSPACE / ".tools/android-ndk-r26d"
TOOLS = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin"
CLANG = TOOLS / "clang.exe"
LLD = TOOLS / "ld.lld.exe"
OBJDUMP = TOOLS / "llvm-objdump.exe"

ARCHIVE_DALI = WORKSPACE / "A2HHook/compatibility_archive/devices/25060RK16C__dali/public_rom_research_20261114_141142"
LIVE_OS4030 = WORKSPACE / ".work/os4030_analysis/pulled/vendor/lib64/hw/audio.primary.mediatek.so"
K90_NEG_CTRL = WORKSPACE / ".analysis/K90_A2H_collect_20260722_175949/K90_A2H_collect_20260722_175949/files/vendor/lib64/hw/audio.primary.mediatek.so"
EXTRA_ARCHIVE_ROOTS = [
    WORKSPACE / "A2HHook/compatibility_archive/devices/25060RK16C__dali",
    WORKSPACE / "research_A2HHook_v100_20261114/evidence/rom_historical_originals",
    WORKSPACE / "A2HHook_v1.5.9_hyperos4/device_backups",
    WORKSPACE / "B16-dali-P0-20261116/device-readonly-local/vendor/lib64/hw",
]


class MatrixResult(C.Structure):
    _fields_ = [
        ("elf_ok", C.c_int),
        ("tier0_ok", C.c_int),
        ("tier1_ok", C.c_int),
        ("matcher_ok", C.c_int),
        ("sha256", C.c_char * 65),
        ("build_id", C.c_char * 65),
        ("is_a2h_app_va", C.c_uint64),
        ("is_a2h_app_size", C.c_uint32),
        ("strcmp_plt_va", C.c_uint64),
        ("rw_pool_va", C.c_uint64),
        ("rw_tail_bytes", C.c_uint32),
        ("pool_total_bytes", C.c_uint32),
        ("buf_stride", C.c_uint32),
        ("strcmp_call_count", C.c_uint32),
        ("matched_anchor_strings", C.c_uint32),
        ("core_bytes", C.c_uint32),
        ("fail_reason", C.c_char * 128),
        ("a2h_support", C.c_uint32),
        ("a2h_ui_enable", C.c_uint32),
        ("a2h_mode", C.c_uint32),
        ("a2h_level", C.c_uint32),
        ("vibrator_status", C.c_uint32),
        ("app_map", C.c_uint32),
        ("app_map_head", C.c_uint32),
        ("app_map_size", C.c_uint32),
        ("emitted_code", C.c_uint8 * 256),
    ]


WRAPPER_C = r"""
#include "a2h/hal_ctx.h"
#include "a2h/util.h"

typedef struct {
    int      elf_ok;
    int      tier0_ok;
    int      tier1_ok;
    int      matcher_ok;
    char     sha256[65];
    char     build_id[65];
    uint64_t is_a2h_app_va;
    uint32_t is_a2h_app_size;
    uint64_t strcmp_plt_va;
    uint64_t rw_pool_va;
    uint32_t rw_tail_bytes;
    uint32_t pool_total_bytes;
    uint32_t buf_stride;
    uint32_t strcmp_call_count;
    uint32_t matched_anchor_strings;
    uint32_t core_bytes;
    char     fail_reason[128];
    uint32_t a2h_support;
    uint32_t a2h_ui_enable;
    uint32_t a2h_mode;
    uint32_t a2h_level;
    uint32_t vibrator_status;
    uint32_t app_map;
    uint32_t app_map_head;
    uint32_t app_map_size;
    uint8_t  emitted_code[256];
} matrix_result_t;

__declspec(dllexport) int analyze_hal_file(const uint8_t *data, size_t size,
                                           size_t page_size, matrix_result_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    a2h_elf_view_t elf;
    if (!a2h_elf_parse(&elf, data, size)) {
        return 0;
    }
    out->elf_ok = 1;
    a2h_strlcpy(out->sha256, elf.sha256, sizeof(out->sha256));
    a2h_strlcpy(out->build_id, elf.build_id, sizeof(out->build_id));

    a2h_tier0_plan_t t0;
    if (a2h_tier0_analyze(&elf, page_size, &t0)) {
        out->tier0_ok = 1;
        out->is_a2h_app_va = t0.is_a2h_app_va;
        out->is_a2h_app_size = t0.is_a2h_app_size;
        out->strcmp_plt_va = t0.strcmp_plt_va;
        out->rw_pool_va = t0.rw_pool_va;
        out->rw_tail_bytes = t0.rw_tail_bytes;
        out->pool_total_bytes = t0.pool_total_bytes;
        out->buf_stride = t0.buf_stride;
        out->strcmp_call_count = t0.strcmp_call_count;
        out->matched_anchor_strings = t0.matched_anchor_strings;
        if (a2h_tier0_emit_matcher(t0.is_a2h_app_va, t0.is_a2h_app_size,
                                   t0.rw_pool_va, t0.buf_stride, t0.strcmp_plt_va,
                                   out->emitted_code, &out->core_bytes)) {
            out->matcher_ok = 1;
        }
    } else {
        a2h_strlcpy(out->fail_reason, t0.fail_reason, sizeof(out->fail_reason));
    }

    a2h_tier1_offsets_t t1;
    if (a2h_tier1_analyze(&elf, &t1)) {
        out->tier1_ok = 1;
        out->a2h_support = t1.a2h_support;
        out->a2h_ui_enable = t1.a2h_ui_enable;
        out->a2h_mode = t1.a2h_mode;
        out->a2h_level = t1.a2h_level;
        out->vibrator_status = t1.vibrator_status;
        out->app_map = t1.app_map;
        out->app_map_head = t1.app_map_head;
        out->app_map_size = t1.app_map_size;
    }
    return 1;
}

__declspec(dllexport) int emit_matcher_test(uint64_t func_va, uint32_t func_size,
                                            uint64_t pool_va, uint32_t buf_stride,
                                            uint64_t strcmp_va, uint8_t *out_code,
                                            uint32_t *out_core) {
    return a2h_tier0_emit_matcher(func_va, func_size, pool_va, buf_stride,
                                  strcmp_va, out_code, out_core) ? 1 : 0;
}
"""


def build_host_dll(tmp: Path) -> C.CDLL:
    wrapper = tmp / "wrapper.c"
    wrapper.write_text(WRAPPER_C, encoding="utf-8")
    sources = [
        ROOT / "native/core/elf_analyzer.c",
        ROOT / "native/core/tier0_speaker.c",
        ROOT / "native/core/tier1_offsets.c",
        wrapper,
    ]
    objs = []
    inc = str(ROOT / "native/include")
    for idx, src in enumerate(sources):
        obj = tmp / f"u{idx}.obj"
        subprocess.run(
            [
                str(CLANG),
                "--target=x86_64-pc-windows-msvc",
                "-std=c17",
                "-DA2H_FREESTANDING",
                "-ffreestanding",
                "-fno-builtin",
                "-fno-stack-protector",
                "-Wall", "-Wextra", "-Werror",
                "-O2",
                "-I", inc,
                "-c", str(src),
                "-o", str(obj),
            ],
            check=True,
        )
        objs.append(str(obj))

    dll = tmp / "a2h_hal_test.dll"
    subprocess.run(
        [
            str(LLD),
            "-flavor", "link",
            "/dll", "/noentry", "/nodefaultlib", "/machine:x64",
            "/export:analyze_hal_file",
            "/export:emit_matcher_test",
            *objs,
            f"/out:{dll}",
        ],
        check=True,
    )
    lib = C.CDLL(str(dll))
    lib.analyze_hal_file.argtypes = [C.c_void_p, C.c_size_t, C.c_size_t, C.POINTER(MatrixResult)]
    lib.analyze_hal_file.restype = C.c_int
    lib.emit_matcher_test.argtypes = [
        C.c_uint64, C.c_uint32, C.c_uint64, C.c_uint32, C.c_uint64,
        C.c_void_p, C.POINTER(C.c_uint32),
    ]
    lib.emit_matcher_test.restype = C.c_int
    return lib


def collect_unique_dali_hals() -> dict[str, tuple[str, Path]]:
    unique: dict[str, tuple[str, Path]] = {}
    candidates: list[tuple[str, Path]] = []
    if LIVE_OS4030.is_file():
        candidates.append(("OS4.0.3.0.XONCNXM (Live Pulled)", LIVE_OS4030))
    if ARCHIVE_DALI.is_dir():
        for p in sorted((ARCHIVE_DALI / "versions").glob("*/originals/vendor/lib64/hw/audio.primary.mediatek.so")):
            ver = p.parents[4].name
            candidates.append((ver, p))
    for extra in EXTRA_ARCHIVE_ROOTS:
        if extra.is_dir():
            for p in sorted(extra.rglob("audio.primary.mediatek.so")):
                label = str(p.relative_to(WORKSPACE))
                candidates.append((label, p))

    for label, path in candidates:
        data = path.read_bytes()
        sha = hashlib.sha256(data).hexdigest()
        if sha not in unique:
            unique[sha] = (label, path)
    return unique


import struct


def make_minimal_aarch64_elf(code_bytes: bytes, vma: int) -> bytes:
    """Wrap raw AArch64 instructions in a minimal ELF64 with .text at `vma` for llvm-objdump."""
    shstrtab = b"\x00.text\x00.shstrtab\x00"
    ehdr_size = 64
    code_off = ehdr_size
    str_off = code_off + len(code_bytes)
    shoff = (str_off + len(shstrtab) + 7) & ~7
    pad_len = shoff - (str_off + len(shstrtab))

    ehdr = struct.pack(
        "<16sHHIQQQIHHHHHH",
        b"\x7fELF\x02\x01\x01" + b"\x00" * 9,
        2,              # ET_EXEC
        183,            # EM_AARCH64
        1,              # EV_CURRENT
        vma,            # e_entry
        0,              # e_phoff
        shoff,          # e_shoff
        0,              # e_flags
        ehdr_size,      # e_ehsize
        0, 0,           # e_phentsize, e_phnum
        64, 3,          # e_shentsize, e_shnum
        2,              # e_shstrndx
    )
    sh_null = b"\x00" * 64
    sh_text = struct.pack(
        "<IIQQQQIIQQ",
        1,              # ".text"
        1,              # SHT_PROGBITS
        6,              # SHF_ALLOC | SHF_EXECINSTR
        vma,            # sh_addr
        code_off,       # sh_offset
        len(code_bytes),
        0, 0, 4, 0,
    )
    sh_str = struct.pack(
        "<IIQQQQIIQQ",
        7,              # ".shstrtab"
        3,              # SHT_STRTAB
        0,
        0,
        str_off,
        len(shstrtab),
        0, 0, 1, 0,
    )
    return ehdr + code_bytes + shstrtab + (b"\x00" * pad_len) + sh_null + sh_text + sh_str


def disassemble_and_verify(code_bytes: bytes, vma: int, expected_patterns: list[tuple[int, str]], tmp: Path) -> str:
    elf_path = tmp / f"matcher_{vma:x}_{len(code_bytes)}.elf"
    elf_path.write_bytes(make_minimal_aarch64_elf(code_bytes, vma))
    proc = subprocess.run(
        [str(OBJDUMP), "-d", "--triple=aarch64", str(elf_path)],
        capture_output=True, text=True, check=True,
    )
    disasm = proc.stdout
    insns: dict[int, str] = {}
    for line in disasm.splitlines():
        m = re.match(r"\s*([0-9a-f]+):\s+[0-9a-f]{8}\s+(.*)$", line)
        if m:
            addr = int(m.group(1), 16)
            insns[addr] = re.sub(r"\s+", " ", m.group(2).strip())

    for off, pattern in expected_patterns:
        addr = vma + off
        actual = insns.get(addr, "<MISSING>")
        if not re.search(pattern, actual):
            raise AssertionError(
                f"Disassembly mismatch at +{hex(off)} ({hex(addr)}):\n"
                f"  expected regex: {pattern}\n"
                f"  actual:         {actual}\n\nFull disassembly:\n{disasm}"
            )
    return disasm


def main() -> int:
    for tool in (CLANG, LLD, OBJDUMP):
        assert tool.is_file(), f"Missing NDK tool: {tool}"

    with tempfile.TemporaryDirectory(prefix="a2h_hal_matrix_") as tdir:
        tmp = Path(tdir)
        lib = build_host_dll(tmp)
        try:
            dali_hals = collect_unique_dali_hals()
            print(f"[INFO] Found {len(dali_hals)} unique 64-bit dali HAL builds")
            assert len(dali_hals) >= 15, f"Expected >= 15 unique dali HALs, found {len(dali_hals)}"

            os4030_res = None
            os4030_data = None
            passed = 0

            for sha, (label, path) in sorted(dali_hals.items(), key=lambda kv: kv[1][0]):
                data = path.read_bytes()
                buf = C.create_string_buffer(data, len(data))
                res = MatrixResult()
                rc = lib.analyze_hal_file(buf, len(data), 4096, C.byref(res))
                assert rc == 1 and res.elf_ok == 1, f"ELF parse failed on {label}"
                assert res.sha256.decode() == sha, f"SHA-256 mismatch on {label}"
                assert len(res.build_id.decode()) >= 32, f"Missing Build-ID on {label}"
                assert res.tier0_ok == 1, f"Tier-0 FAILED on {label}: {res.fail_reason.decode()}"
                assert res.matcher_ok == 1, f"Matcher codegen FAILED on {label}"
                assert res.tier1_ok == 1, f"Tier-1 FAILED on {label}"
                assert res.is_a2h_app_size == 0xa0, f"Unexpected is_A2H_app size on {label}"
                assert res.strcmp_call_count == 6, f"Expected 6 strcmp BLs on {label}, got {res.strcmp_call_count}"
                assert res.buf_stride == 624, f"Expected buf_stride=624 on {label}, got {res.buf_stride}"
                assert res.core_bytes == 124, f"Expected 124B core matcher on {label}, got {res.core_bytes}"
                assert res.rw_tail_bytes in (1296, 1312), f"Unexpected rw_tail={res.rw_tail_bytes} on {label}"

                is_4030 = sha.startswith("e65ebef97c34")
                if is_4030:
                    expected_t1 = (0x521, 0x522, 0x523, 0x524, 0x528, 0x530, 0x540, 0x548)
                    os4030_res = res
                    os4030_data = data
                else:
                    expected_t1 = (0x511, 0x512, 0x513, 0x514, 0x518, 0x520, 0x530, 0x538)

                actual_t1 = (
                    res.a2h_support, res.a2h_ui_enable, res.a2h_mode, res.a2h_level,
                    res.vibrator_status, res.app_map, res.app_map_head, res.app_map_size,
                )
                assert actual_t1 == expected_t1, f"Tier-1 offset mismatch on {label}: {tuple(map(hex, actual_t1))} != {tuple(map(hex, expected_t1))}"
                passed += 1
                print(
                    f"  [PASS] {sha[:12]} | is_A2H_app={hex(res.is_a2h_app_va)} "
                    f"strcmp@PLT={hex(res.strcmp_plt_va)} pool={hex(res.rw_pool_va)} "
                    f"tail={res.rw_tail_bytes}B stride={res.buf_stride} "
                    f"T1={hex(res.a2h_support)}..{hex(res.app_map_size)} | {label}"
                )

            assert os4030_res is not None and os4030_data is not None, "Live OS4.0.3.0 HAL not tested!"

            # Test 16KB dynamic page_size on OS4.0.3.0
            res16 = MatrixResult()
            buf4030 = C.create_string_buffer(os4030_data, len(os4030_data))
            assert lib.analyze_hal_file(buf4030, len(os4030_data), 16384, C.byref(res16)) == 1
            assert res16.tier0_ok == 1 and res16.rw_tail_bytes == 1296, f"16KB page_size check failed: {res16.rw_tail_bytes}"
            print(f"  [PASS] OS4.0.3.0 with page_size=16384: rw_pool={hex(res16.rw_pool_va)} tail={res16.rw_tail_bytes}B stride={res16.buf_stride}")

            # Verify K90 negative control fails closed cleanly
            assert K90_NEG_CTRL.is_file(), f"Missing K90 negative control: {K90_NEG_CTRL}"
            k90_data = K90_NEG_CTRL.read_bytes()
            k90_buf = C.create_string_buffer(k90_data, len(k90_data))
            k90_res = MatrixResult()
            assert lib.analyze_hal_file(k90_buf, len(k90_data), 4096, C.byref(k90_res)) == 1
            assert k90_res.elf_ok == 1
            assert k90_res.tier0_ok == 0, "K90 negative control MUST fail Tier-0!"
            assert k90_res.tier1_ok == 0, "K90 negative control MUST fail Tier-1!"
            print(f"  [PASS] K90 negative control ({k90_res.sha256.decode()[:12]}): fail-closed ({k90_res.fail_reason.decode()})")

            # Verify corrupted ELF fails closed
            corrupt = bytearray(os4030_data)
            # Flip final ret instruction of is_A2H_app (0x3e46a0 + 0x9c)
            corrupt[0x3e46a0 + 0x9c] ^= 0x01
            cbuf = C.create_string_buffer(bytes(corrupt), len(corrupt))
            cres = MatrixResult()
            assert lib.analyze_hal_file(cbuf, len(corrupt), 4096, C.byref(cres)) == 1
            assert cres.tier0_ok == 0, "Corrupted is_A2H_app ret MUST fail Tier-0!"
            print(f"  [PASS] Corrupted is_A2H_app epilogue: fail-closed ({cres.fail_reason.decode()})")

            # Disassemble OS4.0.3.0 emitted 124-byte matcher (+ 9 NOPs = 160B) via llvm-objdump
            vma = os4030_res.is_a2h_app_va
            pool_va = os4030_res.rw_pool_va
            pool_page = pool_va & ~0xfff
            pool_off = pool_va & 0xfff
            strcmp_va = os4030_res.strcmp_plt_va
            emitted = bytes(os4030_res.emitted_code[: os4030_res.is_a2h_app_size])

            expected_124 = [
                (0x00, rf"cbz x0, 0x{vma + 0x78:x}"),
                (0x04, r"stp x29, x30, \[sp, #-0x20\]!"),
                (0x08, r"stp x19, x20, \[sp, #0x10\]"),
                (0x0c, r"mov x29, sp"),
                (0x10, r"mov x19, x0"),
                (0x14, rf"adrp x20, 0x{pool_page:x}"),
                (0x18, rf"add x20, x20, #0x{pool_off:x}"),
                (0x1c, r"ldr w9, \[x20, #0x4\]"),
                (0x20, r"dmb ishld"),
                (0x24, r"uxtb w8, w9"),
                (0x28, rf"cbz w8, 0x{vma + 0x6c:x}"),
                (0x2c, r"cmp w8, #0x1"),
                (0x30, rf"b\.eq 0x{vma + 0x64:x}"),
                (0x34, r"add x20, x20, #0x10"),
                (0x38, rf"tbz w9, #0x8, 0x{vma + 0x40:x}"),
                (0x3c, r"add x20, x20, #0x270"),
                (0x40, r"ldrb w8, \[x20\]"),
                (0x44, rf"cbz w8, 0x{vma + 0x6c:x}"),
                (0x48, r"mov x0, x19"),
                (0x4c, r"mov x1, x20"),
                (0x50, rf"bl 0x{strcmp_va:x}"),
                (0x54, rf"cbz w0, 0x{vma + 0x64:x}"),
                (0x58, r"ldrb w8, \[x20\], #0x1"),
                (0x5c, rf"cbnz w8, 0x{vma + 0x58:x}"),
                (0x60, rf"b 0x{vma + 0x40:x}"),
                (0x64, r"mov w0, #0x1"),
                (0x68, rf"b 0x{vma + 0x70:x}"),
                (0x6c, r"mov w0, (#0x0|wzr)"),
                (0x70, r"ldp x19, x20, \[sp, #0x10\]"),
                (0x74, r"ldp x29, x30, \[sp\], #0x20"),
                (0x78, r"ret"),
                (0x7c, r"nop"),
                (0x9c, r"nop"),
            ]
            disasm_124 = disassemble_and_verify(emitted, vma, expected_124, tmp)
            print("  [PASS] 124-byte atomic-word AArch64 matcher disassembly verified (all 31 insns + 9 NOPs exact)")

            # Also verify dynamic-stride (>4095) 128-byte matcher
            dyn_buf = (C.c_uint8 * 160)()
            dyn_core = C.c_uint32(0)
            assert lib.emit_matcher_test(vma, 160, pool_va, 8192, strcmp_va, dyn_buf, C.byref(dyn_core)) == 1
            assert dyn_core.value == 128
            expected_128 = [
                (0x00, rf"cbz x0, 0x{vma + 0x7c:x}"),
                (0x1c, r"ldr w9, \[x20, #0x4\]"),
                (0x20, r"dmb ishld"),
                (0x24, r"uxtb w8, w9"),
                (0x34, r"ldr w10, \[x20, #0x8\]"),
                (0x38, r"add x20, x20, #0x10"),
                (0x3c, rf"tbz w9, #0x8, 0x{vma + 0x44:x}"),
                (0x40, r"add x20, x20, x10"),
                (0x54, rf"bl 0x{strcmp_va:x}"),
                (0x7c, r"ret"),
            ]
            disassemble_and_verify(bytes(dyn_buf), vma, expected_128, tmp)
            print("  [PASS] 128-byte dynamic-stride (>4095) atomic-word matcher disassembly verified")

            print(f"\nALL TESTS PASSED: {passed}/{len(dali_hals)} dali HALs + K90 neg-ctrl + corruption + matcher disasm")
            return 0
        finally:
            C.windll.kernel32.FreeLibrary(C.c_void_p(lib._handle))


if __name__ == "__main__":
    raise SystemExit(main())
