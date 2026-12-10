#!/usr/bin/env python3
"""Host x64 unit tests for config_store.c: v1.5.9.8 migration, CAS, capacity, validation, JSON round-trip."""
from __future__ import annotations

import ctypes as C
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WORKSPACE = ROOT.parent
NDK = WORKSPACE / ".tools/android-ndk-r26d"
TOOLS = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin"
CLANG = TOOLS / "clang.exe"
LLD = TOOLS / "ld.lld.exe"

READ_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p, C.c_void_p, C.c_size_t, C.POINTER(C.c_size_t))
WRITE_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p, C.c_void_p, C.c_size_t, C.c_uint32)
EXISTS_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p)
BACKUP_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p)


class ConfigFS(C.Structure):
    _fields_ = [
        ("ctx", C.c_void_p),
        ("read_file", READ_CB),
        ("write_atomic", WRITE_CB),
        ("file_exists", EXISTS_CB),
        ("backup_move", BACKUP_CB),
    ]


WRAPPER_C = r"""
#include "a2h/config.h"
#include "a2h/util.h"

void *memcpy(void *d, const void *s, size_t n) { return a2h_memcpy(d, s, n); }
void *memset(void *d, int c, size_t n) { return a2h_memset(d, c, n); }

__asm__(
    ".global __chkstk\n"
    "__chkstk:\n"
    "  push %rcx\n"
    "  push %rax\n"
    "  cmp $0x1000, %rax\n"
    "  lea 24(%rsp), %rcx\n"
    "  jb 2f\n"
    "1:\n"
    "  sub $0x1000, %rcx\n"
    "  test %rcx, (%rcx)\n"
    "  sub $0x1000, %rax\n"
    "  cmp $0x1000, %rax\n"
    "  ja 1b\n"
    "2:\n"
    "  sub %rax, %rcx\n"
    "  test %rcx, (%rcx)\n"
    "  pop %rax\n"
    "  pop %rcx\n"
    "  ret\n"
);

__declspec(dllexport) int t_load_or_migrate(const a2h_config_fs_t *fs, char *json_out,
                                            size_t cap, int *migrated_out) {
    a2h_config_t cfg;
    bool mig = false;
    int rc = a2h_config_load_or_migrate_vfs(fs, &cfg, &mig);
    if (migrated_out) *migrated_out = mig ? 1 : 0;
    if (rc != 0) return rc;
    return a2h_config_to_json(&cfg, json_out, cap, NULL);
}

__declspec(dllexport) int t_commit_vfs(const a2h_config_fs_t *fs, const char *payload,
                                       size_t payload_len, size_t pool_max,
                                       char *json_out, size_t json_cap,
                                       char *err_code, size_t ec_cap,
                                       char *err_msg, size_t em_cap) {
    a2h_config_t cur, next;
    bool mig = false;
    int rc = a2h_config_load_or_migrate_vfs(fs, &cur, &mig);
    if (rc != 0) return rc;
    rc = a2h_config_apply_commit_json(payload, payload_len, &cur, pool_max, &next,
                                      err_code, ec_cap, err_msg, em_cap);
    if (rc != 0) return rc;
    rc = a2h_config_save_vfs(fs, &next);
    if (rc != 0) return rc;
    return a2h_config_to_json(&next, json_out, json_cap, NULL);
}

__declspec(dllexport) int t_pack_pool_json(const char *cfg_json, size_t len,
                                           uint8_t *pool_buf, size_t pool_cap,
                                           size_t *used_out, size_t *active_out) {
    a2h_config_t cfg;
    int rc = a2h_config_parse_json(cfg_json, len, &cfg, NULL, 0);
    if (rc != 0) return rc;
    return a2h_config_pack_pool(&cfg, pool_buf, pool_cap, used_out, active_out);
}

__declspec(dllexport) int t_validate_pkg(const char *pkg) {
    return a2h_validate_package_name(pkg) ? 1 : 0;
}
"""


def build_config_dll(tmp: Path) -> C.CDLL:
    wrapper = tmp / "cfg_wrap.c"
    wrapper.write_text(WRAPPER_C, encoding="utf-8")
    sources = [
        ROOT / "native/core/json_io.c",
        ROOT / "native/core/config_store.c",
        wrapper,
    ]
    objs = []
    inc = str(ROOT / "native/include")
    for idx, src in enumerate(sources):
        obj = tmp / f"c{idx}.obj"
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

    dll = tmp / "a2h_cfg_test.dll"
    subprocess.run(
        [
            str(LLD),
            "-flavor", "link",
            "/dll", "/noentry", "/nodefaultlib", "/machine:x64",
            "/export:t_load_or_migrate",
            "/export:t_commit_vfs",
            "/export:t_pack_pool_json",
            "/export:t_validate_pkg",
            *objs,
            f"/out:{dll}",
        ],
        check=True,
    )
    lib = C.CDLL(str(dll))
    lib.t_load_or_migrate.argtypes = [C.POINTER(ConfigFS), C.c_char_p, C.c_size_t, C.POINTER(C.c_int)]
    lib.t_load_or_migrate.restype = C.c_int
    lib.t_commit_vfs.argtypes = [
        C.POINTER(ConfigFS), C.c_char_p, C.c_size_t, C.c_size_t,
        C.c_char_p, C.c_size_t, C.c_char_p, C.c_size_t, C.c_char_p, C.c_size_t,
    ]
    lib.t_commit_vfs.restype = C.c_int
    lib.t_pack_pool_json.argtypes = [
        C.c_char_p, C.c_size_t, C.c_void_p, C.c_size_t,
        C.POINTER(C.c_size_t), C.POINTER(C.c_size_t),
    ]
    lib.t_pack_pool_json.restype = C.c_int
    lib.t_validate_pkg.argtypes = [C.c_char_p]
    lib.t_validate_pkg.restype = C.c_int
    return lib


def make_vfs(cfg_dir: Path):
    def _read(_ctx, name_b, buf_p, cap, out_len_p):
        p = cfg_dir / name_b.decode()
        if not p.is_file():
            return 74
        data = p.read_bytes()
        if len(data) >= cap:
            return 74
        C.memmove(buf_p, data + b"\x00", len(data) + 1)
        if out_len_p:
            out_len_p[0] = len(data)
        return 0

    def _write(_ctx, name_b, data_p, length, _mode):
        raw = C.string_at(data_p, length)
        tmp_p = cfg_dir / f".{name_b.decode()}.tmp"
        tmp_p.write_bytes(raw)
        os.replace(tmp_p, cfg_dir / name_b.decode())
        return 0

    def _exists(_ctx, name_b):
        return 1 if (cfg_dir / name_b.decode()).is_file() else 0

    def _backup(_ctx, name_b):
        src = cfg_dir / name_b.decode()
        if not src.is_file():
            return 74
        bdir = cfg_dir / ".v1_backup"
        bdir.mkdir(exist_ok=True)
        shutil.move(str(src), str(bdir / name_b.decode()))
        return 0

    cb_r, cb_w, cb_e, cb_b = READ_CB(_read), WRITE_CB(_write), EXISTS_CB(_exists), BACKUP_CB(_backup)
    fs = ConfigFS(None, cb_r, cb_w, cb_e, cb_b)
    return fs, (cb_r, cb_w, cb_e, cb_b)


def load_or_migrate(lib: C.CDLL, cfg_dir: Path) -> tuple[int, dict | None, bool]:
    fs, _keep = make_vfs(cfg_dir)
    out = C.create_string_buffer(16384)
    mig = C.c_int(0)
    rc = lib.t_load_or_migrate(C.byref(fs), out, 16384, C.byref(mig))
    return rc, (json.loads(out.value.decode()) if rc == 0 else None), bool(mig.value)


def commit(lib: C.CDLL, cfg_dir: Path, payload: dict | str, pool_max: int = 624):
    fs, _keep = make_vfs(cfg_dir)
    raw = payload.encode() if isinstance(payload, str) else json.dumps(payload).encode()
    out = C.create_string_buffer(16384)
    ec = C.create_string_buffer(64)
    em = C.create_string_buffer(256)
    rc = lib.t_commit_vfs(C.byref(fs), raw, len(raw), pool_max, out, 16384, ec, 64, em, 256)
    return rc, (json.loads(out.value.decode()) if rc == 0 else None), ec.value.decode(), em.value.decode()


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="a2h_cfg_test_") as tdir:
        tmp = Path(tdir)
        lib = build_config_dll(tmp)
        try:
            # 1. Fresh install default config
            d1 = tmp / "fresh"
            d1.mkdir()
            rc, cfg, mig = load_or_migrate(lib, d1)
            assert rc == 0 and not mig
            assert cfg["schema"] == 2 and cfg["revision"] == 1 and cfg["mode"] == "whitelist"
            assert cfg["logging"] is True and len(cfg["whitelist"]) == 6
            assert (d1 / "config.json").is_file()
            print("  [PASS] 1. Fresh default config generation + atomic JSON round-trip")

            # 2. v1.5.9.8 committed.v1 (A2H_CONFIG 3) migration + .v1_backup/
            d2 = tmp / "mig_committed_v3"
            d2.mkdir()
            committed_v3 = "\n".join([
                "A2H_CONFIG 3",
                "91",
                "a" * 64,
                "enabled",
                "disabled",
                "7",
                "disabled",
                "1|com.kugou.android",
                "0|com.tencent.qqmusic",
                "1|com.netease.cloudmusic",
                "0|",
                "0|",
                "1|tv.danmaku.bili",
                "0|",
                "0|",
                "0|",
                "0|",
                "0",
                "12345 256",
            ]) + "\n"
            (d2 / "committed.v1").write_text(committed_v3, encoding="utf-8")
            (d2 / "state").write_text("enabled\n", encoding="utf-8")
            (d2 / "packages.txt").write_text("com.kugou.android\n", encoding="utf-8")

            rc, cfg, mig = load_or_migrate(lib, d2)
            assert rc == 0 and mig
            assert cfg["schema"] == 2 and cfg["revision"] == 91
            assert cfg["mode"] == "global"      # state=enabled -> global
            assert cfg["logging"] is False       # log_enabled=disabled -> false
            assert cfg["whitelist"] == [
                {"package": "com.kugou.android", "enabled": True},
                {"package": "com.tencent.qqmusic", "enabled": False},
                {"package": "com.netease.cloudmusic", "enabled": True},
                {"package": "tv.danmaku.bili", "enabled": True},
            ]
            assert (d2 / "config.json").is_file()
            assert not (d2 / "committed.v1").exists()
            assert (d2 / ".v1_backup/committed.v1").is_file()
            assert (d2 / ".v1_backup/state").is_file()
            # Re-load now reads config.json directly (migrated=False)
            rc2, cfg2, mig2 = load_or_migrate(lib, d2)
            assert rc2 == 0 and not mig2 and cfg2 == cfg
            print("  [PASS] 2. v1.5.9.8 committed.v1 (A2H_CONFIG 3) migration + .v1_backup/")

            # 3. Legacy files fallback migration (no committed.v1)
            d3 = tmp / "mig_legacy"
            d3.mkdir()
            (d3 / "state").write_text("disabled\n", encoding="utf-8")
            (d3 / "revision").write_text("42\n", encoding="utf-8")
            (d3 / "log_enabled").write_text("enabled\n", encoding="utf-8")
            (d3 / "packages.txt").write_text("com.miui.player\n\ncom.luna.music\n\n", encoding="utf-8")
            (d3 / "package_states").write_text("1\n0\n0\n0\n", encoding="utf-8")
            rc, cfg, mig = load_or_migrate(lib, d3)
            assert rc == 0 and mig
            assert cfg["revision"] == 42 and cfg["mode"] == "whitelist" and cfg["logging"] is True
            assert cfg["whitelist"] == [
                {"package": "com.miui.player", "enabled": True},
                {"package": "com.luna.music", "enabled": False},
            ]
            assert (d3 / ".v1_backup/state").is_file()
            assert (d3 / ".v1_backup/packages.txt").is_file()
            print("  [PASS] 3. Legacy file fallback migration (state/packages.txt/package_states)")

            # 4. CAS expected_revision conflict (rc=73) & success
            rc, _, ec, _ = commit(lib, d2, {"expected_revision": 90, "mode": "whitelist"})
            assert rc == 73 and ec == "revision_conflict", (rc, ec)
            rc, cfg, _, _ = commit(lib, d2, {"expected_revision": 91, "mode": "whitelist", "logging": True})
            assert rc == 0 and cfg["revision"] == 92 and cfg["mode"] == "whitelist" and cfg["logging"] is True
            print("  [PASS] 4. CAS conflict (rc=73) and matching CAS commit (rev 91 -> 92)")

            # 5. Pool byte-capacity overflow (rc=79) preserves prior config
            big_wl = [{"package": f"com.example.musicapp.slot{i:02d}.player", "enabled": True} for i in range(25)]
            rc, _, ec, _ = commit(lib, d2, {"expected_revision": 92, "whitelist": big_wl}, pool_max=624)
            assert rc == 79 and ec == "pool_capacity_exceeded", (rc, ec)
            # Confirm prior config preserved unchanged
            rc_check, cfg_check, _ = load_or_migrate(lib, d2)
            assert rc_check == 0 and cfg_check["revision"] == 92
            # Disabling half so enabled bytes fit <= 623 succeeds!
            for item in big_wl[10:]:
                item["enabled"] = False
            rc, cfg, _, _ = commit(lib, d2, {"expected_revision": 92, "whitelist": big_wl}, pool_max=624)
            assert rc == 0 and cfg["revision"] == 93 and len(cfg["whitelist"]) == 25
            # Verify exact packed double-NUL pool bytes
            raw_cfg = json.dumps(cfg).encode()
            pbuf = (C.c_uint8 * 624)()
            used = C.c_size_t(0)
            act = C.c_size_t(0)
            prc = lib.t_pack_pool_json(raw_cfg, len(raw_cfg), pbuf, 624, C.byref(used), C.byref(act))
            assert prc == 0 and act.value == 10
            expected_packed = b"".join(f"com.example.musicapp.slot{i:02d}.player\0".encode() for i in range(10)) + b"\0"
            assert used.value == len(expected_packed) - 1
            assert bytes(pbuf[: len(expected_packed)]) == expected_packed
            print(f"  [PASS] 5. Pool capacity overflow (rc=79) + 25-entry whitelist + packed NUL pool ({used.value}/624B)")

            # 6. Duplicate & invalid package rejection (rc=2)
            dup_wl = [
                {"package": "com.miui.player", "enabled": True},
                {"package": "com.miui.player", "enabled": False},
            ]
            rc, _, _, _ = commit(lib, d2, {"whitelist": dup_wl})
            assert rc == 2, f"Duplicate pkg should fail with rc=2, got {rc}"

            for bad in ("", "single", "1.bad.pkg", "com..empty", "com.trail.", "com.bad-dash", "com.space pkg"):
                assert lib.t_validate_pkg(bad.encode()) == 0, f"Should reject {bad!r}"
                rc, _, _, _ = commit(lib, d2, {"whitelist": [{"package": bad, "enabled": True}]})
                assert rc == 2, f"Bad pkg {bad!r} should fail with rc=2, got {rc}"

            for good in ("com.miui.player", "cn.kuwo.player", "a.b", "A1_b.c2_d.e3"):
                assert lib.t_validate_pkg(good.encode()) == 1, f"Should accept {good!r}"

            # Invalid JSON / mode / schema
            for bad_payload in ("{not json", '{"mode":"turbo"}', '{"schema":1,"mode":"off"}', '{"mode":"off"} trailing'):
                rc, _, _, _ = commit(lib, d2, bad_payload)
                assert rc == 2, f"Bad payload {bad_payload!r} should return rc=2, got {rc}"

            print("  [PASS] 6. Duplicate/invalid package & malformed JSON rejection (rc=2)")
            print("\nALL CONFIG & MIGRATION TESTS PASSED (6/6 suites)")
            return 0
        finally:
            C.windll.kernel32.FreeLibrary(C.c_void_p(lib._handle))


if __name__ == "__main__":
    raise SystemExit(main())
