#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Host unit tests for A2H 音乐触感 (v3.0.0) DSP core, A2FP framing,
3x 36-tap polyphase FIR upsampler, 0..600 ms delay ring, Q9.14 f0 decode,
12-control CS35L43 isolation verifier, Non-Adoption lease state machine,
scope generation stale-frame drop, and staged ARM64/DEX artifacts."""
from __future__ import annotations

import ctypes as C
import math
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]          # .../A2HHook_Full
WORKSPACE = ROOT.parent                              # .../K80UU
NDK = WORKSPACE / ".tools/android-ndk-r26d"
TOOLS = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin"
CLANG = TOOLS / "clang.exe"
LLD = TOOLS / "ld.lld.exe"


class A2fpHeader(C.Structure):
    _pack_ = 1
    _fields_ = [
        ("magic", C.c_uint32),
        ("version", C.c_uint16),
        ("hdr_bytes", C.c_uint16),
        ("kind", C.c_uint16),
        ("channels", C.c_uint16),
        ("sample_rate", C.c_uint32),
        ("frames", C.c_uint16),
        ("gain_q16", C.c_uint16),
        ("flags", C.c_uint32),
        ("seq", C.c_uint64),
        ("scope_gen", C.c_uint64),
        ("hw_frame", C.c_uint64),
        ("hw_ns", C.c_uint64),
        ("conv_ns", C.c_uint64),
    ]


class Cs35l43Snapshot(C.Structure):
    _fields_ = [
        ("b_asprx1_slot", C.c_int32),
        ("t_asprx1_slot", C.c_int32),
        ("b_dsp_rx1_src", C.c_char * 24),
        ("b_dsp_rx2_src", C.c_char * 24),
        ("t_dsp_rx1_src", C.c_char * 24),
        ("t_dsp_rx2_src", C.c_char * 24),
        ("b_dsp_rx3_src", C.c_char * 24),
        ("t_dsp_rx3_src", C.c_char * 24),
        ("b_pcm_src", C.c_char * 24),
        ("t_pcm_src", C.c_char * 24),
        ("b_hr_pcm_src", C.c_char * 24),
        ("t_hr_pcm_src", C.c_char * 24),
    ]


class Cs35l43Verdict(C.Structure):
    _fields_ = [
        ("ok", C.c_bool),
        ("passed_count", C.c_uint32),
        ("total_count", C.c_uint32),
        ("failed_mask", C.c_uint32),
        ("failed_control", C.c_char * 40),
    ]


class LeaseRecord(C.Structure):
    _pack_ = 1
    _fields_ = [
        ("magic", C.c_uint32),
        ("version", C.c_uint16),
        ("size", C.c_uint16),
        ("owner_token", C.c_uint8 * 16),
        ("generation", C.c_uint64),
        ("boot_id", C.c_char * 37),
        ("pad0", C.c_uint8 * 3),
        ("pid", C.c_int32),
        ("starttime", C.c_uint64),
        ("guardian_pid", C.c_int32),
        ("guardian_start", C.c_uint64),
        ("acquired_mono_ns", C.c_uint64),
        ("baseline_source", C.c_uint32),
        ("baseline_slot", C.c_uint32),
        ("baseline_ch3_dl3", C.c_uint32),
        ("baseline_ch4_dl3", C.c_uint32),
        ("baseline_dvl", C.c_uint32),
        ("baseline_svc", C.c_uint32),
        ("active_mask", C.c_uint32),
        ("reserved", C.c_uint32),
        ("sha256", C.c_uint8 * 32),
    ]


class LeaseProbeInput(C.Structure):
    _fields_ = [
        ("any_foreign_elem_lock", C.c_bool),
        ("haptics_source", C.c_uint32),
        ("asp_a2h_slot", C.c_uint32),
        ("ch3_dl3_on", C.c_uint32),
        ("ch4_dl3_on", C.c_uint32),
        ("dsp_bypass", C.c_bool),
        ("bus_4ch_master_dspa_ok", C.c_bool),
        ("cs35l43", Cs35l43Snapshot),
        ("lock_file_present", C.c_bool),
        ("lock_file_nlink_ok", C.c_bool),
        ("lock_file_sha_ok", C.c_bool),
        ("lock_same_boot_id", C.c_bool),
        ("lock_same_owner_token", C.c_bool),
        ("lock_holder_alive", C.c_bool),
        ("lock_guardian_alive", C.c_bool),
    ]


WRAPPER_C = r"""
#include "dsp_core.h"

int _fltused = 1;

static a2h_polyphase_upsampler_t g_up;
static a2h_delay_ring_t          g_ring;
static a2h_dc_blocker_t          g_dc;
static a2h_gain_ramp_t           g_ramp;
static a2h_haptic_synth_t        g_synth;
static a2h_scope_state_t         g_scope;
static a2h_vibe_watchdog_t       g_vibe_wd;

__declspec(dllexport) int t_sizeof_a2fp(void) { return (int)sizeof(a2fp_header_t); }
__declspec(dllexport) int t_sizeof_lease(void) { return (int)sizeof(a2h_dsp_lease_record_t); }

__declspec(dllexport) int t_a2fp_valid(const a2fp_header_t *h) {
    return a2fp_header_is_valid(h) ? 1 : 0;
}
__declspec(dllexport) size_t t_a2fp_payload(const a2fp_header_t *h) {
    return a2fp_header_payload_bytes(h);
}

__declspec(dllexport) void t_scope_init(uint64_t gen) {
    a2h_scope_state_init(&g_scope, gen);
}
__declspec(dllexport) int t_scope_handle(const a2fp_header_t *h, int *need_park, int *need_flush) {
    bool p = false, f = false;
    bool r = a2h_scope_state_handle_header(&g_scope, h, &p, &f);
    if (need_park) *need_park = p ? 1 : 0;
    if (need_flush) *need_flush = f ? 1 : 0;
    return r ? 1 : 0;
}
__declspec(dllexport) void t_scope_stats(uint64_t *accepted, uint64_t *dropped, uint64_t *raw_zero) {
    if (accepted) *accepted = g_scope.accepted_packets;
    if (dropped) *dropped = g_scope.dropped_stale_packets;
    if (raw_zero) *raw_zero = g_scope.raw_zero_packets;
}

__declspec(dllexport) int t_decode_f0(const char *hex, double *out_hz) {
    return a2h_decode_f0_q9_14(hex, out_hz) ? 1 : 0;
}

__declspec(dllexport) void t_up_reset(void) { a2h_upsampler_reset(&g_up); }
__declspec(dllexport) size_t t_up_process(const int16_t *in_mono, size_t n, int16_t *out_st, size_t cap) {
    return a2h_upsampler_process_mono16_to_stereo48(&g_up, in_mono, n, out_st, cap);
}

__declspec(dllexport) void t_ring_init(uint32_t delay_ms) { a2h_delay_ring_init(&g_ring, delay_ms); }
__declspec(dllexport) void t_ring_set(uint32_t delay_ms) { a2h_delay_ring_set_delay_ms(&g_ring, delay_ms); }
__declspec(dllexport) void t_ring_flush(void) { a2h_delay_ring_flush(&g_ring); }
__declspec(dllexport) void t_ring_process(const int16_t *in_st, int16_t *out_st, size_t frames) {
    a2h_delay_ring_process_stereo(&g_ring, in_st, out_st, frames);
}

__declspec(dllexport) void t_dc_init(double sr) { a2h_dc_blocker_init(&g_dc, sr); }
__declspec(dllexport) void t_dc_process(int16_t *st, size_t frames) {
    a2h_dc_blocker_process_stereo(&g_dc, st, frames);
}
__declspec(dllexport) void t_fade_bridge(int16_t l, int16_t r, int16_t *out_st, size_t frames) {
    a2h_generate_fade_out_bridge(l, r, out_st, frames);
}

__declspec(dllexport) void t_ramp_init(int follow, float scale) {
    a2h_gain_ramp_init(&g_ramp, follow != 0, scale);
}
__declspec(dllexport) void t_ramp_target(uint16_t q16) {
    a2h_gain_ramp_set_target_q16(&g_ramp, q16);
}
__declspec(dllexport) void t_ramp_process(int16_t *st, size_t frames) {
    a2h_gain_ramp_process_stereo(&g_ramp, st, frames);
}

__declspec(dllexport) void t_synth_init(double f0, double sr) { a2h_synth_init(&g_synth, f0, sr); }
__declspec(dllexport) void t_synth_process(const int16_t *in_st, int16_t *out_st, size_t frames) {
    a2h_synth_process_stereo(&g_synth, in_st, out_st, frames);
}
__declspec(dllexport) int t_synth_poll_owt(uint8_t *mag, uint16_t *period_ms) {
    return a2h_synth_poll_owt_frame(&g_synth, mag, period_ms) ? 1 : 0;
}

__declspec(dllexport) int t_verify_cs35l43(const a2h_cs35l43_snapshot_t *snap, a2h_cs35l43_verdict_t *v) {
    return a2h_verify_cs35l43_isolation(snap, v) ? 1 : 0;
}

__declspec(dllexport) void t_lease_sign(a2h_dsp_lease_record_t *rec) {
    a2h_lease_record_sign(rec);
}
__declspec(dllexport) int t_lease_verify(const a2h_dsp_lease_record_t *rec) {
    return a2h_lease_record_verify(rec) ? 1 : 0;
}
__declspec(dllexport) int t_lease_eval(const a2h_lease_probe_input_t *in,
                                       a2h_cs35l43_verdict_t *iso,
                                       int *can_clean,
                                       char *reason, size_t cap) {
    bool c = false;
    a2h_probe_status_t st = a2h_lease_evaluate_non_adoption(in, iso, &c, reason, cap);
    if (can_clean) *can_clean = c ? 1 : 0;
    return (int)st;
}
typedef struct {
    const int *seq;
    size_t     len;
    size_t     pos;
    uint32_t   sleep_calls;
    uint32_t   slept_ms;
} mock_vibe_ctx_t;

static int mock_vibe_read(void *vp) {
    mock_vibe_ctx_t *m = (mock_vibe_ctx_t *)vp;
    if (!m || !m->seq || m->len == 0) return 0;
    size_t idx = (m->pos < m->len) ? m->pos : (m->len - 1u);
    m->pos++;
    return m->seq[idx];
}

static void mock_vibe_sleep(void *vp, uint32_t ms) {
    mock_vibe_ctx_t *m = (mock_vibe_ctx_t *)vp;
    if (m) {
        m->sleep_calls++;
        m->slept_ms += ms;
    }
}

__declspec(dllexport) int t_wait_vibe_idle(const int *seq, size_t len,
                                           uint32_t max_wait_ms, uint32_t poll_ms,
                                           uint32_t *out_waited, uint32_t *out_sleeps) {
    mock_vibe_ctx_t m = { seq, len, 0, 0, 0 };
    uint32_t waited = 0;
    bool ok = a2h_dsp_test_wait_vibe_idle(mock_vibe_read, mock_vibe_sleep, &m,
                                          max_wait_ms, poll_ms, &waited);
    if (out_waited) *out_waited = waited;
    if (out_sleeps) *out_sleeps = m.sleep_calls;
    return ok ? 1 : 0;
}

__declspec(dllexport) const char *t_dsp_test_fail_msg(int write_errno, int start_failed,
                                                      int restored_ok, int hw_advanced) {
    return a2h_dsp_test_failure_message(write_errno, start_failed != 0,
                                        restored_ok != 0, hw_advanced != 0);
}

__declspec(dllexport) void t_vbst_soft_limit(int16_t *st, size_t frames) {
    a2h_vbst_soft_limit_stereo(st, frames);
}

__declspec(dllexport) void t_vibe_wd_reset(void) {
    a2h_vibe_watchdog_reset(&g_vibe_wd);
}

__declspec(dllexport) int t_vibe_wd_step(int vibe_state, int is_tdm, int armed,
                                         int pcm_started, int sink_running,
                                         int host_yielded, int boundary_yielded,
                                         int parked, uint64_t now_ms, int *out_yielded) {
    a2h_vibe_watchdog_action_t act = a2h_vibe_watchdog_step(
        &g_vibe_wd, vibe_state, is_tdm != 0, armed != 0, pcm_started != 0,
        sink_running != 0, host_yielded != 0, boundary_yielded != 0,
        parked != 0, now_ms);
    if (out_yielded) *out_yielded = g_vibe_wd.vibe_yielded ? 1 : 0;
    return (int)act;
}
"""


EXPORTS = [
    "t_sizeof_a2fp", "t_sizeof_lease", "t_a2fp_valid", "t_a2fp_payload",
    "t_scope_init", "t_scope_handle", "t_scope_stats", "t_decode_f0",
    "t_up_reset", "t_up_process",
    "t_ring_init", "t_ring_set", "t_ring_flush", "t_ring_process",
    "t_dc_init", "t_dc_process", "t_fade_bridge",
    "t_ramp_init", "t_ramp_target", "t_ramp_process",
    "t_synth_init", "t_synth_process", "t_synth_poll_owt",
    "t_verify_cs35l43", "t_lease_sign", "t_lease_verify", "t_lease_eval",
    "t_wait_vibe_idle", "t_dsp_test_fail_msg",
    "t_vbst_soft_limit", "t_vibe_wd_reset", "t_vibe_wd_step",
]


def build_dsp_host_dll(tmp: Path) -> C.CDLL:
    wrapper = tmp / "wrapper.c"
    wrapper.write_text(WRAPPER_C, encoding="utf-8")
    sources = [ROOT / "native/dsp/dsp_core.c", wrapper]
    objs = []
    inc_a2h = str(ROOT / "native/include")
    inc_dsp = str(ROOT / "native/dsp")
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
                "-I", inc_a2h,
                "-I", inc_dsp,
                "-c", str(src),
                "-o", str(obj),
            ],
            check=True,
        )
        objs.append(str(obj))

    dll = tmp / "a2h_dsp_unit.dll"
    subprocess.run(
        [
            str(LLD),
            "-flavor", "link",
            "/dll", "/noentry", "/nodefaultlib", "/machine:x64",
            *[f"/export:{e}" for e in EXPORTS],
            *objs,
            f"/out:{dll}",
        ],
        check=True,
    )
    lib = C.CDLL(str(dll))

    lib.t_sizeof_a2fp.restype = C.c_int
    lib.t_sizeof_lease.restype = C.c_int
    lib.t_a2fp_valid.argtypes = [C.POINTER(A2fpHeader)]
    lib.t_a2fp_valid.restype = C.c_int
    lib.t_a2fp_payload.argtypes = [C.POINTER(A2fpHeader)]
    lib.t_a2fp_payload.restype = C.c_size_t
    lib.t_scope_init.argtypes = [C.c_uint64]
    lib.t_scope_handle.argtypes = [C.POINTER(A2fpHeader), C.POINTER(C.c_int), C.POINTER(C.c_int)]
    lib.t_scope_handle.restype = C.c_int
    lib.t_scope_stats.argtypes = [C.POINTER(C.c_uint64), C.POINTER(C.c_uint64), C.POINTER(C.c_uint64)]
    lib.t_decode_f0.argtypes = [C.c_char_p, C.POINTER(C.c_double)]
    lib.t_decode_f0.restype = C.c_int
    lib.t_up_process.argtypes = [C.POINTER(C.c_int16), C.c_size_t, C.POINTER(C.c_int16), C.c_size_t]
    lib.t_up_process.restype = C.c_size_t
    lib.t_ring_init.argtypes = [C.c_uint32]
    lib.t_ring_set.argtypes = [C.c_uint32]
    lib.t_ring_process.argtypes = [C.POINTER(C.c_int16), C.POINTER(C.c_int16), C.c_size_t]
    lib.t_dc_init.argtypes = [C.c_double]
    lib.t_dc_process.argtypes = [C.POINTER(C.c_int16), C.c_size_t]
    lib.t_fade_bridge.argtypes = [C.c_int16, C.c_int16, C.POINTER(C.c_int16), C.c_size_t]
    lib.t_ramp_init.argtypes = [C.c_int, C.c_float]
    lib.t_ramp_target.argtypes = [C.c_uint16]
    lib.t_ramp_process.argtypes = [C.POINTER(C.c_int16), C.c_size_t]
    lib.t_synth_init.argtypes = [C.c_double, C.c_double]
    lib.t_synth_process.argtypes = [C.POINTER(C.c_int16), C.POINTER(C.c_int16), C.c_size_t]
    lib.t_synth_poll_owt.argtypes = [C.POINTER(C.c_uint8), C.POINTER(C.c_uint16)]
    lib.t_synth_poll_owt.restype = C.c_int
    lib.t_verify_cs35l43.argtypes = [C.POINTER(Cs35l43Snapshot), C.POINTER(Cs35l43Verdict)]
    lib.t_verify_cs35l43.restype = C.c_int
    lib.t_lease_sign.argtypes = [C.POINTER(LeaseRecord)]
    lib.t_lease_verify.argtypes = [C.POINTER(LeaseRecord)]
    lib.t_lease_verify.restype = C.c_int
    lib.t_lease_eval.argtypes = [
        C.POINTER(LeaseProbeInput), C.POINTER(Cs35l43Verdict),
        C.POINTER(C.c_int), C.c_char_p, C.c_size_t,
    ]
    lib.t_lease_eval.restype = C.c_int
    lib.t_wait_vibe_idle.argtypes = [
        C.POINTER(C.c_int), C.c_size_t, C.c_uint32, C.c_uint32,
        C.POINTER(C.c_uint32), C.POINTER(C.c_uint32),
    ]
    lib.t_wait_vibe_idle.restype = C.c_int
    lib.t_dsp_test_fail_msg.argtypes = [C.c_int, C.c_int, C.c_int, C.c_int]
    lib.t_dsp_test_fail_msg.restype = C.c_char_p
    lib.t_vbst_soft_limit.argtypes = [C.POINTER(C.c_int16), C.c_size_t]
    lib.t_vibe_wd_step.argtypes = [
        C.c_int, C.c_int, C.c_int, C.c_int, C.c_int,
        C.c_int, C.c_int, C.c_int, C.c_uint64, C.POINTER(C.c_int),
    ]
    lib.t_vibe_wd_step.restype = C.c_int
    return lib


def make_clean_cs35l43(pcm_src: bytes = b"Zero") -> Cs35l43Snapshot:
    s = Cs35l43Snapshot()
    s.b_asprx1_slot = 1
    s.t_asprx1_slot = 0
    s.b_dsp_rx1_src = b"ASPRX1"
    s.b_dsp_rx2_src = b"ASPRX1"
    s.t_dsp_rx1_src = b"ASPRX1"
    s.t_dsp_rx2_src = b"ASPRX1"
    s.b_dsp_rx3_src = b"VBSTMON"
    s.t_dsp_rx3_src = b"VBSTMON"
    s.b_pcm_src = pcm_src
    s.t_pcm_src = pcm_src
    s.b_hr_pcm_src = b"DSP FS2"
    s.t_hr_pcm_src = b"DSP FS2"
    return s


def make_clean_lease_probe() -> LeaseProbeInput:
    p = LeaseProbeInput()
    p.any_foreign_elem_lock = False
    p.haptics_source = 0
    p.asp_a2h_slot = 0
    p.ch3_dl3_on = 0
    p.ch4_dl3_on = 0
    p.dsp_bypass = False
    p.bus_4ch_master_dspa_ok = True
    p.cs35l43 = make_clean_cs35l43(b"Zero")
    p.lock_file_present = False
    return p


class TestDspUnit(unittest.TestCase):
    _tmpdir: tempfile.TemporaryDirectory[str]
    lib: C.CDLL

    @classmethod
    def setUpClass(cls) -> None:
        cls._tmpdir = tempfile.TemporaryDirectory(prefix="a2h-dsp-test-", ignore_cleanup_errors=True)
        cls.lib = build_dsp_host_dll(Path(cls._tmpdir.name))

    @classmethod
    def tearDownClass(cls) -> None:
        if hasattr(cls, "lib"):
            handle = getattr(cls.lib, "_handle", None)
            del cls.lib
            if handle and sys.platform == "win32":
                k32 = C.WinDLL("kernel32", use_last_error=True)
                k32.FreeLibrary.argtypes = [C.c_void_p]
                k32.FreeLibrary(C.c_void_p(handle))
        cls._tmpdir.cleanup()

    def test_01_a2fp_framing_and_sizes(self) -> None:
        self.assertEqual(self.lib.t_sizeof_a2fp(), 64)
        self.assertEqual(C.sizeof(A2fpHeader), 64)
        self.assertEqual(self.lib.t_sizeof_lease(), 168)
        self.assertEqual(C.sizeof(LeaseRecord), 168)

        h = A2fpHeader(
            magic=0x50463241, version=1, hdr_bytes=64, kind=1,
            channels=1, sample_rate=16000, frames=480, gain_q16=65535,
            flags=2, seq=1, scope_gen=1, hw_frame=0, hw_ns=1000, conv_ns=1000,
        )
        self.assertEqual(self.lib.t_a2fp_valid(C.byref(h)), 1)
        self.assertEqual(self.lib.t_a2fp_payload(C.byref(h)), 960)
        self.assertLessEqual(64 + 480 * 4, 4096)  # <= PIPE_BUF

        # Reject invalid variants
        bad = A2fpHeader.from_buffer_copy(h)
        bad.magic = 0xDEADBEEF
        self.assertEqual(self.lib.t_a2fp_valid(C.byref(bad)), 0)

        bad = A2fpHeader.from_buffer_copy(h)
        bad.frames = 481  # > A2FP_MAX_PCM_FRAMES
        self.assertEqual(self.lib.t_a2fp_valid(C.byref(bad)), 0)

        bad = A2fpHeader.from_buffer_copy(h)
        bad.sample_rate = 44100
        self.assertEqual(self.lib.t_a2fp_valid(C.byref(bad)), 0)

        # Control packet SCOPE_MARK must have frames == 0
        ctrl = A2fpHeader(
            magic=0x50463241, version=1, hdr_bytes=64, kind=3,
            channels=1, sample_rate=16000, frames=0, seq=2, scope_gen=2,
        )
        self.assertEqual(self.lib.t_a2fp_valid(C.byref(ctrl)), 1)
        self.assertEqual(self.lib.t_a2fp_payload(C.byref(ctrl)), 0)
        ctrl.frames = 10
        self.assertEqual(self.lib.t_a2fp_valid(C.byref(ctrl)), 0)

    def test_02_scope_generation_stale_frame_drop(self) -> None:
        self.lib.t_scope_init(1)
        park, flush = C.c_int(0), C.c_int(0)

        def pkt(kind: int, gen: int, hw_ns: int, flags: int = 2) -> A2fpHeader:
            return A2fpHeader(
                magic=0x50463241, version=1, hdr_bytes=64, kind=kind,
                channels=1, sample_rate=16000, frames=160 if kind == 1 else 0,
                gain_q16=65535, flags=flags, seq=1, scope_gen=gen, hw_ns=hw_ns,
            )

        # Gen 1 accepted
        p = pkt(1, 1, 1000)
        self.assertEqual(self.lib.t_scope_handle(C.byref(p), C.byref(park), C.byref(flush)), 1)
        # Wrong gen dropped
        p = pkt(1, 99, 2000)
        self.assertEqual(self.lib.t_scope_handle(C.byref(p), C.byref(park), C.byref(flush)), 0)
        # SCOPE_MARK gen 2 -> must request park & flush
        m = pkt(3, 2, 0)
        self.assertEqual(self.lib.t_scope_handle(C.byref(m), C.byref(park), C.byref(flush)), 0)
        self.assertEqual(park.value, 1)
        self.assertEqual(flush.value, 1)
        # Any PCM while parked -> dropped!
        p = pkt(1, 1, 3000)
        self.assertEqual(self.lib.t_scope_handle(C.byref(p), C.byref(park), C.byref(flush)), 0)
        p = pkt(1, 2, 3500)
        self.assertEqual(self.lib.t_scope_handle(C.byref(p), C.byref(park), C.byref(flush)), 0)
        # SCOPE_DONE gen 2 with fence_ns = 5000 -> unparks & flushes
        d = pkt(4, 2, 5000)
        self.assertEqual(self.lib.t_scope_handle(C.byref(d), C.byref(park), C.byref(flush)), 0)
        self.assertEqual(park.value, 0)
        self.assertEqual(flush.value, 1)
        # Pre-fence gen 2 frame (hw_ns=4999 < 5000) -> dropped!
        p = pkt(1, 2, 4999)
        self.assertEqual(self.lib.t_scope_handle(C.byref(p), C.byref(park), C.byref(flush)), 0)
        # Post-fence gen 2 frame (hw_ns=5000 >= 5000) -> accepted!
        p = pkt(1, 2, 5000, flags=3)  # raw_zero + clock_stable
        self.assertEqual(self.lib.t_scope_handle(C.byref(p), C.byref(park), C.byref(flush)), 1)

        acc, drp, rz = C.c_uint64(), C.c_uint64(), C.c_uint64()
        self.lib.t_scope_stats(C.byref(acc), C.byref(drp), C.byref(rz))
        self.assertEqual(acc.value, 2)
        self.assertEqual(drp.value, 4)
        self.assertEqual(rz.value, 1)

    def test_03_polyphase_3x_36tap_fir_upsampler(self) -> None:
        # 1) DC unity gain & stereo duplication
        self.lib.t_up_reset()
        n_in = 128
        in_dc = (C.c_int16 * n_in)(*([10000] * n_in))
        out_dc = (C.c_int16 * (n_in * 3 * 2))()
        out_frames = self.lib.t_up_process(in_dc, n_in, out_dc, n_in * 3)
        self.assertEqual(out_frames, n_in * 3)
        for i in range(60, n_in * 3):
            self.assertAlmostEqual(out_dc[i * 2], 10000, delta=2)
            self.assertEqual(out_dc[i * 2], out_dc[i * 2 + 1])

        # 2) 130 Hz passband + >60 dB alias image rejection at 16k +- 130 Hz
        self.lib.t_up_reset()
        n_tone = 1600  # 100 ms @ 16 kHz
        in_tone = (C.c_int16 * n_tone)(
            *[int(round(20000.0 * math.sin(2.0 * math.pi * 130.0 * i / 16000.0))) for i in range(n_tone)]
        )
        out_tone = (C.c_int16 * (n_tone * 3 * 2))()
        self.lib.t_up_process(in_tone, n_tone, out_tone, n_tone * 3)

        # Measure DFT magnitude at 130 Hz vs image frequencies 15870 Hz & 16130 Hz on steady tail
        steady = [out_tone[i * 2] for i in range(240, n_tone * 3)]
        N = len(steady)

        def dft_mag(freq_hz: float) -> float:
            re = sum(steady[k] * math.cos(2.0 * math.pi * freq_hz * k / 48000.0) for k in range(N))
            im = sum(steady[k] * math.sin(2.0 * math.pi * freq_hz * k / 48000.0) for k in range(N))
            return 2.0 * math.hypot(re, im) / N

        mag_130 = dft_mag(130.0)
        mag_img1 = dft_mag(15870.0)
        mag_img2 = dft_mag(16130.0)
        self.assertGreater(mag_130, 19500.0)
        rej1_db = 20.0 * math.log10(mag_130 / max(mag_img1, 1e-6))
        rej2_db = 20.0 * math.log10(mag_130 / max(mag_img2, 1e-6))
        self.assertGreater(rej1_db, 65.0)
        self.assertGreater(rej2_db, 65.0)

        # 3) Chunk-boundary bit-exactness
        self.lib.t_up_reset()
        out_chunked = (C.c_int16 * (n_tone * 3 * 2))()
        pos = 0
        for step in (37, 113, 250, 480, 720):
            sub_in = (C.c_int16 * step)(*[in_tone[pos + k] for k in range(step)])
            sub_out = (C.c_int16 * (step * 3 * 2))()
            self.lib.t_up_process(sub_in, step, sub_out, step * 3)
            for k in range(step * 3 * 2):
                out_chunked[pos * 6 + k] = sub_out[k]
            pos += step
        self.assertEqual(list(out_tone), list(out_chunked))

    def test_04_delay_ring_0_to_600ms_and_flush(self) -> None:
        # 160 ms AAC delay = 7,680 frames @ 48 kHz
        for delay_ms in (0, 160, 600):
            delay_frames = delay_ms * 48
            total = delay_frames + 512
            self.lib.t_ring_init(delay_ms)
            in_buf = (C.c_int16 * (total * 2))()
            out_buf = (C.c_int16 * (total * 2))()
            in_buf[10 * 2] = 12345
            in_buf[10 * 2 + 1] = -23456
            self.lib.t_ring_process(in_buf, out_buf, total)
            idx = 10 + delay_frames
            self.assertEqual(out_buf[idx * 2], 12345)
            self.assertEqual(out_buf[idx * 2 + 1], -23456)
            if delay_frames > 0:
                self.assertEqual(out_buf[10 * 2], 0)

        # Flush must erase queued tail immediately (zero stale song tail after pause!)
        self.lib.t_ring_init(200)  # 9600 frames
        loud = (C.c_int16 * (4800 * 2))(*([15000] * (4800 * 2)))
        out = (C.c_int16 * (4800 * 2))()
        self.lib.t_ring_process(loud, out, 4800)
        self.lib.t_ring_flush()
        zeros = (C.c_int16 * (9600 * 2))()
        out2 = (C.c_int16 * (9600 * 2))()
        self.lib.t_ring_process(zeros, out2, 9600)
        self.assertEqual(max(abs(v) for v in out2), 0)

    def test_05_dc_blocker_ramp_and_fade_bridge(self) -> None:
        # DC blocker removes constant offset while preserving 130 Hz AC
        self.lib.t_dc_init(48000.0)
        n = 48000 * 2  # 2 seconds
        buf = (C.c_int16 * (n * 2))()
        for i in range(n):
            v = 1000 + int(round(10000.0 * math.sin(2.0 * math.pi * 130.0 * i / 48000.0)))
            buf[i * 2] = v
            buf[i * 2 + 1] = v
        self.lib.t_dc_process(buf, n)
        tail = [buf[i * 2] for i in range(n - 4800, n)]
        mean_dc = abs(sum(tail) / len(tail))
        peak_ac = max(abs(x) for x in tail)
        self.assertLess(mean_dc, 40.0)
        self.assertGreater(peak_ac, 9500)

        # Fade-out bridge decays cleanly to 0 without step click
        bridge = (C.c_int16 * (480 * 2))()
        self.lib.t_fade_bridge(8000, -8000, bridge, 480)
        # Check last sample (index 479) - fading to 0. 
        # With 480 samples, the bridge generator should ramp to zero at the last sample.
        self.assertEqual(bridge[479 * 2], 0)
        self.assertEqual(bridge[479 * 2 + 1], 0)

        # Gain ramp fade-in starts at 0 and converges to half gain when q16 = 32768
        self.lib.t_ramp_init(1, 1.0)
        self.lib.t_ramp_target(32768)
        sig = (C.c_int16 * (2400 * 2))(*([10000] * (2400 * 2)))
        self.lib.t_ramp_process(sig, 2400)
        self.assertEqual(sig[0], 0)
        self.assertAlmostEqual(sig[2399 * 2], 5000, delta=60)

    def test_06_q9_14_f0_stored_decode(self) -> None:
        hz = C.c_double(0.0)
        # K80U real baseline: 0x00208000 = 130.0 Hz (NOT 170 Hz!)
        self.assertEqual(self.lib.t_decode_f0(b"00208000\n", C.byref(hz)), 1)
        self.assertAlmostEqual(hz.value, 130.0, places=4)

        self.assertEqual(self.lib.t_decode_f0(b"0x002A8000", C.byref(hz)), 1)
        self.assertAlmostEqual(hz.value, 170.0, places=4)

        self.assertEqual(self.lib.t_decode_f0(b"000C8000", C.byref(hz)), 1)
        self.assertAlmostEqual(hz.value, 50.0, places=4)

        # Invalid / out-of-range -> false + 150.0 Hz fallback
        for bad in (b"", b"0", b"00010000", b"00900000", b"not_hex"):
            self.assertEqual(self.lib.t_decode_f0(bad, C.byref(hz)), 0)
            self.assertAlmostEqual(hz.value, 150.0, places=4)

    def test_07_fallback_synth_bw4_vbst_ceiling_and_owt(self) -> None:
        self.lib.t_synth_init(130.0, 48000.0)
        n = 4800  # 100 ms
        # 1) Subsonic 20 Hz should be heavily attenuated by BW4 58 Hz HPF
        in_sub = (C.c_int16 * (n * 2))()
        out_sub = (C.c_int16 * (n * 2))()
        for i in range(n):
            v = int(round(28000.0 * math.sin(2.0 * math.pi * 20.0 * i / 48000.0)))
            in_sub[i * 2] = v
            in_sub[i * 2 + 1] = v
        self.lib.t_synth_process(in_sub, out_sub, n)
        sub_rms = math.sqrt(sum(out_sub[i * 2] ** 2 for i in range(1200, n)) / (n - 1200))

        # 2) 100 Hz bass beat should produce strong tactile output strictly <= 7460 ceiling!
        self.lib.t_synth_init(130.0, 48000.0)
        in_bass = (C.c_int16 * (n * 2))()
        out_bass = (C.c_int16 * (n * 2))()
        for i in range(n):
            v = int(round(28000.0 * math.sin(2.0 * math.pi * 100.0 * i / 48000.0)))
            in_bass[i * 2] = v
            in_bass[i * 2 + 1] = v
        self.lib.t_synth_process(in_bass, out_bass, n)
        bass_peak = max(abs(out_bass[i * 2]) for i in range(n))
        bass_rms = math.sqrt(sum(out_bass[i * 2] ** 2 for i in range(1200, n)) / (n - 1200))

        self.assertGreater(bass_rms, sub_rms * 3.0)
        self.assertGreater(bass_peak, 2000)
        self.assertLessEqual(bass_peak, 7460)  # -0.8 dBmfs CS40L26A VBST brownout ceiling!

        mag, period = C.c_uint8(0), C.c_uint16(0)
        self.assertEqual(self.lib.t_synth_poll_owt(C.byref(mag), C.byref(period)), 1)
        self.assertEqual(period.value, 8)  # 1000/130 -> 8 ms (125 Hz)
        self.assertGreater(mag.value, 30)

    def test_08_cs35l43_12_isolation_checks(self) -> None:
        v = Cs35l43Verdict()
        for pcm_mode in (b"DSP", b"Zero"):
            snap = make_clean_cs35l43(pcm_mode)
            self.assertEqual(self.lib.t_verify_cs35l43(C.byref(snap), C.byref(v)), 1)
            self.assertTrue(v.ok)
            self.assertEqual(v.passed_count, 12)
            self.assertEqual(v.failed_mask, 0)

        # Mutate each of the 12 controls one by one (including ASPRX3 Slot 2 hazard!)
        mutations = [
            (0, "b_asprx1_slot", 2, b"B ASPRX1 Slot Position"),
            (1, "t_asprx1_slot", 2, b"T ASPRX1 Slot Position"),
            (2, "b_dsp_rx1_src", b"ASPRX3", b"B DSP RX1 Source"),
            (3, "b_dsp_rx2_src", b"ASPRX3", b"B DSP RX2 Source"),
            (4, "t_dsp_rx1_src", b"ASPRX3", b"T DSP RX1 Source"),
            (5, "t_dsp_rx2_src", b"ASPRX3", b"T DSP RX2 Source"),
            (6, "b_dsp_rx3_src", b"ASPRX3", b"B DSP RX3 Source"),
            (7, "t_dsp_rx3_src", b"ASPRX3", b"T DSP RX3 Source"),
            (8, "b_pcm_src", b"ASPRX3", b"B PCM Source"),
            (9, "t_pcm_src", b"ASPRX3", b"T PCM Source"),
            (10, "b_hr_pcm_src", b"ASPRX3", b"B High Rate PCM Source"),
            (11, "t_hr_pcm_src", b"ASPRX3", b"T High Rate PCM Source"),
        ]
        for idx, field, bad_val, expected_ctl in mutations:
            snap = make_clean_cs35l43(b"DSP")
            setattr(snap, field, bad_val)
            self.assertEqual(self.lib.t_verify_cs35l43(C.byref(snap), C.byref(v)), 0)
            self.assertFalse(v.ok)
            self.assertEqual(v.passed_count, 11)
            self.assertEqual(v.failed_mask, 1 << idx)
            self.assertEqual(v.failed_control, expected_ctl)

    def test_09_non_adoption_lease_state_machine_and_a2dl_sha(self) -> None:
        # 1) A2DL record sign/verify + tamper detection
        rec = LeaseRecord()
        rec.generation = 7
        rec.boot_id = b"11111111-2222-3333-4444-555555555555"
        rec.pid = 4310
        rec.starttime = 987654
        rec.guardian_pid = 4312
        rec.guardian_start = 987660
        self.lib.t_lease_sign(C.byref(rec))
        self.assertEqual(rec.magic, 0x4C443241)
        self.assertEqual(self.lib.t_lease_verify(C.byref(rec)), 1)

        rec.pid = 4311  # tamper 1 bit
        self.assertEqual(self.lib.t_lease_verify(C.byref(rec)), 0)

        # 2) Non-Adoption truth table
        iso = Cs35l43Verdict()
        can_clean = C.c_int(0)
        reason = C.create_string_buffer(128)

        # Clean baseline -> OK (0)
        p = make_clean_lease_probe()
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 0)
        self.assertEqual(can_clean.value, 0)

        # Foreign ELEM_LOCK -> BUSY_FOREIGN (2)
        p = make_clean_lease_probe()
        p.any_foreign_elem_lock = True
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 2)

        # Haptics Source != Off (RichTap PCM or stock A2H) -> BUSY_FOREIGN (2)
        p = make_clean_lease_probe()
        p.haptics_source = 1
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 2)

        # ASP A2H Slot != 0 or carrier On -> BUSY_FOREIGN (2)
        p = make_clean_lease_probe()
        p.asp_a2h_slot = 1
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 2)

        # Existing live lock holder (same boot_id) -> BUSY_FOREIGN (2)
        p = make_clean_lease_probe()
        p.lock_file_present = True
        p.lock_file_nlink_ok = True
        p.lock_file_sha_ok = True
        p.lock_same_boot_id = True
        p.lock_holder_alive = True
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 2)

        # Hardlinked or corrupt lock -> BUSY_FOREIGN (2)
        p = make_clean_lease_probe()
        p.lock_file_present = True
        p.lock_file_nlink_ok = False
        p.lock_file_sha_ok = True
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 2)

        # Stale lock after reboot (different boot_id) + baseline controls -> OK + can_clean=1
        p = make_clean_lease_probe()
        p.lock_file_present = True
        p.lock_file_nlink_ok = True
        p.lock_file_sha_ok = True
        p.lock_same_boot_id = False
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 0)
        self.assertEqual(can_clean.value, 1)

        # DSP Bypass == On -> UNSUPPORTED (1)
        p = make_clean_lease_probe()
        p.dsp_bypass = True
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 1)

        # CS35L43 isolation violation -> ISOLATION_FAIL (3)
        p = make_clean_lease_probe()
        p.cs35l43.t_dsp_rx1_src = b"ASPRX3"
        self.assertEqual(self.lib.t_lease_eval(C.byref(p), C.byref(iso), C.byref(can_clean), reason, 128), 3)

    def test_10_staged_arm64_and_helper_dex_artifacts(self) -> None:
        helper_dex = ROOT / "build/stage/bin/helper.dex"
        self.assertTrue(helper_dex.is_file(), f"Missing staged DEX: {helper_dex}")

        # Verify ALL 3 staged native binaries: AArch64, exact 16 KB p_align == 0x4000, stripped
        for bin_name in ("a2hd", "a2hctl", "a2h_dsp"):
            elf_path = ROOT / "build/stage/bin" / bin_name
            self.assertTrue(elf_path.is_file(), f"Missing staged binary: {elf_path}")
            elf = elf_path.read_bytes()
            self.assertTrue(elf.startswith(b"\x7fELF\x02\x01\x01"), f"{bin_name} not 64-bit LE ELF")
            e_machine = struct.unpack_from("<H", elf, 18)[0]
            self.assertEqual(e_machine, 183, f"{bin_name} not AArch64")
            e_phoff = struct.unpack_from("<Q", elf, 32)[0]
            e_shoff = struct.unpack_from("<Q", elf, 40)[0]
            e_phentsize, e_phnum, e_shentsize, e_shnum, _ = struct.unpack_from("<HHHHH", elf, 54)
            loads = 0
            for i in range(e_phnum):
                off = e_phoff + i * e_phentsize
                p_type = struct.unpack_from("<I", elf, off)[0]
                if p_type == 1:  # PT_LOAD
                    loads += 1
                    p_align = struct.unpack_from("<Q", elf, off + 48)[0]
                    self.assertEqual(p_align, 0x4000, f"{bin_name} PT_LOAD #{i} p_align=0x{p_align:x} != 0x4000")
            self.assertGreater(loads, 0, f"{bin_name} has zero PT_LOAD segments")
            for i in range(e_shnum):
                soff = e_shoff + i * e_shentsize
                sh_type = struct.unpack_from("<I", elf, soff + 4)[0]
                self.assertNotEqual(sh_type, 2, f"{bin_name} is not stripped (SHT_SYMTAB present)")

        # Verify helper.dex header & main class presence
        dex = helper_dex.read_bytes()
        self.assertTrue(dex.startswith(b"dex\n"))
        self.assertIn(b"LAudioWatchEvents;", dex)
        self.assertIn(b"LPreMixCaptureEngine;", dex)
        self.assertIn(b"LA2fpPipeWriter;", dex)
        self.assertIn(b"LNativeEvidenceLease;", dex)

    def test_11_owt_ff_safety_and_sysfs_invariants(self) -> None:
        owt_src = (ROOT / "native/dsp/sink_owt_ff.c").read_text(encoding="utf-8")
        # Must NOT upload malformed 12-byte FF_CUSTOM 0x0C00 OWT_PUSH payloads
        self.assertNotIn("0x0C00", owt_src)
        self.assertNotIn("custom_data", owt_src)
        # Must use zero-OWT-RAM FF_SINE BUZZGEN with >= 40 ms monotonic pacing & EVIOCRMFF cleanup
        self.assertIn("FF_SINE", owt_src)
        self.assertIn("40000000ull", owt_src)
        self.assertIn("a2h_mono_ns()", owt_src)
        self.assertIn("EVIOCRMFF", owt_src)

        # alsa_lease.c must delegate to unified a2h/lra_f0.h, which checks ro.odm.mm.vibrator.cs_sys_f0_path and prepends '/'
        lease_src = (ROOT / "native/dsp/alsa_lease.c").read_text(encoding="utf-8")
        lra_f0_src = (ROOT / "native/include/a2h/lra_f0.h").read_text(encoding="utf-8")
        self.assertIn('#include "a2h/lra_f0.h"', lease_src)
        self.assertIn("a2h_read_lra_f0_hz_uncached()", lease_src)
        self.assertIn("ro.odm.mm.vibrator.cs_sys_f0_path", lra_f0_src)
        self.assertIn('"/%s"', lra_f0_src)

        # a2h_dsp.c must wait read-only for stock HAL Path 1 -> Path 2 Haptics Source -> Off handoff
        dsp_src = (ROOT / "native/dsp/a2h_dsp.c").read_text(encoding="utf-8")
        self.assertIn("haptics_source_not_off", dsp_src)
        self.assertIn("usleep(50000)", dsp_src)

    def test_12_stale_eof_boundary_and_scope_control_drop(self) -> None:
        self.lib.t_scope_init(12)
        park = C.c_int(0)
        flush = C.c_int(0)

        def make_ctl(kind: int, gen: int, hw_ns: int = 0) -> A2fpHeader:
            h = A2fpHeader()
            h.magic = 0x50463241
            h.version = 1
            h.hdr_bytes = 64
            h.kind = kind
            h.channels = 1
            h.sample_rate = 16000
            h.frames = 0
            h.gain_q16 = 65535
            h.flags = 0
            h.seq = 1
            h.scope_gen = gen
            h.hw_frame = 0
            h.hw_ns = hw_ns
            h.conv_ns = 0
            return h

        # Stale EOF(5), BOUNDARY(4), SCOPE_MARK(2), SCOPE_DONE(3) from gen 11 MUST be ignored under gen 12!
        for kind in (5, 4, 2, 3):
            h = make_ctl(kind, 11, hw_ns=999999)
            r = self.lib.t_scope_handle(C.byref(h), C.byref(park), C.byref(flush))
            self.assertEqual(r, 0)
            self.assertEqual(park.value, 0, f"stale kind={kind} must not park active gen 12")
            self.assertEqual(flush.value, 0, f"stale kind={kind} must not flush/yield active gen 12")

        # Subsequent current-gen PCM must still be accepted immediately!
        pcm = make_ctl(1, 12, hw_ns=1000)
        pcm.frames = 160
        pcm.flags = 1
        self.assertEqual(self.lib.t_scope_handle(C.byref(pcm), C.byref(park), C.byref(flush)), 1)

        # Current-gen BOUNDARY & EOF MUST still request flush cleanly
        for kind in (4, 5):
            h = make_ctl(kind, 12)
            self.assertEqual(self.lib.t_scope_handle(C.byref(h), C.byref(park), C.byref(flush)), 0)
            self.assertEqual(flush.value, 1, f"current-gen kind={kind} must flush")

        acc, drp, rz = C.c_uint64(0), C.c_uint64(0), C.c_uint64(0)
        self.lib.t_scope_stats(C.byref(acc), C.byref(drp), C.byref(rz))
        self.assertEqual(acc.value, 1)
        self.assertEqual(drp.value, 4)

    def test_13_gain_scale_range_and_saturation(self) -> None:
        # 0.25x scale with follow_volume=0 (ignores q16=16384)
        self.lib.t_ramp_init(0, 0.25)
        self.lib.t_ramp_target(16384)
        sig = (C.c_int16 * (2400 * 2))(*([10000] * (2400 * 2)))
        self.lib.t_ramp_process(sig, 2400)
        self.assertAlmostEqual(sig[2399 * 2], 2500, delta=30)

        # 2.00x scale clamps cleanly to INT16_MAX (no wrap-around!)
        self.lib.t_ramp_init(0, 2.00)
        loud = (C.c_int16 * (2400 * 2))(*([24000] * (2400 * 2)))
        self.lib.t_ramp_process(loud, 2400)
        self.assertEqual(loud[2399 * 2], 32767)
        self.assertEqual(loud[2399 * 2 + 1], 32767)

        # Out-of-range clamp: 0.05 -> 0.25, 5.0 -> 2.00
        self.lib.t_ramp_init(0, 0.05)
        low = (C.c_int16 * (2400 * 2))(*([10000] * (2400 * 2)))
        self.lib.t_ramp_process(low, 2400)
        self.assertAlmostEqual(low[2399 * 2], 2500, delta=30)

        self.lib.t_ramp_init(1, 5.00)
        self.lib.t_ramp_target(32768)  # 0.5 * 2.0 clamped = 1.0
        mid = (C.c_int16 * (2400 * 2))(*([10000] * (2400 * 2)))
        self.lib.t_ramp_process(mid, 2400)
        self.assertAlmostEqual(mid[2399 * 2], 10000, delta=100)

    def test_14_dsp_yield_split_heartbeat_and_ctl_drain_invariants(self) -> None:
        dsp_src = (ROOT / "native/dsp/a2h_dsp.c").read_text(encoding="utf-8")
        # Pause Gate fix: orthogonal yield flags, NEVER auto-resumed by POLLPRI vibe==0 or PCM
        self.assertIn("bool host_yielded", dsp_src)
        self.assertIn("bool vibe_yielded", dsp_src)
        self.assertIn("bool boundary_yielded", dsp_src)
        self.assertIn("bool pcm_started", dsp_src)
        self.assertIn("!host_yielded && !boundary_yielded", dsp_src)
        self.assertIn("!host_yielded && !scope_st.parked_for_scope", dsp_src)
        # Main-loop Guardian heartbeat prevents 1000 ms SIGKILL while yielded/paused
        self.assertIn("a2h_tdm_sink_heartbeat(sink.handle)", dsp_src)
        # Control fd event drain prevents 100% CPU poll() spin on SUBSCRIBE_EVENTS
        self.assertIn("a2h_tdm_sink_check_events(sink.handle)", dsp_src)

    def test_15_java_helper_parsers_real_os4030_formats(self) -> None:
        jdk_bin = Path(r"D:\Program Files\Java\jdk-21\bin")
        javac = jdk_bin / "javac.exe"
        java = jdk_bin / "java.exe"
        android_jar = WORKSPACE / ".tools/android-sdk/platforms/android-37.0/android.jar"
        self.assertTrue(javac.is_file(), f"Missing javac: {javac}")
        self.assertTrue(android_jar.is_file(), f"Missing android.jar: {android_jar}")

        harness_java = r'''
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ParserSelfTest {
    private static void eq(Object actual, Object expected, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) throws Exception {
        // 1. BT codec parser: host capabilities list LHDC_V3 before active AAC!
        String btDumpAac =
            "  codecsLocalCapabilities: [{codecName:LHDC_V3,mCodecPriority:0},{codecName:LDAC,mCodecPriority:0}]\n" +
            "  === A2dpStateMachine for XX:XX:XX:XX:AE:80 (Active) ===\n" +
            "    mCodecConfig: {codecName:AAC,mCodecType:1,mSampleRate:44100}\n" +
            "  mActiveDevice: XX:XX:XX:XX:AE:80 (AirPods 5)\n" +
            "  Current Codec: AAC\n";
        eq(AudioWatchEvents.parseBtCodecFromDump(btDumpAac), "AAC", "BT Current Codec AAC");
        eq(AudioWatchEvents.parseBtActiveDeviceFromDump(btDumpAac), "AirPods 5", "BT active device name");

        // Active A2dpStateMachine without Current Codec header (inactive LDAC before active AAC)
        String btDumpSm =
            "  codecsLocalCapabilities: [{codecName:LHDC_V5,mCodecPriority:1000}]\n" +
            "  === A2dpStateMachine for 11:22:33:44:55:66 ===\n" +
            "    mCodecConfig: {codecName:LDAC,mCodecType:4}\n" +
            "  === A2dpStateMachine for AA:BB:CC:DD:EE:FF (Active) ===\n" +
            "    mCodecConfig: {codecName:AAC,mCodecType:1}\n" +
            "  mActiveDevice: null (null)\n" +
            "  mActiveDevice: AA:BB:CC:DD:EE:FF (AA:BB:CC:DD:EE:FF)\n" +
            "  mActiveDevice: AA:BB:CC:DD:EE:FF (My Earbuds)\n";
        eq(AudioWatchEvents.parseBtCodecFromDump(btDumpSm), "AAC", "BT Active SM mCodecConfig");
        eq(AudioWatchEvents.parseBtActiveDeviceFromDump(btDumpSm), "My Earbuds", "BT skip null/MAC device");

        // Capabilities-only dump must NOT falsely report LHDC!
        String btCapsOnly = "  codecsLocalCapabilities: [{codecName:LHDC_V3,mCodecPriority:0}]\n";
        eq(AudioWatchEvents.parseBtCodecFromDump(btCapsOnly), "", "BT capabilities-only returns empty");

        // 2. USB Hi-Res Direct per-thread parser
        String flingerNormalUsb =
            "Output thread 0x1, name AudioOut_D, tid 10, type 1 (DIRECT):\n" +
            "  Standby: yes\n" +
            "  Output devices: 0x2 (AUDIO_DEVICE_OUT_SPEAKER)\n" +
            "Output thread 0x2, name AudioOut_U, tid 20, type 0 (MIXER):\r\n\r\n" +
            "  Standby: no\r\n" +
            "  Output devices: 0x4000000 (AUDIO_DEVICE_OUT_USB_HEADSET)\r\n" +
            "  1 Tracks of which 1 are active\r\n" +
            "-   AudioStreamOut: 0x9 flags 0x31 (AUDIO_OUTPUT_FLAG_DIRECT|AUDIO_OUTPUT_FLAG_COMPRESS_OFFLOAD)\n";
        eq(AudioWatchEvents.parseUsbHiResDirectFromFlinger(flingerNormalUsb), false, "Normal USB mixer must be false");

        String flingerStandbyUsbDirect =
            "Output thread 0x3, name AudioOut_U2, tid 30, type 1 (DIRECT):\n" +
            "  Standby: yes\n" +
            "  Output devices: 0x4000 (AUDIO_DEVICE_OUT_USB_DEVICE)\n";
        eq(AudioWatchEvents.parseUsbHiResDirectFromFlinger(flingerStandbyUsbDirect), false, "Standby USB direct must be false");

        String flingerZeroTracksUsbDirect =
            "Output thread 0x4, name AudioOut_U3, tid 40, type 1 (DIRECT):\n" +
            "  Standby: no\n" +
            "  Output devices: 0x4000 (AUDIO_DEVICE_OUT_USB_DEVICE)\n" +
            "  1 Tracks of which 0 are active\n";
        eq(AudioWatchEvents.parseUsbHiResDirectFromFlinger(flingerZeroTracksUsbDirect), false, "Zero active tracks must be false");

        String flingerActiveUsbDirect =
            "Output thread 0x5, name AudioOut_U4, tid 50, type 1 (DIRECT):\n" +
            "  Standby: no\n" +
            "  Output devices: 0x4000000 (AUDIO_DEVICE_OUT_USB_HEADSET)\n" +
            "  1 Tracks of which 1 are active\n";
        eq(AudioWatchEvents.parseUsbHiResDirectFromFlinger(flingerActiveUsbDirect), true, "Active USB direct must be true");

        String flingerActiveUsbBitPerfect =
            "Output thread 0x6, name AudioOut_U5, tid 60, type 0 (MIXER):\n" +
            "  Standby: no\n" +
            "  Output devices: 0x4000 (AUDIO_DEVICE_OUT_USB_DEVICE)\n" +
            "  MIXER_BEHAVIOR_BIT_PERFECT\n" +
            "  1 Tracks of which 1 are active\n";
        eq(AudioWatchEvents.parseUsbHiResDirectFromFlinger(flingerActiveUsbBitPerfect), true, "Active USB bit-perfect must be true");

        String flingerUsbOffload =
            "Output thread 0x7, name AudioOut_U6, tid 70, type 2 (OFFLOAD):\n" +
            "  Standby: no\n" +
            "  Output devices: 0x4000 (AUDIO_DEVICE_OUT_USB_DEVICE)\n" +
            "  flags 0x31 (AUDIO_OUTPUT_FLAG_DIRECT|AUDIO_OUTPUT_FLAG_COMPRESS_OFFLOAD|AUDIO_OUTPUT_FLAG_NON_BLOCKING)\n" +
            "  1 Tracks of which 1 are active\n";
        eq(AudioWatchEvents.parseUsbHiResDirectFromFlinger(flingerUsbOffload), false, "USB compress offload is not exclusive direct");

        // 3. Multi-line OS4.0.3.0 NativeEvidenceLease AudioTrack clients parser
        String policyDump =
            "Outputs (5):\n" +
            "  1. Port ID: 10; I/O handle: 13; IOProfile name:primary\n" +
            "   - AudioTrack clients (6):\n" +
            "      1. Port ID: 1572; Session ID: 2385; uid 10185; State: Inactive\n" +
            "         AUDIO_FORMAT_PCM_16_BIT; 16000; Channel mask: 0x1\n" +
            "         Attributes: { Content type: AUDIO_CONTENT_TYPE_SPEECH Usage: AUDIO_USAGE_ASSISTANT Source: AUDIO_SOURCE_INVALID Flags: 0x800 Tags:  }\n" +
            "         Stream: 11; Flags: 00000000; Refcount: 0; InternalMute: No\n" +
            "      2. Port ID: 273; Session ID: 889; uid 1000; State: Active\n" +
            "         Attributes: { Content type: AUDIO_CONTENT_TYPE_SONIFICATION Usage: AUDIO_USAGE_ASSISTANCE_SONIFICATION }\n" +
            "         Stream: 1; Flags: 00000004; Refcount: 1; InternalMute: No\n" +
            "      3. Port ID: 1816; Session ID: 2729; uid 10488; State: Active\n" +
            "         AUDIO_FORMAT_PCM_16_BIT; 44100; Channel mask: 0x3\n" +
            "         Attributes: { Content type: AUDIO_CONTENT_TYPE_UNKNOWN Usage: AUDIO_USAGE_MEDIA Source: AUDIO_SOURCE_INVALID Flags: 0xa00 Tags:  }\n" +
            "         Stream: 3; Flags: 00000008; Refcount: 1; InternalMute: No\n" +
            "         Uid 10488\n" +
            "      4. Port ID: 1817; Session ID: 2730; uid 10500; State: Active\n" +
            "         Attributes: { Usage: AUDIO_USAGE_MEDIA }\n" +
            "         Stream: 3; Refcount: 1; InternalMute: Yes\n" +
            "      5. Port ID: 1818; Session ID: 2731; uid 10501; State: Active\n" +
            "         Attributes: { Usage: AUDIO_USAGE_MEDIA }\n" +
            "         Stream: 3; Refcount: 0; InternalMute: No\n" +
            "      6. Port ID: 1819; Session ID: 2732; uid 10502; State: Active\n" +
            "         Attributes: { Usage: AUDIO_USAGE_NOTIFICATION }\n" +
            "         Stream: 5; Refcount: 1; InternalMute: No\n" +
            "   - AudioTrack active (stream) clients (1):\n" +
            "      id 1: Port ID: 1816; Session ID: 2729; uid 10488; State: Active\n" +
            "  2. Port ID: 12; I/O handle: 45; IOProfile name:spatializer\n" +
            "   - AudioTrack clients (1):\n" +
            "      1. Port ID: 1900; Session ID: 2800; uid 10503; State: Active\n" +
            "         Attributes: { Usage: AUDIO_USAGE_GAME }\n" +
            "         Stream: 3; Refcount: 1; InternalMute: No\n" +
            "Inputs (2):\n" +
            "   - AudioRecord clients (1):\n" +
            "      1. Port ID: 2000; uid 10999; State: Active\n";
        Set<Integer> expectedUids = new HashSet<>(Arrays.asList(10488, 10503));
        eq(NativeEvidenceLease.parseActiveMediaUids(policyDump), expectedUids, "Multi-line policy parse");

        // 4. PreMixCaptureEngine +-1 LSB OpenSL ES dither silence floor (no Short.MIN_VALUE overflow!)
        eq(PreMixCaptureEngine.isWindowSilent(new short[]{0, 0, 0, 0}, 4), true, "All-zero silent");
        eq(PreMixCaptureEngine.isWindowSilent(new short[]{0, 1, -1, 1, 0, -1}, 6), true, "+-1 LSB dither silent");
        eq(PreMixCaptureEngine.isWindowSilent(new short[]{0, 1, 2, -1}, 4), false, "+2 LSB fade-in non-silent");
        eq(PreMixCaptureEngine.isWindowSilent(new short[]{0, -2, 0}, 3), false, "-2 LSB fade-in non-silent");
        eq(PreMixCaptureEngine.isWindowSilent(new short[]{Short.MIN_VALUE}, 1), false, "Short.MIN_VALUE non-silent");
        eq(PreMixCaptureEngine.isWindowSilent(new short[]{Short.MAX_VALUE}, 1), false, "Short.MAX_VALUE non-silent");

        // 5. Round 4 polish: idle state clears raw_zero_windows & consec_zero_windows; early-boot service readiness wait
        eq(PreMixCaptureEngine.effectiveZeroCountForState("idle", 5L), 0L, "idle clears raw_zero_windows");
        eq(PreMixCaptureEngine.effectiveZeroCountForState("idle", 20L), 0L, "idle clears consec_zero_windows");
        eq(PreMixCaptureEngine.effectiveZeroCountForState("capturing", 5L), 5L, "capturing keeps raw_zero_windows");
        eq(PreMixCaptureEngine.effectiveZeroCountForState("error", 5L), 5L, "error keeps raw_zero_windows");
        eq(PreMixCaptureEngine.effectiveZeroCountForState("capturing", -3L), 0L, "negative zero count clamped");

        // 5a. Immediately ready -> zero sleeps
        List<Long> sleeps0 = new ArrayList<>();
        eq(AudioWatchEvents.waitForServiceReady(() -> true, null, 2000L, new long[]{150L, 300L}, sleeps0::add),
                true, "immediately ready");
        eq(sleeps0.size(), 0, "no sleep when already ready");

        // 5b. Ready on 3rd probe -> exact backoff [150, 300]
        AtomicInteger probes = new AtomicInteger(0);
        List<Long> sleeps2 = new ArrayList<>();
        eq(AudioWatchEvents.waitForServiceReady(
                () -> probes.incrementAndGet() >= 3,
                null, 2000L, new long[]{150L, 300L, 500L}, sleeps2::add),
                true, "ready on 3rd probe");
        eq(sleeps2, Arrays.asList(150L, 300L), "backoff sequence");

        // 5c. Never ready -> capped cleanly at maxWaitMs
        List<Long> sleepsCap = new ArrayList<>();
        eq(AudioWatchEvents.waitForServiceReady(
                () -> false, null, 500L, new long[]{150L, 300L, 500L}, sleepsCap::add),
                false, "timeout returns false");
        eq(sleepsCap, Arrays.asList(150L, 300L, 50L), "capped at maxWaitMs");

        // 5d. Aborted mid-wait -> exits immediately
        AtomicBoolean abort = new AtomicBoolean(false);
        List<Long> sleepsAbort = new ArrayList<>();
        eq(AudioWatchEvents.waitForServiceReady(
                () -> false, abort, 5000L, new long[]{150L, 300L},
                ms -> { sleepsAbort.add(ms); abort.set(true); }),
                false, "abort stops wait immediately");
        eq(sleepsAbort, Arrays.asList(150L), "single sleep before abort");

        // 6. Round 7 audit: BtMetadata stale-async epoch guard & non-BT/USB route gating
        AudioWatchEvents.BtMetadata bm = new AudioWatchEvents.BtMetadata();
        long ep1 = bm.beginQueryEpoch();
        eq(bm.applyAsyncResult(ep1, "AAC", "AirPods 5"), true, "fresh BT async result applies");
        eq(bm.codec, "AAC", "codec updated");
        eq(bm.deviceName, "AirPods 5", "deviceName updated");
        // In-flight query starts, then BT disconnects before async dumpsys finishes:
        long epStale = bm.beginQueryEpoch();
        bm.resetForNonBtRoute();
        eq(bm.codec, "", "reset clears codec");
        eq(bm.deviceName, "", "reset clears deviceName");
        eq(bm.applyAsyncResult(epStale, "AAC", "AirPods 5"), false, "stale BT async result MUST be rejected");
        eq(bm.codec, "", "codec remains empty after stale async");
        eq(bm.deviceName, "", "deviceName remains empty after stale async");
        // Route serialization guards never leak BT codec or USB direct onto idle/speaker routes:
        eq(AudioWatchEvents.effectiveBtCodecForRoute("bluetooth_a2dp", "AAC"), "AAC", "BT A2DP keeps codec");
        eq(AudioWatchEvents.effectiveBtCodecForRoute("bluetooth_ble", "LC3"), "LC3", "BT BLE keeps codec");
        eq(AudioWatchEvents.effectiveBtCodecForRoute("idle", "AAC"), "", "idle route MUST clear bt_codec");
        eq(AudioWatchEvents.effectiveBtCodecForRoute("speaker", "LDAC"), "", "speaker route MUST clear bt_codec");
        eq(AudioWatchEvents.effectiveUsbDirectForRoute("usb", true), true, "usb keeps direct");
        eq(AudioWatchEvents.effectiveUsbDirectForRoute("speaker", true), false, "speaker clears usb_hires_direct");
        eq(AudioWatchEvents.effectiveUsbDirectForRoute("idle", true), false, "idle clears usb_hires_direct");

        // Optional real captured OS4.0.3.0 dumps check
        if (args.length >= 1 && !args[0].isEmpty()) {
            String realFlinger = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
            eq(AudioWatchEvents.parseUsbHiResDirectFromFlinger(realFlinger), false, "Real OS4.0.3.0 BT flinger");
        }
        if (args.length >= 2 && !args[1].isEmpty()) {
            String realPolicy = new String(Files.readAllBytes(Paths.get(args[1])), StandardCharsets.UTF_8);
            Set<Integer> uids = NativeEvidenceLease.parseActiveMediaUids(realPolicy);
            if (!uids.contains(10488) || uids.contains(10185) || uids.contains(1000)) {
                throw new AssertionError("Real OS4.0.3.0 audio_policy unexpected uids=" + uids);
            }
        }
        System.out.println("JAVA_PARSERS_OK");
    }
}
'''
        with tempfile.TemporaryDirectory(prefix="a2h-java-test-") as td:
            tdir = Path(td)
            cls_dir = tdir / "cls"
            cls_dir.mkdir()
            harness = tdir / "ParserSelfTest.java"
            harness.write_text(harness_java, encoding="utf-8")
            sources = sorted((ROOT / "helper").rglob("*.java")) + [harness]
            subprocess.run(
                [
                    str(javac), "-encoding", "UTF-8", "--release", "8",
                    "-Xlint:-options",
                    "-cp", str(android_jar), "-d", str(cls_dir),
                    *[str(s) for s in sources],
                ],
                check=True,
                capture_output=True,
                encoding="utf-8",
                errors="replace",
            )
            real_flinger = ROOT / ".work/verify_tmp/bt_airpods5_flinger_bt2b_single.txt"
            real_policy = ROOT / ".work/verify_tmp/bt_user_report_audio_policy.txt"
            res = subprocess.run(
                [
                    str(java), "-cp", f"{cls_dir};{android_jar}", "ParserSelfTest",
                    str(real_flinger) if real_flinger.is_file() else "",
                    str(real_policy) if real_policy.is_file() else "",
                ],
                check=True,
                capture_output=True,
                encoding="utf-8",
                errors="replace",
            )
            self.assertIn("JAVA_PARSERS_OK", res.stdout)

    def test_16_dsp_test_vibe_settle_messages_and_allflags_invariants(self) -> None:
        def run_wait(seq: list[int], max_ms: int, poll_ms: int = 20) -> tuple[bool, int, int]:
            arr = (C.c_int * len(seq))(*seq)
            waited, sleeps = C.c_uint32(0), C.c_uint32(0)
            ok = self.lib.t_wait_vibe_idle(arr, len(seq), max_ms, poll_ms, C.byref(waited), C.byref(sleeps))
            return bool(ok), waited.value, sleeps.value

        # Already idle / unavailable / ASP active -> zero sleep
        self.assertEqual(run_wait([0], 400), (True, 0, 0))
        self.assertEqual(run_wait([-1], 400), (True, 0, 0))
        self.assertEqual(run_wait([2], 400), (True, 0, 0))
        # Brief 60 ms UI haptic pulse (e.g. 48 ms tactile click) clears cleanly
        self.assertEqual(run_wait([1, 1, 1, 0], 400, 20), (True, 60, 3))
        # Stuck vibe_state==1 caps strictly at 400 ms / 350 ms (bounded, zero infinite loop!)
        self.assertEqual(run_wait([1], 400, 20), (False, 400, 20))
        self.assertEqual(run_wait([1], 350, 20), (False, 350, 18))

        # Crisp UTF-8 failure messages (Bug C #93)
        msg_125 = self.lib.t_dsp_test_fail_msg(125, 0, 1, 0).decode("utf-8")
        self.assertIn("ECANCELED", msg_125)
        self.assertIn("抢占马达", msg_125)
        self.assertIn("EPIPE", self.lib.t_dsp_test_fail_msg(32, 0, 1, 0).decode("utf-8"))
        self.assertIn("EBUSY", self.lib.t_dsp_test_fail_msg(16, 0, 1, 0).decode("utf-8"))
        self.assertIn("EACCES", self.lib.t_dsp_test_fail_msg(13, 0, 1, 0).decode("utf-8"))
        self.assertIn("ETIMEDOUT", self.lib.t_dsp_test_fail_msg(110, 0, 1, 0).decode("utf-8"))
        self.assertIn("EPROTO", self.lib.t_dsp_test_fail_msg(71, 0, 1, 0).decode("utf-8"))
        self.assertIn("启动失败", self.lib.t_dsp_test_fail_msg(0, 1, 0, 0).decode("utf-8"))
        self.assertIn("基线还原", self.lib.t_dsp_test_fail_msg(0, 0, 0, 1).decode("utf-8"))
        self.assertIn("hw_ptr", self.lib.t_dsp_test_fail_msg(0, 0, 1, 0).decode("utf-8"))
        self.assertEqual(self.lib.t_dsp_test_fail_msg(0, 0, 1, 1).decode("utf-8"), "")

        # Source invariants: a2h_dsp.c UTF-8 escape, pre-wait, 1x ECANCELED retry, backward-compat keys, v3.0.0
        dsp_src = (ROOT / "native/dsp/a2h_dsp.c").read_text(encoding="utf-8")
        self.assertIn('#define A2H_DSP_VERSION_STR "3.0.0"', dsp_src)
        self.assertIn("*p >= 0x20u && *p != 0x7fu", dsp_src)
        self.assertIn("A2H_DSP_TEST_PRE_WAIT_MS", dsp_src)
        self.assertIn("A2H_DSP_TEST_RETRY_WAIT_MS", dsp_src)
        self.assertIn("A2H_DSP_TEST_MAX_RETRIES", dsp_src)
        self.assertIn("write_err == ECANCELED", dsp_src)
        self.assertIn('\\"sink\\":', dsp_src)
        self.assertIn('\\"max_vibe_state\\":', dsp_src)
        self.assertIn('\\"message\\":', dsp_src)

        # Source invariant: AudioWatchEvents.java serializes allFlags (preserves 0x800 FLAG_MUTE_HAPTIC)
        awe_src = (ROOT / "helper/AudioWatchEvents.java").read_text(encoding="utf-8")
        self.assertIn('so.put("flags", allFlags);', awe_src)
        self.assertNotIn('so.put("flags", flags);', awe_src)

        # Source invariant: a2hd.c uses honest stock_speaker_a2h helper, >=4500ms dsp_test timeout, zero "Full" notif,
        # resets stale l2 raw_zero_windows on idle/release, and defers early-boot helper startup cleanly
        a2hd_src = (ROOT / "native/daemon/a2hd.c").read_text(encoding="utf-8")
        self.assertIn("a2h_policy_stock_sink_is_active", a2hd_src)
        self.assertIn("a2h_policy_apply_solo_speaker_promo", a2hd_src)
        self.assertIn("duration_arg * 2 + 4500", a2hd_src)
        self.assertNotIn("A2H 音乐触感 (Full)", a2hd_src)
        self.assertNotIn("Full v3 ", a2hd_src)
        self.assertIn("reset_l2_capture_idle", a2hd_src)
        self.assertIn("HELPER_BOOT_WAIT_MAX_MS", a2hd_src)
        self.assertIn("HELPER_BOOT_REATTACH_MS", a2hd_src)
        self.assertIn("helper_waiting_boot", a2hd_src)
        self.assertIn("deferred_boot_trigger", a2hd_src)

        # Source invariant: PreMixCaptureEngine clears rawZeroWindows & consecZeroWindows on idle
        pmc_src = (ROOT / "helper/PreMixCaptureEngine.java").read_text(encoding="utf-8")
        self.assertIn("resetIdleCounters();", pmc_src)
        self.assertIn("effectiveZeroCountForState", pmc_src)

        # Source invariant: AudioWatchEvents waits for AudioService readiness & uses clean single-attach retry
        self.assertIn("waitForAudioServiceReady", awe_src)
        self.assertIn("CALLBACK_ATTACH_BACKOFF_MS", awe_src)

    def test_17_r7_audit_reliability_fd_and_spdx_hygiene(self) -> None:
        # 1. Gain ramp mute convergence (denormal-safe zero target over 1s @ 48 kHz)
        self.lib.t_ramp_init(1, 1.0)
        self.lib.t_ramp_target(0)
        muted = (C.c_int16 * (4800 * 2))(*([16000] * (4800 * 2)))
        self.lib.t_ramp_process(muted, 4800)
        self.assertEqual(muted[4799 * 2], 0)
        self.assertEqual(muted[4799 * 2 + 1], 0)

        # 2. Guardian FD sanitization, EINTR heartbeat safety, and owned-control event owner recheck
        lease_src = (ROOT / "native/dsp/alsa_lease.c").read_text(encoding="utf-8")
        self.assertIn('open("/dev/null", O_RDWR | O_CLOEXEC)', lease_src)
        self.assertIn("if (fd != l->ctl_fd && fd != hb_read_fd && fd != ready_write_fd)", lease_src)
        self.assertIn("if (n < 0 && errno == EINTR) continue;", lease_src)
        self.assertIn("bool need_owner_check = false;", lease_src)
        self.assertIn("if (!need_resnap && !need_owner_check)", lease_src)

        # 3. a2h_dsp.c POLLHUP busy-spin guard under SCHED_FIFO
        dsp_src = (ROOT / "native/dsp/a2h_dsp.c").read_text(encoding="utf-8")
        self.assertIn("bool pipe_eof = false;", dsp_src)
        self.assertIn("if (!pipe_eof)", dsp_src)
        self.assertIn("pipe_eof = true;", dsp_src)

        # 4. speaker_stock.c honest rollback failure on unreadable HAL memory & a2hd L1 reset on HAL restart
        spk_src = (ROOT / "native/backends/speaker_stock.c").read_text(encoding="utf-8")
        self.assertIn("Failed to read live is_A2H_app during rollback", spk_src)
        a2hd_src = (ROOT / "native/daemon/a2hd.c").read_text(encoding="utf-8")
        self.assertIn("d->state.diag.l1.rollback_verified_against_disk = false;", a2hd_src)
        self.assertGreaterEqual(a2hd_src.count("reset_hal_state_on_exit(d);"), 2)

        # 5. AudioWatchEvents process stream FD cleanup & async BT/USB epoch guards; PreMixCaptureEngine >= ack
        awe_src = (ROOT / "helper/AudioWatchEvents.java").read_text(encoding="utf-8")
        self.assertIn("p.getErrorStream().close()", awe_src)
        self.assertIn("p.getOutputStream().close()", awe_src)
        self.assertIn("resetForNonBtRoute()", awe_src)
        self.assertIn("usbProbeEpoch", awe_src)
        self.assertIn("effectiveBtCodecForRoute", awe_src)
        self.assertIn("effectiveUsbDirectForRoute", awe_src)
        pmc_src = (ROOT / "helper/PreMixCaptureEngine.java").read_text(encoding="utf-8")
        self.assertIn("if (ackGen >= pendingScopeGen)", pmc_src)

        # 6. Strict hygiene across ALL native/** & helper/** source files: 0 CRLF, 0 BOM, GPL-3.0-or-later SPDX
        checked_files = 0
        for sub in ("native", "helper"):
            for p in sorted((ROOT / sub).rglob("*")):
                if not p.is_file():
                    continue
                if not (p.name.endswith((".c", ".h", ".java", ".py")) or p.name == "CMakeLists.txt"):
                    continue
                raw = p.read_bytes()
                self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), f"BOM forbidden: {p}")
                self.assertNotIn(b"\r", raw, f"CR/CRLF forbidden: {p}")
                head = raw[:300].decode("utf-8")
                self.assertIn("SPDX-License-Identifier: GPL-3.0-or-later", head, f"Missing SPDX header: {p}")
                checked_files += 1
        self.assertGreaterEqual(checked_files, 44)

    def test_26_path2_tdm_seamless_continuity_and_vbst_ceiling(self) -> None:
        # 1. TDM seamless continuity across brief EV_FF UI clicks (vibe_state: 2 -> 1 -> 2)
        self.lib.t_vibe_wd_reset()
        vy = C.c_int(0)
        for t_ms in (1000, 1020, 1100, 1500, 2499):
            act = self.lib.t_vibe_wd_step(1, 1, 1, 1, 1, 0, 0, 0, t_ms, C.byref(vy))
            self.assertEqual(act, 0, f"TDM must NOT yield on brief click at {t_ms} ms")
            self.assertEqual(vy.value, 0)
        # Kernel auto-resumes ASP (vibe_state == 2) -> watchdog clears timer cleanly
        act = self.lib.t_vibe_wd_step(2, 1, 1, 1, 1, 0, 0, 0, 2500, C.byref(vy))
        self.assertEqual(act, 0)
        self.assertEqual(vy.value, 0)

        # 2. Sustained >=1500 ms vibe_state == 1 safety watchdog (ringtone/alarm/RichTap)
        act = self.lib.t_vibe_wd_step(1, 1, 1, 1, 1, 0, 0, 0, 5000, C.byref(vy))
        self.assertEqual(act, 0)
        act = self.lib.t_vibe_wd_step(1, 1, 1, 1, 1, 0, 0, 0, 6499, C.byref(vy))
        self.assertEqual(act, 0)
        act = self.lib.t_vibe_wd_step(1, 1, 1, 1, 1, 0, 0, 0, 6500, C.byref(vy))
        self.assertEqual(act, 1, "Sustained >=1500 ms vibe_state==1 must trigger YIELD")
        self.assertEqual(vy.value, 1)

        # 3. Host yield (Pause Gate) stays 100% sticky even when vibe_state returns to 0!
        act = self.lib.t_vibe_wd_step(0, 1, 1, 0, 0, 1, 0, 0, 7000, C.byref(vy))
        self.assertEqual(act, 0, "host_yielded MUST stay sticky on vibe_state==0")

        # Re-trigger sustained yield and verify clean auto-resume when !host_yielded
        self.lib.t_vibe_wd_reset()
        self.lib.t_vibe_wd_step(1, 1, 1, 1, 1, 0, 0, 0, 8000, C.byref(vy))
        self.assertEqual(self.lib.t_vibe_wd_step(1, 1, 1, 1, 1, 0, 0, 0, 9500, C.byref(vy)), 1)
        act = self.lib.t_vibe_wd_step(0, 1, 1, 0, 0, 0, 0, 0, 9600, C.byref(vy))
        self.assertEqual(act, 2, "Must auto-resume after sustained vibe ends when !host_yielded")
        self.assertEqual(vy.value, 0)

        # 4. TDM ASP stall self-heal if vibe_state == 0 persists >= 500 ms while RUNNING
        self.lib.t_vibe_wd_reset()
        self.assertEqual(self.lib.t_vibe_wd_step(0, 1, 1, 1, 1, 0, 0, 0, 10000, C.byref(vy)), 0)
        self.assertEqual(self.lib.t_vibe_wd_step(0, 1, 1, 1, 1, 0, 0, 0, 10499, C.byref(vy)), 0)
        self.assertEqual(self.lib.t_vibe_wd_step(0, 1, 1, 1, 1, 0, 0, 0, 10500, C.byref(vy)), 3)

        # 5. Non-TDM fallback (OWT/EV_FF) still yields immediately on vibe_state == 1
        self.lib.t_vibe_wd_reset()
        self.assertEqual(self.lib.t_vibe_wd_step(1, 0, 1, 1, 1, 0, 0, 0, 11000, C.byref(vy)), 1)
        self.assertEqual(vy.value, 1)

        # 6. VBST-safe soft-limiter ceiling: bit-exact <= 22000, smooth cap <= 26214 at full-scale
        buf = (C.c_int16 * 8)(0, 12000, -22000, 22000, 28000, -28000, 32767, -32768)
        self.lib.t_vbst_soft_limit(buf, 4)
        self.assertEqual(buf[0], 0)
        self.assertEqual(buf[1], 12000)
        self.assertEqual(buf[2], -22000)
        self.assertEqual(buf[3], 22000)
        self.assertGreater(buf[4], 22000)
        self.assertLessEqual(buf[4], 26214)
        self.assertGreaterEqual(buf[5], -26214)
        self.assertLess(buf[5], -22000)
        self.assertLessEqual(buf[6], 26214)
        self.assertGreaterEqual(buf[7], -26214)

        # 7. Source invariants: zero transient -ECANCELED in sink_tdm.c, zero "yield vibrator" in a2hd.c
        tdm_src = (ROOT / "native/dsp/sink_tdm.c").read_text(encoding="utf-8")
        self.assertNotIn("return -ECANCELED;", tdm_src)
        self.assertIn("a2h_vbst_soft_limit_stereo", tdm_src)
        a2hd_src = (ROOT / "native/daemon/a2hd.c").read_text(encoding="utf-8")
        self.assertNotIn('"yield vibrator\\n"', a2hd_src)
        self.assertIn("track_grace_deadline_ms", a2hd_src)


if __name__ == "__main__":
    unittest.main(verbosity=2)
