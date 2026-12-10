#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Host x64 unit tests for config_store.c v3: v1 & v2(rev=312)->v3 lossless migration, CAS, capacity, validation."""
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
NDK_CANDIDATES = [
    WORKSPACE / ".tools/android-sdk/ndk/26.3.11579264",
    WORKSPACE / ".tools/android-ndk-r26d",
]
NDK = next((p for p in NDK_CANDIDATES if p.is_dir()), NDK_CANDIDATES[0])
TOOLS = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin"
CLANG = TOOLS / "clang.exe"
LLD = TOOLS / "ld.lld.exe"

READ_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p, C.c_void_p, C.c_size_t, C.POINTER(C.c_size_t))
WRITE_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p, C.c_void_p, C.c_size_t, C.c_uint32)
EXISTS_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p)
BACKUP_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_char_p)
BACKUP_V2_CB = C.CFUNCTYPE(C.c_int, C.c_void_p, C.c_void_p, C.c_size_t)


class ConfigFS(C.Structure):
    _fields_ = [
        ("ctx", C.c_void_p),
        ("read_file", READ_CB),
        ("write_atomic", WRITE_CB),
        ("file_exists", EXISTS_CB),
        ("backup_move", BACKUP_CB),
        ("backup_v2", BACKUP_V2_CB),
    ]


WRAPPER_C = r"""
#include "a2h/config.h"
#include "a2h/util.h"

void *memcpy(void *d, const void *s, size_t n) { return a2h_memcpy(d, s, n); }
void *memset(void *d, int c, size_t n) { return a2h_memset(d, c, n); }
int _fltused = 0;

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

    def _backup_v2(_ctx, data_p, length):
        raw = C.string_at(data_p, length)
        bdir = cfg_dir / ".v2_backup"
        bdir.mkdir(exist_ok=True)
        b1 = bdir / "config.json"
        b2 = cfg_dir / "config.v2.bak.json"
        if not b1.exists():
            b1.write_bytes(raw)
        if not b2.exists():
            b2.write_bytes(raw)
        return 0

    cb_r = READ_CB(_read)
    cb_w = WRITE_CB(_write)
    cb_e = EXISTS_CB(_exists)
    cb_b = BACKUP_CB(_backup)
    cb_v2 = BACKUP_V2_CB(_backup_v2)
    fs = ConfigFS(None, cb_r, cb_w, cb_e, cb_b, cb_v2)
    return fs, (cb_r, cb_w, cb_e, cb_b, cb_v2)


def load_or_migrate(lib: C.CDLL, cfg_dir: Path) -> tuple[int, dict | None, bool]:
    fs, _keep = make_vfs(cfg_dir)
    out = C.create_string_buffer(20480)
    mig = C.c_int(0)
    rc = lib.t_load_or_migrate(C.byref(fs), out, 20480, C.byref(mig))
    return rc, (json.loads(out.value.decode()) if rc == 0 else None), bool(mig.value)


def commit(lib: C.CDLL, cfg_dir: Path, payload: dict | str, pool_max: int = 624):
    fs, _keep = make_vfs(cfg_dir)
    raw = payload.encode() if isinstance(payload, str) else json.dumps(payload).encode()
    out = C.create_string_buffer(20480)
    ec = C.create_string_buffer(64)
    em = C.create_string_buffer(256)
    rc = lib.t_commit_vfs(C.byref(fs), raw, len(raw), pool_max, out, 20480, ec, 64, em, 256)
    return rc, (json.loads(out.value.decode()) if rc == 0 else None), ec.value.decode(), em.value.decode()


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="a2h_cfg_v3_test_") as tdir:
        tmp = Path(tdir)
        lib = build_config_dll(tmp)
        try:
            # 1. Fresh install default Schema v3 config
            d1 = tmp / "fresh"
            d1.mkdir()
            rc, cfg, mig = load_or_migrate(lib, d1)
            assert rc == 0 and not mig
            assert cfg["schema"] == 3 and cfg["revision"] == 1 and cfg["mode"] == "whitelist"
            assert cfg["logging"] is True and len(cfg["whitelist"]) == 6
            assert cfg["routes"]["bluetooth"]["latency_offset_ms"] == 160
            assert cfg["routes"]["bluetooth"]["device_offsets"] == {}
            assert cfg["routes"]["usb"]["latency_offset_ms"] == 20
            assert cfg["routes"]["usb"]["device_offsets"] == {}
            assert cfg["dsp"] == {"sink_policy": "auto", "follow_media_volume": True, "gain_scale": 1.0}
            print("  [PASS] 1. Fresh Schema v3 default config generation + JSON round-trip")

            # 2. Lossless Lite v2 (exact live device rev=312!) -> Schema v3 migration + .v2_backup/
            d_v2 = tmp / "mig_v2_live312"
            d_v2.mkdir()
            live_v2_cfg = {
                "schema": 2,
                "revision": 312,
                "mode": "whitelist",
                "logging": True,
                "whitelist": [
                    {"package": "com.kugou.android", "enabled": False},
                    {"package": "com.tencent.qqmusic", "enabled": False},
                    {"package": "com.netease.cloudmusic", "enabled": True},
                    {"package": "cn.kuwo.player", "enabled": True},
                    {"package": "com.miui.player", "enabled": False},
                    {"package": "com.luna.music", "enabled": False},
                    {"package": "com.kugou.android.lite", "enabled": True},
                    {"package": "com.ss.android.ugc.aweme", "enabled": False},
                ],
                "routes": {
                    "speaker": {"enabled": True},
                    "background": {"enabled": False, "keep_on_screen_off": True, "pause_when_silent": True},
                    "bluetooth": {"enabled": False, "auto_codec_compensation": True, "latency_offset_ms": 180},
                    "usb": {"enabled": False, "preserve_hires_direct": True, "latency_offset_ms": 25},
                },
            }
            raw_v2 = json.dumps(live_v2_cfg, indent=2) + "\n"
            (d_v2 / "config.json").write_text(raw_v2, encoding="utf-8")

            rc, cfg, mig = load_or_migrate(lib, d_v2)
            assert rc == 0 and mig, f"v2->v3 migration failed: rc={rc} mig={mig}"
            assert cfg["schema"] == 3
            assert cfg["revision"] == 312, f"MUST preserve exact rev=312, got {cfg['revision']}"
            assert cfg["mode"] == "whitelist" and cfg["logging"] is True
            assert cfg["whitelist"] == live_v2_cfg["whitelist"]
            assert cfg["routes"]["bluetooth"]["latency_offset_ms"] == 180
            assert cfg["routes"]["bluetooth"]["device_offsets"] == {}
            assert cfg["routes"]["usb"]["latency_offset_ms"] == 25
            assert cfg["dsp"] == {"sink_policy": "auto", "follow_media_volume": True, "gain_scale": 1.0}
            assert (d_v2 / ".v2_backup/config.json").read_text(encoding="utf-8") == raw_v2
            assert (d_v2 / "config.v2.bak.json").read_text(encoding="utf-8") == raw_v2

            # Reloading now reads v3 directly without re-migrating or touching backup
            rc2, cfg2, mig2 = load_or_migrate(lib, d_v2)
            assert rc2 == 0 and not mig2 and cfg2 == cfg
            # Commit on top of rev 312 -> rev 313 with device_offsets & dsp settings
            rc3, cfg3, _, _ = commit(
                lib, d_v2,
                {
                    "expected_revision": 312,
                    "routes": {
                        "background": {"enabled": True},
                        "bluetooth": {"enabled": True, "device_offsets": {"AirPods 5": 145}},
                        "usb": {"enabled": True, "device_offsets": {"HiBy FC3": 15}},
                    },
                    "dsp": {"sink_policy": "tdm_a2h", "follow_media_volume": False, "gain_scale": 1.25},
                },
            )
            assert rc3 == 0 and cfg3["revision"] == 313 and cfg3["schema"] == 3
            assert cfg3["routes"]["background"]["enabled"] is True
            assert cfg3["routes"]["bluetooth"]["device_offsets"] == {"AirPods 5": 145}
            assert cfg3["routes"]["usb"]["device_offsets"] == {"HiBy FC3": 15}
            assert cfg3["dsp"] == {"sink_policy": "tdm_a2h", "follow_media_volume": False, "gain_scale": 1.25}
            print("  [PASS] 2. Lossless Lite v2 (rev=312) -> Schema v3 migration + dual atomic backups + rev 313 commit")

            # 3. v2 out-of-range offset clamping (e.g. BT=800 -> 500, USB=400 -> 200)
            d_clamp = tmp / "mig_v2_clamp"
            d_clamp.mkdir()
            v2_big = json.loads(raw_v2)
            v2_big["routes"]["bluetooth"]["latency_offset_ms"] = 800
            v2_big["routes"]["usb"]["latency_offset_ms"] = 400
            (d_clamp / "config.json").write_text(json.dumps(v2_big), encoding="utf-8")
            rc, cfg_c, mig_c = load_or_migrate(lib, d_clamp)
            assert rc == 0 and mig_c
            assert cfg_c["routes"]["bluetooth"]["latency_offset_ms"] == 500
            assert cfg_c["routes"]["usb"]["latency_offset_ms"] == 200
            print("  [PASS] 3. v2->v3 legacy offset clamping (BT 800->500, USB 400->200)")

            # 4. v1.5.9.8 committed.v1 (A2H_CONFIG 3) -> Schema v3 + .v1_backup/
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
                "1|tv.danmaku.bili",
            ]) + "\n"
            (d2 / "committed.v1").write_text(committed_v3, encoding="utf-8")
            (d2 / "state").write_text("enabled\n", encoding="utf-8")
            rc, cfg, mig = load_or_migrate(lib, d2)
            assert rc == 0 and mig
            assert cfg["schema"] == 3 and cfg["revision"] == 91
            assert cfg["mode"] == "global" and cfg["logging"] is False
            assert (d2 / ".v1_backup/committed.v1").is_file()
            print("  [PASS] 4. v1.5.9.8 committed.v1 -> Schema v3 migration + .v1_backup/")

            # 5. Legacy files fallback migration
            d3 = tmp / "mig_legacy"
            d3.mkdir()
            (d3 / "state").write_text("disabled\n", encoding="utf-8")
            (d3 / "revision").write_text("42\n", encoding="utf-8")
            (d3 / "log_enabled").write_text("enabled\n", encoding="utf-8")
            (d3 / "packages.txt").write_text("com.miui.player\n\ncom.luna.music\n", encoding="utf-8")
            (d3 / "package_states").write_text("1\n0\n0\n", encoding="utf-8")
            rc, cfg, mig = load_or_migrate(lib, d3)
            assert rc == 0 and mig and cfg["schema"] == 3 and cfg["revision"] == 42
            print("  [PASS] 5. Legacy file fallback migration -> Schema v3")

            # 6. CAS expected_revision conflict (rc=73) & pool capacity (rc=79)
            rc, _, ec, _ = commit(lib, d2, {"expected_revision": 90, "mode": "whitelist"})
            assert rc == 73 and ec == "revision_conflict"
            rc, cfg, _, _ = commit(lib, d2, {"expected_revision": 91, "mode": "whitelist", "logging": True})
            assert rc == 0 and cfg["revision"] == 92

            big_wl = [{"package": f"com.example.musicapp.slot{i:02d}.player", "enabled": True} for i in range(25)]
            rc, _, ec, _ = commit(lib, d2, {"expected_revision": 92, "whitelist": big_wl}, pool_max=624)
            assert rc == 79 and ec == "pool_capacity_exceeded"
            for item in big_wl[10:]:
                item["enabled"] = False
            rc, cfg, _, _ = commit(lib, d2, {"expected_revision": 92, "whitelist": big_wl}, pool_max=624)
            assert rc == 0 and cfg["revision"] == 93
            raw_cfg = json.dumps(cfg).encode()
            pbuf = (C.c_uint8 * 624)()
            used = C.c_size_t(0)
            act = C.c_size_t(0)
            assert lib.t_pack_pool_json(raw_cfg, len(raw_cfg), pbuf, 624, C.byref(used), C.byref(act)) == 0
            assert act.value == 10
            print(f"  [PASS] 6. CAS conflict (rc=73) + pool overflow (rc=79) + packed NUL pool ({used.value}/624B)")

            # 7. Validation rejection (rc=2): duplicates, bad packages, bad dsp gain_scale / sink_policy / BT > 500
            for bad_payload in (
                {"whitelist": [{"package": "com.a.b", "enabled": True}, {"package": "com.a.b", "enabled": False}]},
                {"whitelist": [{"package": "1.bad.pkg", "enabled": True}]},
                {"dsp": {"gain_scale": 0.1}},
                {"dsp": {"gain_scale": 3.0}},
                {"dsp": {"sink_policy": "fake_pwle"}},
                {"routes": {"bluetooth": {"latency_offset_ms": 501}}},
                {"routes": {"usb": {"latency_offset_ms": 201}}},
                '{"schema":1,"mode":"off"}',
            ):
                rc, _, _, _ = commit(lib, d2, bad_payload)
                assert rc == 2, f"Expected rc=2 for {bad_payload!r}, got {rc}"
            print("  [PASS] 7. Validation rejection (duplicates, bad pkg, out-of-range dsp/bt/usb, bad schema -> rc=2)")

            print("\nALL CONFIG & MIGRATION v3 TESTS PASSED (7/7 suites)")
            return 0
        finally:
            C.windll.kernel32.FreeLibrary(C.c_void_p(lib._handle))


if __name__ == "__main__":
    raise SystemExit(main())
