#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Host x64 unit tests for Hybrid 2-Path Policy Arbiter (policy.c) & 4-Layer State JSON v3 (state_json.c)."""
from __future__ import annotations

import ctypes as C
import json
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

PATH_NONE = 0
PATH_SPEAKER_FAST = 1
PATH_ISOLATED_DSP = 2
PATH_PAUSE_GATE = 3
PATH_BLOCKED_CALL = 4
PATH_BLOCKED_SETTING = 5
PATH_UNSUPPORTED = 6


class StreamSpec(C.Structure):
    _fields_ = [
        ("uid", C.c_int32),
        ("package", C.c_char * 256),
        ("usage", C.c_int32),
        ("flags", C.c_int32),
        ("active", C.c_int),
        ("foreground", C.c_int),
    ]


class PolicyTestOut(C.Structure):
    _fields_ = [
        ("path", C.c_int),
        ("block_reason", C.c_char * 64),
        ("call_blocked", C.c_int),
        ("suppress_stock_pool", C.c_int),
        ("target_delay_ms", C.c_int32),
        ("total_media_uids", C.c_uint32),
        ("auth_uid_count", C.c_uint32),
        ("authorized_uids", C.c_int32 * 18),
        ("blocked_uid_count", C.c_uint32),
        ("blocked_uids", C.c_int32 * 18),
        ("mute_haptic_ignored_count", C.c_uint32),
    ]


WRAPPER_C = r"""
#include "a2h/config.h"
#include "a2h/policy.h"
#include "a2h/state.h"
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

typedef struct {
    int32_t uid;
    char    package[256];
    int32_t usage;
    int32_t flags;
    int     active;
    int     foreground;
} stream_spec_t;

typedef struct {
    int      path;
    char     block_reason[64];
    int      call_blocked;
    int      suppress_stock_pool;
    int32_t  target_delay_ms;
    uint32_t total_media_uids;
    uint32_t auth_uid_count;
    int32_t  authorized_uids[18];
    uint32_t blocked_uid_count;
    int32_t  blocked_uids[18];
    uint32_t mute_haptic_ignored_count;
} policy_test_out_t;

__declspec(dllexport) int t_eval_policy(const char *cfg_json, size_t cfg_len,
                                        const char *route, int32_t audio_mode,
                                        int has_haptic_setting, int sys_haptic_en,
                                        const char *bt_codec, const char *bt_device,
                                        const char *usb_device, int usb_hires_direct,
                                        const stream_spec_t *streams, uint32_t stream_count,
                                        policy_test_out_t *out) {
    a2h_config_t cfg;
    if (a2h_config_parse_json(cfg_json, cfg_len, &cfg, NULL, 0) != A2H_RC_OK) {
        return -1;
    }
    a2h_playback_state_t pb;
    a2h_memset(&pb, 0, sizeof(pb));
    pb.helper_connected            = true;
    pb.audio_mode                  = audio_mode;
    pb.has_haptic_setting          = (has_haptic_setting != 0);
    pb.system_haptic_media_enabled = (sys_haptic_en != 0);
    pb.usb_hires_direct            = (usb_hires_direct != 0);
    if (route)      a2h_strlcpy(pb.active_route, route, sizeof(pb.active_route));
    if (bt_codec)   a2h_strlcpy(pb.bt_codec, bt_codec, sizeof(pb.bt_codec));
    if (bt_device)  a2h_strlcpy(pb.bt_device, bt_device, sizeof(pb.bt_device));
    if (usb_device) a2h_strlcpy(pb.usb_device, usb_device, sizeof(pb.usb_device));

    if (stream_count > A2H_MAX_STREAMS) stream_count = A2H_MAX_STREAMS;
    pb.stream_count = stream_count;
    for (uint32_t i = 0; i < stream_count; i++) {
        pb.streams[i].uid        = streams[i].uid;
        pb.streams[i].usage      = streams[i].usage;
        pb.streams[i].flags      = streams[i].flags;
        pb.streams[i].active     = (streams[i].active != 0);
        pb.streams[i].foreground = (streams[i].foreground != 0);
        pb.streams[i].capture_allowed = true;
        a2h_strlcpy(pb.streams[i].package, streams[i].package, sizeof(pb.streams[i].package));
        a2h_strlcpy(pb.streams[i].route, pb.active_route, sizeof(pb.streams[i].route));
    }

    a2h_policy_decision_t dec;
    a2h_policy_evaluate(&cfg, &pb, &dec);

    a2h_memset(out, 0, sizeof(*out));
    out->path                      = (int)dec.path;
    out->call_blocked              = dec.call_blocked ? 1 : 0;
    out->suppress_stock_pool       = dec.suppress_stock_pool ? 1 : 0;
    out->target_delay_ms           = dec.target_delay_ms;
    out->total_media_uids          = dec.total_media_uids;
    out->auth_uid_count            = dec.auth_uid_count;
    out->blocked_uid_count         = dec.blocked_uid_count;
    out->mute_haptic_ignored_count = dec.mute_haptic_ignored_count;
    a2h_strlcpy(out->block_reason, dec.block_reason, sizeof(out->block_reason));
    a2h_memcpy(out->authorized_uids, dec.authorized_uids, sizeof(out->authorized_uids));
    a2h_memcpy(out->blocked_uids, dec.blocked_uids, sizeof(out->blocked_uids));
    return 0;
}

__declspec(dllexport) int t_eval_hysteresis(const char *prev_route, const char *prev_codec,
                                            const char *prev_bt_dev, const char *prev_usb_dev,
                                            int64_t pending_since_ms,
                                            const char *cur_route, int32_t audio_mode, int playing,
                                            const stream_spec_t *streams, uint32_t stream_count,
                                            int path2_armed, int64_t now_mono_ms,
                                            char *out_route, size_t out_route_cap,
                                            char *out_codec, size_t out_codec_cap,
                                            char *out_bt_dev, size_t out_bt_dev_cap,
                                            char *out_usb_dev, size_t out_usb_dev_cap,
                                            int64_t *out_rem_ms, int *out_keep_suppress,
                                            int64_t *out_pending_since_ms) {
    a2h_route_hysteresis_t h;
    a2h_memset(&h, 0, sizeof(h));
    if (prev_route)   a2h_strlcpy(h.last_concrete_route, prev_route, sizeof(h.last_concrete_route));
    if (prev_codec)   a2h_strlcpy(h.last_bt_codec, prev_codec, sizeof(h.last_bt_codec));
    if (prev_bt_dev)  a2h_strlcpy(h.last_bt_device, prev_bt_dev, sizeof(h.last_bt_device));
    if (prev_usb_dev) a2h_strlcpy(h.last_usb_device, prev_usb_dev, sizeof(h.last_usb_device));
    h.pending_since_ms = pending_since_ms;

    a2h_playback_state_t pb;
    a2h_memset(&pb, 0, sizeof(pb));
    pb.helper_connected = true;
    pb.audio_mode = audio_mode;
    pb.playing = (playing != 0);
    if (cur_route) a2h_strlcpy(pb.active_route, cur_route, sizeof(pb.active_route));
    if (stream_count > A2H_MAX_STREAMS) stream_count = A2H_MAX_STREAMS;
    pb.stream_count = stream_count;
    for (uint32_t i = 0; i < stream_count; i++) {
        pb.streams[i].uid = streams[i].uid;
        pb.streams[i].usage = streams[i].usage;
        pb.streams[i].flags = streams[i].flags;
        pb.streams[i].active = (streams[i].active != 0);
        pb.streams[i].foreground = (streams[i].foreground != 0);
        a2h_strlcpy(pb.streams[i].package, streams[i].package, sizeof(pb.streams[i].package));
    }

    a2h_playback_state_t eval_pb;
    bool keep_sup = false;
    int64_t rem = a2h_policy_apply_route_hysteresis(&h, &pb, path2_armed != 0, now_mono_ms,
                                                    &eval_pb, &keep_sup);
    if (out_route)   a2h_strlcpy(out_route, eval_pb.active_route, out_route_cap);
    if (out_codec)   a2h_strlcpy(out_codec, eval_pb.bt_codec, out_codec_cap);
    if (out_bt_dev)  a2h_strlcpy(out_bt_dev, eval_pb.bt_device, out_bt_dev_cap);
    if (out_usb_dev) a2h_strlcpy(out_usb_dev, eval_pb.usb_device, out_usb_dev_cap);
    if (out_rem_ms)  *out_rem_ms = rem;
    if (out_keep_suppress) *out_keep_suppress = keep_sup ? 1 : 0;
    if (out_pending_since_ms) *out_pending_since_ms = h.pending_since_ms;
    return 0;
}

__declspec(dllexport) int t_eval_solo_promo(const char *cfg_json, size_t cfg_len,
                                            const char *route, int32_t audio_mode,
                                            int has_haptic_setting, int sys_haptic_en,
                                            const stream_spec_t *streams, uint32_t stream_count,
                                            int alsa_avail, int dsp_avail,
                                            const char *haptics_source, int path2_lease_held,
                                            int64_t now_mono_ms,
                                            int32_t *io_pending_uid, int64_t *io_pending_since,
                                            int *io_saw_off, int32_t *io_promoted_uid,
                                            int *io_promoted, int32_t *io_last_p1_uid,
                                            int64_t *out_rem_ms,
                                            policy_test_out_t *out) {
    a2h_config_t cfg;
    if (a2h_config_parse_json(cfg_json, cfg_len, &cfg, NULL, 0) != A2H_RC_OK) {
        return -1;
    }
    a2h_playback_state_t pb;
    a2h_memset(&pb, 0, sizeof(pb));
    pb.helper_connected            = true;
    pb.audio_mode                  = audio_mode;
    pb.has_haptic_setting          = (has_haptic_setting != 0);
    pb.system_haptic_media_enabled = (sys_haptic_en != 0);
    pb.playing                     = (stream_count > 0);
    if (route) a2h_strlcpy(pb.active_route, route, sizeof(pb.active_route));
    if (stream_count > A2H_MAX_STREAMS) stream_count = A2H_MAX_STREAMS;
    pb.stream_count = stream_count;
    for (uint32_t i = 0; i < stream_count; i++) {
        pb.streams[i].uid        = streams[i].uid;
        pb.streams[i].usage      = streams[i].usage;
        pb.streams[i].flags      = streams[i].flags;
        pb.streams[i].active     = (streams[i].active != 0);
        pb.streams[i].foreground = (streams[i].foreground != 0);
        pb.streams[i].capture_allowed = true;
        a2h_strlcpy(pb.streams[i].package, streams[i].package, sizeof(pb.streams[i].package));
        a2h_strlcpy(pb.streams[i].route, pb.active_route, sizeof(pb.streams[i].route));
    }

    a2h_policy_decision_t dec;
    a2h_policy_evaluate(&cfg, &pb, &dec);

    a2h_solo_promo_t sp;
    a2h_memset(&sp, 0, sizeof(sp));
    sp.pending_uid          = *io_pending_uid;
    sp.pending_since_ms     = *io_pending_since;
    sp.saw_off              = (*io_saw_off != 0);
    sp.promoted_uid         = *io_promoted_uid;
    sp.promoted             = (*io_promoted != 0);
    sp.last_verified_p1_uid = *io_last_p1_uid;

    int64_t rem = a2h_policy_apply_solo_speaker_promo(&sp, &cfg, route,
                                                      alsa_avail != 0, dsp_avail != 0,
                                                      haptics_source, path2_lease_held != 0,
                                                      now_mono_ms, &dec);
    *io_pending_uid   = sp.pending_uid;
    *io_pending_since = sp.pending_since_ms;
    *io_saw_off       = sp.saw_off ? 1 : 0;
    *io_promoted_uid  = sp.promoted_uid;
    *io_promoted      = sp.promoted ? 1 : 0;
    *io_last_p1_uid   = sp.last_verified_p1_uid;
    if (out_rem_ms) *out_rem_ms = rem;

    a2h_memset(out, 0, sizeof(*out));
    out->path                      = (int)dec.path;
    out->call_blocked              = dec.call_blocked ? 1 : 0;
    out->suppress_stock_pool       = dec.suppress_stock_pool ? 1 : 0;
    out->target_delay_ms           = dec.target_delay_ms;
    out->total_media_uids          = dec.total_media_uids;
    out->auth_uid_count            = dec.auth_uid_count;
    out->blocked_uid_count         = dec.blocked_uid_count;
    out->mute_haptic_ignored_count = dec.mute_haptic_ignored_count;
    a2h_strlcpy(out->block_reason, dec.block_reason, sizeof(out->block_reason));
    a2h_memcpy(out->authorized_uids, dec.authorized_uids, sizeof(out->authorized_uids));
    a2h_memcpy(out->blocked_uids, dec.blocked_uids, sizeof(out->blocked_uids));
    return 0;
}

__declspec(dllexport) int t_can_unsuppress_stock_pool(int want_suppress,
                                                      int currently_suppressed,
                                                      int path2_release_pending) {
    return a2h_policy_can_unsuppress_stock_pool(want_suppress != 0,
                                                currently_suppressed != 0,
                                                path2_release_pending != 0) ? 1 : 0;
}

__declspec(dllexport) int t_stock_sink_active(const char *cfg_json, size_t cfg_len,
                                              int active_path, uint32_t auth_uid_count,
                                              const char *effective_route, int playing,
                                              int stock_suppressed, const char *haptics_source) {
    a2h_config_t cfg;
    if (a2h_config_parse_json(cfg_json, cfg_len, &cfg, NULL, 0) != A2H_RC_OK) {
        return -1;
    }
    return a2h_policy_stock_sink_is_active(&cfg, (a2h_active_path_t)active_path, auth_uid_count,
                                           effective_route, playing != 0,
                                           stock_suppressed != 0, haptics_source) ? 1 : 0;
}

__declspec(dllexport) int t_emit_l3_state_variant(int lease_held, int checked, int iso_ok,
                                                  uint32_t passed, uint32_t total,
                                                  const char *failed_ctl, const char *explicit_state,
                                                  int usb_hires_direct,
                                                  char *buf, size_t cap) {
    a2h_state_t st;
    a2h_memset(&st, 0, sizeof(st));
    a2h_config_init_default(&st.config);
    st.playback.usb_hires_direct = (usb_hires_direct != 0);
    st.diag.l3.lease_held = (lease_held != 0);
    st.diag.l3.cs35l43_checked = (checked != 0);
    st.diag.l3.cs35l43_isolation_ok = (iso_ok != 0);
    st.diag.l3.cs35l43_checks_passed = passed;
    st.diag.l3.cs35l43_checks_total = total;
    if (failed_ctl && failed_ctl[0]) {
        a2h_strlcpy(st.diag.l3.cs35l43_failed_control, failed_ctl, sizeof(st.diag.l3.cs35l43_failed_control));
    }
    if (explicit_state && explicit_state[0]) {
        a2h_strlcpy(st.diag.l3.cs35l43_state, explicit_state, sizeof(st.diag.l3.cs35l43_state));
    }
    return a2h_state_to_json(&st, buf, cap, NULL);
}

__declspec(dllexport) int t_emit_l2_capture_variant(const char *capture_state, int clock_stable,
                                                     uint32_t raw_zero_windows, char *buf, size_t cap) {
    a2h_state_t st;
    a2h_memset(&st, 0, sizeof(st));
    a2h_config_init_default(&st.config);
    if (capture_state && capture_state[0]) {
        a2h_strlcpy(st.diag.l2.capture_state, capture_state, sizeof(st.diag.l2.capture_state));
    }
    st.diag.l2.capture_clock_stable = (clock_stable != 0);
    st.diag.l2.raw_zero_windows = raw_zero_windows;
    return a2h_state_to_json(&st, buf, cap, NULL);
}

__declspec(dllexport) int t_emit_sample_state_v3(char *buf, size_t cap) {
    a2h_state_t st;
    a2h_memset(&st, 0, sizeof(st));
    a2h_config_init_default(&st.config);
    st.config.revision = 313;
    st.daemon_pid = 4102;
    st.updated_at_ms = 1796475847047LL;
    st.sync_state = A2H_SYNC_VERIFIED_ACTIVE;
    st.desired_revision = st.applied_revision = st.verified_revision = 313;
    st.pool_active_count = 3;
    st.pool_total_count = 6;
    st.pool_bytes_used = 61;
    st.pool_bytes_max = 624;
    st.pool_double_buffered = true;
    st.hal.a2h_prop = 2;
    st.hal.pid = 1474;
    st.hal.alsa.lra_f0_hz = 130.0;
    a2h_strlcpy(st.hal.alsa.haptics_source, "A2H", sizeof(st.hal.alsa.haptics_source));
    st.hal.alsa.haptics_source_has_a2h = true;
    a2h_strlcpy(st.hal.alsa.asp_a2h_slot, "2", sizeof(st.hal.alsa.asp_a2h_slot));
    a2h_strlcpy(st.hal.alsa.asp_pcm_slot, "2", sizeof(st.hal.alsa.asp_pcm_slot));
    st.playback.helper_connected = true;
    a2h_strlcpy(st.playback.active_route, "speaker", sizeof(st.playback.active_route));
    st.playback.playing = true;
    st.playback.active_players = 2;
    st.playback.foreground_uid = 10298;
    st.playback.has_haptic_setting = true;
    st.playback.system_haptic_media_enabled = true;
    st.playback.stream_count = 1;
    st.playback.streams[0].uid = 10488;
    a2h_strlcpy(st.playback.streams[0].package, "com.kugou.android.lite", sizeof(st.playback.streams[0].package));
    st.playback.streams[0].usage = 1;
    st.playback.streams[0].flags = 0xa00;
    st.playback.streams[0].active = true;
    st.playback.streams[0].authorized = true;
    st.playback.streams[0].capture_allowed = true;
    a2h_strlcpy(st.diag.l1.pool_magic, "A2H2", sizeof(st.diag.l1.pool_magic));
    st.diag.l1.stock_suppressed_for_path2 = true;
    st.diag.l1.rollback_verified_against_disk = true;
    st.diag.l2.active_path = A2H_PATH_ISOLATED_DSP;
    st.diag.l2.scope_generation = 4;
    st.diag.l2.authorized_uid_count = 1;
    st.diag.l2.authorized_uids[0] = 10488;
    st.diag.l2.blocked_uid_count = 1;
    st.diag.l2.blocked_uids[0] = 10298;
    a2h_strlcpy(st.diag.l2.capture_state, "capturing", sizeof(st.diag.l2.capture_state));
    st.diag.l2.capture_clock_stable = true;
    st.diag.l3.dsp_connected = true;
    st.diag.l3.lease_held = true;
    a2h_strlcpy(st.diag.l3.lease_owner, "self", sizeof(st.diag.l3.lease_owner));
    st.diag.l3.dl3_ch3_on = true;
    st.diag.l3.dl3_ch4_on = true;
    st.diag.l3.cs35l43_isolation_ok = true;
    st.diag.l3.cs35l43_checks_passed = 12;
    st.diag.l3.cs35l43_checks_total = 12;
    a2h_strlcpy(st.diag.l4.active_sink, "tdm_a2h_slot23", sizeof(st.diag.l4.active_sink));
    a2h_strlcpy(st.diag.l4.pcm_device, "/dev/snd/pcmC0D3p", sizeof(st.diag.l4.pcm_device));
    a2h_strlcpy(st.diag.l4.pcm_state, "RUNNING", sizeof(st.diag.l4.pcm_state));
    st.diag.l4.appl_ptr = 48000;
    st.diag.l4.hw_ptr = 46560;
    st.diag.l4.vibe_state = 2;
    return a2h_state_to_json(&st, buf, cap, NULL);
}
"""


def build_policy_dll(tmp: Path) -> C.CDLL:
    wrapper = tmp / "pol_wrap.c"
    wrapper.write_text(WRAPPER_C, encoding="utf-8")
    sources = [
        ROOT / "native/core/json_io.c",
        ROOT / "native/core/config_store.c",
        ROOT / "native/core/policy.c",
        ROOT / "native/core/state_json.c",
        wrapper,
    ]
    objs = []
    inc = str(ROOT / "native/include")
    for idx, src in enumerate(sources):
        obj = tmp / f"p{idx}.obj"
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

    dll = tmp / "a2h_policy_test.dll"
    subprocess.run(
        [
            str(LLD),
            "-flavor", "link",
            "/dll", "/noentry", "/nodefaultlib", "/machine:x64",
            "/export:t_eval_policy",
            "/export:t_eval_hysteresis",
            "/export:t_eval_solo_promo",
            "/export:t_can_unsuppress_stock_pool",
            "/export:t_stock_sink_active",
            "/export:t_emit_l3_state_variant",
            "/export:t_emit_l2_capture_variant",
            "/export:t_emit_sample_state_v3",
            *objs,
            f"/out:{dll}",
        ],
        check=True,
    )
    lib = C.CDLL(str(dll))
    lib.t_eval_policy.argtypes = [
        C.c_char_p, C.c_size_t,
        C.c_char_p, C.c_int32, C.c_int, C.c_int,
        C.c_char_p, C.c_char_p, C.c_char_p, C.c_int,
        C.POINTER(StreamSpec), C.c_uint32,
        C.POINTER(PolicyTestOut),
    ]
    lib.t_eval_policy.restype = C.c_int
    lib.t_eval_hysteresis.argtypes = [
        C.c_char_p, C.c_char_p, C.c_char_p, C.c_char_p, C.c_int64,
        C.c_char_p, C.c_int32, C.c_int,
        C.POINTER(StreamSpec), C.c_uint32,
        C.c_int, C.c_int64,
        C.c_char_p, C.c_size_t, C.c_char_p, C.c_size_t,
        C.c_char_p, C.c_size_t, C.c_char_p, C.c_size_t,
        C.POINTER(C.c_int64), C.POINTER(C.c_int), C.POINTER(C.c_int64),
    ]
    lib.t_eval_hysteresis.restype = C.c_int
    lib.t_eval_solo_promo.argtypes = [
        C.c_char_p, C.c_size_t,
        C.c_char_p, C.c_int32, C.c_int, C.c_int,
        C.POINTER(StreamSpec), C.c_uint32,
        C.c_int, C.c_int, C.c_char_p, C.c_int, C.c_int64,
        C.POINTER(C.c_int32), C.POINTER(C.c_int64), C.POINTER(C.c_int),
        C.POINTER(C.c_int32), C.POINTER(C.c_int), C.POINTER(C.c_int32),
        C.POINTER(C.c_int64), C.POINTER(PolicyTestOut),
    ]
    lib.t_eval_solo_promo.restype = C.c_int
    lib.t_can_unsuppress_stock_pool.argtypes = [C.c_int, C.c_int, C.c_int]
    lib.t_can_unsuppress_stock_pool.restype = C.c_int
    lib.t_stock_sink_active.argtypes = [
        C.c_char_p, C.c_size_t,
        C.c_int, C.c_uint32, C.c_char_p, C.c_int, C.c_int, C.c_char_p,
    ]
    lib.t_stock_sink_active.restype = C.c_int
    lib.t_emit_l3_state_variant.argtypes = [
        C.c_int, C.c_int, C.c_int, C.c_uint32, C.c_uint32,
        C.c_char_p, C.c_char_p, C.c_int, C.c_char_p, C.c_size_t,
    ]
    lib.t_emit_l3_state_variant.restype = C.c_int
    lib.t_emit_l2_capture_variant.argtypes = [C.c_char_p, C.c_int, C.c_uint32, C.c_char_p, C.c_size_t]
    lib.t_emit_l2_capture_variant.restype = C.c_int
    lib.t_emit_sample_state_v3.argtypes = [C.c_char_p, C.c_size_t]
    lib.t_emit_sample_state_v3.restype = C.c_int
    return lib


def make_cfg(mode="whitelist", speaker=True, bg=False, bt=False, usb=False,
             bt_auto=True, bt_off=160, bt_devs=None, usb_hires=True, usb_off=20, usb_devs=None):
    return {
        "schema": 3,
        "revision": 313,
        "mode": mode,
        "logging": True,
        "whitelist": [
            {"package": "com.kugou.android.lite", "enabled": True},
            {"package": "com.netease.cloudmusic", "enabled": True},
            {"package": "com.ss.android.ugc.aweme", "enabled": False},
        ],
        "routes": {
            "speaker": {"enabled": speaker},
            "background": {"enabled": bg, "keep_on_screen_off": True, "pause_when_silent": True},
            "bluetooth": {
                "enabled": bt,
                "auto_codec_compensation": bt_auto,
                "latency_offset_ms": bt_off,
                "device_offsets": bt_devs or {},
            },
            "usb": {
                "enabled": usb,
                "preserve_hires_direct": usb_hires,
                "latency_offset_ms": usb_off,
                "device_offsets": usb_devs or {},
            },
        },
        "dsp": {"sink_policy": "auto", "follow_media_volume": True, "gain_scale": 1.0},
    }


def eval_pol(lib: C.CDLL, cfg: dict, route: str, streams: list[tuple] = (),
             audio_mode: int = 0, has_sys: bool = True, sys_en: bool = True,
             bt_codec: str = "", bt_device: str = "", usb_device: str = "", usb_hires_direct: bool = False):
    raw = json.dumps(cfg).encode()
    arr = (StreamSpec * max(1, len(streams)))()
    for i, s in enumerate(streams):
        uid, pkg, usage, flags, active, fg = s
        arr[i].uid = uid
        arr[i].package = pkg.encode()
        arr[i].usage = usage
        arr[i].flags = flags
        arr[i].active = 1 if active else 0
        arr[i].foreground = 1 if fg else 0
    out = PolicyTestOut()
    rc = lib.t_eval_policy(
        raw, len(raw),
        route.encode(), audio_mode, 1 if has_sys else 0, 1 if sys_en else 0,
        bt_codec.encode(), bt_device.encode(), usb_device.encode(), 1 if usb_hires_direct else 0,
        arr, len(streams), C.byref(out),
    )
    assert rc == 0, f"t_eval_policy failed rc={rc}"
    return {
        "path": out.path,
        "reason": out.block_reason.decode(),
        "call_blocked": bool(out.call_blocked),
        "suppress": bool(out.suppress_stock_pool),
        "delay_ms": out.target_delay_ms,
        "total_uids": out.total_media_uids,
        "auth_uids": [out.authorized_uids[i] for i in range(out.auth_uid_count)],
        "blocked_uids": [out.blocked_uids[i] for i in range(out.blocked_uid_count)],
        "mute_haptic_ignored": out.mute_haptic_ignored_count,
    }


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="a2h_policy_test_") as tdir:
        tmp = Path(tdir)
        lib = build_policy_dll(tmp)
        try:
            kugou = (10488, "com.kugou.android.lite", 1, 0xA00, True, False)
            netease = (10395, "com.netease.cloudmusic", 1, 0x800, True, True)
            douyin = (10298, "com.ss.android.ugc.aweme", 1, 0x800, True, True)
            hok = (10376, "com.tencent.tmgp.sgame", 14, 0x0, True, True)
            deadcells = (10477, "com.playdigious.deadcells.epic", 14, 0x0, True, True)
            click = (1000, "android", 13, 0x0, True, False)
            notif = (1000, "com.android.systemui", 5, 0x0, True, False)
            voip = (10200, "com.tencent.mm", 2, 0x0, True, True)

            # 1. Permanent Red Line: Call / SCO / Earpiece / VoIP hard-block
            cfg_all = make_cfg(mode="global", bg=True, bt=True, usb=True)
            for label, kwargs in [
                ("audio_mode=IN_CALL(2)", dict(route="speaker", audio_mode=2, streams=[kugou])),
                ("audio_mode=IN_COMM(3)", dict(route="bluetooth_a2dp", audio_mode=3, streams=[kugou])),
                ("bluetooth_sco", dict(route="bluetooth_sco", audio_mode=0, streams=[kugou])),
                ("earpiece", dict(route="earpiece", audio_mode=0, streams=[kugou])),
                ("USAGE_VOICE_COMM(2)", dict(route="speaker", audio_mode=0, streams=[kugou, voip])),
            ]:
                r = eval_pol(lib, cfg_all, **kwargs)
                assert r["path"] == PATH_BLOCKED_CALL and r["call_blocked"] and r["auth_uids"] == [], (label, r)
            print("  [PASS] 1. Call/SCO/earpiece/VoIP permanent hard-block (5/5 red-line cases)")

            # 2. Mode OFF & System Haptic Setting OFF
            r = eval_pol(lib, make_cfg(mode="off", bg=True), "speaker", [kugou])
            assert r["path"] == PATH_NONE and r["reason"] == "MODE_OFF"
            r = eval_pol(lib, cfg_all, "speaker", [kugou], has_sys=True, sys_en=False)
            assert r["path"] == PATH_BLOCKED_SETTING and r["reason"] == "SYSTEM_HAPTIC_DISABLED"
            print("  [PASS] 2. Mode OFF and system haptic_media_feedback=0 gating")

            # 3. Speaker BG=OFF: single fast-path, 2+ Pause Gate (suppresses stock pool for non-low-latency games!),
            #    system sounds ignored, FLAG_MUTE_HAPTIC honored
            cfg_bg_off = make_cfg(mode="whitelist", bg=False)
            r = eval_pol(lib, cfg_bg_off, "speaker", [kugou, click, notif])
            assert r["path"] == PATH_SPEAKER_FAST and r["auth_uids"] == [10488] and r["total_uids"] == 1
            assert not r["suppress"] and r["mute_haptic_ignored"] == 1
            r = eval_pol(lib, cfg_bg_off, "speaker", [kugou, douyin])
            assert r["path"] == PATH_PAUSE_GATE and r["reason"] == "MULTI_SOURCE_BG_OFF" and r["suppress"]
            # Non-low-latency game using USAGE_UNKNOWN (0) on PRIMARY/DEEP_BUFFER (uid >= 10000) -> enters Pause Gate + suppresses stock pool!
            non_ll_game = (10452, "com.Lizardry.RefindSelf", 0, 0x0, True, True)
            r = eval_pol(lib, cfg_bg_off, "speaker", [kugou, non_ll_game])
            assert r["path"] == PATH_PAUSE_GATE and r["reason"] == "MULTI_SOURCE_BG_OFF" and r["suppress"]
            # Non-low-latency game exits -> auto-resumes Path 1 fast-path and restores stock pool!
            r = eval_pol(lib, cfg_bg_off, "speaker", [kugou])
            assert r["path"] == PATH_SPEAKER_FAST and not r["suppress"]
            # System uid (< 10000) with USAGE_UNKNOWN is still excluded
            sys_unk = (1000, "android", 0, 0x0, True, False)
            r = eval_pol(lib, cfg_bg_off, "speaker", [kugou, sys_unk])
            assert r["path"] == PATH_SPEAKER_FAST and not r["suppress"] and r["total_uids"] == 1
            print("  [PASS] 3. Speaker BG=OFF (fast-path, non-low-latency game Pause Gate suppress & auto-resume)")

            # 4. Speaker BG=ON + Whitelist concurrency matrix (real K80U packages!)
            cfg_bg_wl = make_cfg(mode="whitelist", bg=True)
            # Single authorized -> Path 1 fast-path (~12ms zero DSP!)
            r = eval_pol(lib, cfg_bg_wl, "speaker", [kugou])
            assert r["path"] == PATH_SPEAKER_FAST and not r["suppress"] and r["reason"] == "SINGLE_SOURCE_FAST_PATH"
            # Kugou BG + Douyin/HoK/DeadCells FG -> Path 2 isolated DSP ONLY for Kugou, stock suppressed!
            for fg_name, fg in [("Douyin", douyin), ("HoK", hok), ("DeadCells", deadcells)]:
                r = eval_pol(lib, cfg_bg_wl, "speaker", [kugou, fg])
                assert r["path"] == PATH_ISOLATED_DSP and r["suppress"], (fg_name, r)
                assert r["auth_uids"] == [10488] and r["blocked_uids"] == [fg[0]], (fg_name, r)
            # Kugou BG + Netease FG (both whitelisted) -> both authorized in Path 2!
            r = eval_pol(lib, cfg_bg_wl, "speaker", [kugou, netease])
            assert r["path"] == PATH_ISOLATED_DSP and r["suppress"]
            assert r["auth_uids"] == [10395, 10488] and r["blocked_uids"] == []
            # Unlisted only -> Pause Gate
            r = eval_pol(lib, cfg_bg_wl, "speaker", [douyin, hok])
            assert r["path"] == PATH_PAUSE_GATE and r["reason"] == "NO_AUTHORIZED_STREAM"
            print("  [PASS] 4. Speaker BG=ON + Whitelist concurrency (Kugou + Douyin/HoK/DeadCells/Netease)")

            # 5. Speaker BG=ON + Global: all media/games authorized, clicks/notifs strictly excluded
            cfg_bg_gl = make_cfg(mode="global", bg=True)
            r = eval_pol(lib, cfg_bg_gl, "speaker", [kugou, hok, click, notif])
            assert r["path"] == PATH_ISOLATED_DSP and r["suppress"]
            assert r["auth_uids"] == [10376, 10488] and r["blocked_uids"] == []
            print("  [PASS] 5. Speaker BG=ON + Global multi-source (system clicks/notifs excluded)")

            # 6. Bluetooth A2DP/BLE: all 11 auto codecs + per-device override + BG=OFF Pause Gate + ROUTE_DISCOVERY_PENDING
            expected_codecs = {
                "LC3": 25, "APTX_LL": 35, "LHDC_LL": 45, "APTX_ADAPTIVE": 65,
                "MIHC": 80, "APTX": 100, "LHDC": 120, "APTX_HD": 155,
                "AAC": 160, "SBC": 190, "LDAC": 240,
            }
            cfg_bt = make_cfg(mode="whitelist", bg=True, bt=True, bt_auto=True, bt_off=175,
                              bt_devs={"AirPods 5": 142})
            for codec, ms in expected_codecs.items():
                route = "bluetooth_ble" if codec == "LC3" else "bluetooth_a2dp"
                r = eval_pol(lib, cfg_bt, route, [kugou], bt_codec=codec)
                assert r["path"] == PATH_ISOLATED_DSP and r["delay_ms"] == ms and r["suppress"], (codec, r)
            # BT idle / paused / disabled / Pause Gate ALL suppress stock pool (defeats MTK isA2HAllowed()==2 standby bug!)
            # and NEVER report PATH_SPEAKER_FAST!
            r = eval_pol(lib, cfg_bt, "bluetooth_a2dp", [], bt_codec="AAC", bt_device="AirPods 5")
            assert r["path"] == PATH_NONE and r["reason"] == "BLUETOOTH_IDLE" and r["suppress"], r
            r = eval_pol(lib, make_cfg(mode="whitelist", bg=True, bt=False), "bluetooth_a2dp", [kugou], bt_codec="AAC")
            assert r["path"] == PATH_NONE and r["reason"] == "BLUETOOTH_ROUTE_DISABLED" and r["suppress"], r
            r = eval_pol(lib, cfg_bt, "idle", [], bt_codec="AAC", bt_device="AirPods 5")
            assert r["path"] == PATH_NONE and r["reason"] == "BLUETOOTH_IDLE" and r["suppress"], r
            r = eval_pol(lib, cfg_bt, "idle", [])
            assert r["path"] == PATH_NONE and r["reason"] == "IDLE" and not r["suppress"], r
            # Per-device override beats auto codec
            r = eval_pol(lib, cfg_bt, "bluetooth_a2dp", [kugou], bt_codec="AAC", bt_device="AirPods 5")
            assert r["path"] == PATH_ISOLATED_DSP and r["delay_ms"] == 142 and r["suppress"]
            # Manual fallback when auto off
            cfg_bt_man = make_cfg(mode="whitelist", bg=False, bt=True, bt_auto=False, bt_off=210)
            r = eval_pol(lib, cfg_bt_man, "bluetooth_a2dp", [kugou], bt_codec="LDAC")
            assert r["path"] == PATH_ISOLATED_DSP and r["delay_ms"] == 210 and r["suppress"]
            # BG=OFF 2+ sources on BT -> Pause Gate (stock pool remains suppressed!)
            r = eval_pol(lib, cfg_bt_man, "bluetooth_a2dp", [kugou, douyin], bt_codec="AAC")
            assert r["path"] == PATH_PAUSE_GATE and r["reason"] == "MULTI_SOURCE_BG_OFF" and r["suppress"]
            # Pending route discovery -> Pause Gate (non-teardown)
            r = eval_pol(lib, cfg_bt, "pending", [kugou])
            assert r["path"] == PATH_PAUSE_GATE and r["reason"] == "ROUTE_DISCOVERY_PENDING"
            print("  [PASS] 6. Bluetooth A2DP/BLE 11-codec table + standby suppress + idle=none + Pause Gate")

            # 7. USB route: normal (BG=ON & BG=OFF) + idle suppress + per-device override + Hi-Res Direct guard + wired unsupported
            cfg_usb = make_cfg(mode="whitelist", bg=True, usb=True, usb_hires=True, usb_off=20,
                               usb_devs={"HiBy FC3": 12})
            r = eval_pol(lib, cfg_usb, "usb", [kugou])
            assert r["path"] == PATH_ISOLATED_DSP and r["delay_ms"] == 20 and r["suppress"]
            r = eval_pol(lib, make_cfg(mode="whitelist", bg=False, usb=True, usb_off=25), "usb", [kugou])
            assert r["path"] == PATH_ISOLATED_DSP and r["delay_ms"] == 25 and r["suppress"]
            r = eval_pol(lib, cfg_usb, "usb", [], usb_device="Apple EarPods")
            assert r["path"] == PATH_NONE and r["reason"] == "USB_IDLE" and r["suppress"]
            r = eval_pol(lib, cfg_usb, "usb", [kugou], usb_device="HiBy FC3")
            assert r["path"] == PATH_ISOLATED_DSP and r["delay_ms"] == 12 and r["suppress"]
            r = eval_pol(lib, cfg_usb, "usb", [kugou], usb_hires_direct=True)
            assert r["path"] == PATH_PAUSE_GATE and r["reason"] == "USB_HIRES_DIRECT_PRESERVED" and r["suppress"]
            r = eval_pol(lib, make_cfg(mode="whitelist", bg=True, usb=True, usb_hires=False),
                         "usb", [kugou], usb_hires_direct=True)
            assert r["path"] == PATH_ISOLATED_DSP and r["suppress"]
            r = eval_pol(lib, cfg_all, "wired", [kugou])
            assert r["path"] == PATH_UNSUPPORTED
            print("  [PASS] 7. USB BG=ON/OFF + idle suppress + per-device + Hi-Res-Direct guard + wired unsupported")

            # 8. BT/USB Seek ROUTE_DISCOVERY_PENDING 750ms hysteresis grace window (never hides calls!)
            def run_hyst(prev_r, prev_c, prev_bd, prev_ud, psince, cur_r, amode, playing, strms, armed, now_ms):
                arr = (StreamSpec * max(1, len(strms)))()
                for i, s in enumerate(strms):
                    uid, pkg, usage, flags, active, fg = s
                    arr[i].uid, arr[i].package, arr[i].usage, arr[i].flags = uid, pkg.encode(), usage, flags
                    arr[i].active, arr[i].foreground = (1 if active else 0), (1 if fg else 0)
                or_b, oc_b, ob_b, ou_b = (C.create_string_buffer(64) for _ in range(4))
                rem, ksup, nps = C.c_int64(), C.c_int(), C.c_int64()
                assert lib.t_eval_hysteresis(
                    prev_r.encode(), prev_c.encode(), prev_bd.encode(), prev_ud.encode(), psince,
                    cur_r.encode(), amode, 1 if playing else 0, arr, len(strms),
                    1 if armed else 0, now_ms,
                    or_b, 64, oc_b, 64, ob_b, 64, ou_b, 64,
                    C.byref(rem), C.byref(ksup), C.byref(nps),
                ) == 0
                return or_b.value.decode(), oc_b.value.decode(), ob_b.value.decode(), ou_b.value.decode(), rem.value, bool(ksup.value), nps.value

            # At t=1000, armed BT stream transiently emits route="pending" with cleared codec/device -> holds BT+AAC+AirPods 5 for 750ms!
            er, ec, ebd, eud, rem, ksup, nps = run_hyst(
                "bluetooth_a2dp", "AAC", "AirPods 5", "", 0,
                "pending", 0, True, [kugou], True, 1000,
            )
            assert er == "bluetooth_a2dp" and ec == "AAC" and ebd == "AirPods 5"
            assert rem == 750 and ksup is True and nps == 1000
            # At t=1400 (elapsed=400 < 750) -> still held with rem=350ms
            er, ec, ebd, _, rem, ksup, nps = run_hyst(
                "bluetooth_a2dp", "AAC", "AirPods 5", "", 1000,
                "pending", 0, True, [kugou], True, 1400,
            )
            assert er == "bluetooth_a2dp" and rem == 350 and ksup is True
            # At t=1750 (elapsed=750 >= 750) -> expires honestly to "pending", keeping stock pool suppressed!
            er, _, _, _, rem, ksup, _ = run_hyst(
                "bluetooth_a2dp", "AAC", "AirPods 5", "", 1000,
                "pending", 0, True, [kugou], True, 1750,
            )
            assert er == "pending" and rem == 0 and ksup is True
            # Paused/idle on BT when "pending" -> resolves directly to "bluetooth_a2dp" (BLUETOOTH_IDLE, not pending pause gate)
            er, _, _, _, rem, ksup, nps = run_hyst(
                "bluetooth_a2dp", "AAC", "AirPods 5", "", 0,
                "pending", 0, False, [], False, 2000,
            )
            assert er == "bluetooth_a2dp" and rem == 0 and ksup is True and nps == 0
            # USB seek preserves usb_device
            er, _, _, eud, rem, ksup, _ = run_hyst(
                "usb", "", "", "HiBy FC3", 0,
                "pending", 0, True, [kugou], True, 3000,
            )
            assert er == "usb" and eud == "HiBy FC3" and rem == 750 and ksup is True
            # Call red line bypasses grace immediately!
            er, _, _, _, rem, ksup, nps = run_hyst(
                "bluetooth_a2dp", "AAC", "AirPods 5", "", 1000,
                "pending", 2, True, [kugou], True, 1100,
            )
            assert er == "pending" and rem == 0 and ksup is False and nps == 0
            print("  [PASS] 8. BT/USB seek 750ms ROUTE_DISCOVERY_PENDING grace + call red-line bypass")

            # 9. L3 CS35L43 honest tri-state ("pass" | "standby" | "fail") & 4-Layer state.json v3 serialization
            sbuf = C.create_string_buffer(32768)
            # Idle/unchecked (!lease_held, passed=0, checked=0) -> MUST be "standby", NEVER "fail"!
            assert lib.t_emit_l3_state_variant(0, 0, 0, 0, 12, b"", b"", 0, sbuf, 32768) == 0
            v_idle = json.loads(sbuf.value.decode())
            assert v_idle["diagnostics"]["l3_alsa_lease"]["cs35l43_state"] == "standby"
            assert v_idle["diagnostics"]["l3_alsa_lease"]["cs35l43_isolation_ok"] is False
            assert v_idle["playback"]["usb_hires_direct"] is False
            # Read-only verified (!lease_held, checked=1, 12/12 OK) -> "pass"
            assert lib.t_emit_l3_state_variant(0, 1, 1, 12, 12, b"", b"", 1, sbuf, 32768) == 0
            v_ro_ok = json.loads(sbuf.value.decode())
            assert v_ro_ok["diagnostics"]["l3_alsa_lease"]["cs35l43_state"] == "pass"
            assert v_ro_ok["diagnostics"]["l3_alsa_lease"]["cs35l43_isolation_ok"] is True
            assert v_ro_ok["diagnostics"]["l3_alsa_lease"]["cs35l43_checks_passed"] == 12
            assert v_ro_ok["playback"]["usb_hires_direct"] is True
            # Real mismatch (11/12, failed_control="B PCM Source") -> "fail"
            assert lib.t_emit_l3_state_variant(1, 1, 0, 11, 12, b"B PCM Source", b"", 0, sbuf, 32768) == 0
            v_fail = json.loads(sbuf.value.decode())
            assert v_fail["diagnostics"]["l3_alsa_lease"]["cs35l43_state"] == "fail"
            assert v_fail["diagnostics"]["l3_alsa_lease"]["cs35l43_failed_control"] == "B PCM Source"

            assert lib.t_emit_sample_state_v3(sbuf, 32768) == 0
            st = json.loads(sbuf.value.decode())
            assert st["schema"] == 3 and st["daemon_version"] == "3.0.0"
            assert st["hardware"]["lra_f0_hz"] == 130.0
            assert st["playback"]["streams"][0]["package"] == "com.kugou.android.lite"
            assert st["diagnostics"]["l1_hal"]["pool_magic"] == "A2H2"
            assert st["diagnostics"]["l1_hal"]["stock_suppressed_for_path2"] is True
            assert st["diagnostics"]["l2_policy"]["active_path"] == "path2_isolated_dsp"
            assert st["diagnostics"]["l3_alsa_lease"]["cs35l43_checks_passed"] == 12
            assert st["diagnostics"]["l3_alsa_lease"]["cs35l43_state"] == "pass"
            assert st["diagnostics"]["l4_pcm_live"]["active_sink"] == "tdm_a2h_slot23"
            assert st["diagnostics"]["l4_pcm_live"]["pcm_state"] == "RUNNING"
            assert st["diagnostics"]["l4_pcm_live"]["hw_ptr"] == 46560
            print("  [PASS] 9. L3 CS35L43 tri-state (pass/standby/fail) & 4-Layer state.json v3 schema verified")

            # 10. Honest idle speaker active_path=="none" & honest l4.active_sink gating (#96 Bug B)
            for bg_flag in (False, True):
                r_idle_spk = eval_pol(lib, make_cfg(mode="whitelist", bg=bg_flag), "speaker", [])
                assert r_idle_spk["path"] == PATH_NONE and r_idle_spk["reason"] == "IDLE", (bg_flag, r_idle_spk)
                assert not r_idle_spk["suppress"]
            r_unauth_bg_off = eval_pol(lib, make_cfg(mode="whitelist", bg=False), "speaker", [douyin])
            assert r_unauth_bg_off["path"] == PATH_NONE and r_unauth_bg_off["reason"] == "NO_AUTHORIZED_STREAM", r_unauth_bg_off
            assert not r_unauth_bg_off["suppress"]

            raw_wl = json.dumps(make_cfg(mode="whitelist", bg=False)).encode()
            raw_off = json.dumps(make_cfg(mode="off", bg=False)).encode()
            raw_spk_off = json.dumps(make_cfg(mode="whitelist", speaker=False)).encode()
            # NEVER report stock_speaker_a2h when haptics_source != "A2H"
            for bad_src in (b"Off", b"PCM", b"Unknown", b""):
                assert lib.t_stock_sink_active(raw_wl, len(raw_wl), PATH_SPEAKER_FAST, 1, b"speaker", 1, 0, bad_src) == 0
            # Report stock_speaker_a2h ONLY when Path 1 active + authorized + speaker + playing + !suppressed + "A2H"
            assert lib.t_stock_sink_active(raw_wl, len(raw_wl), PATH_SPEAKER_FAST, 1, b"speaker", 1, 0, b"A2H") == 1
            assert lib.t_stock_sink_active(raw_wl, len(raw_wl), PATH_SPEAKER_FAST, 0, b"speaker", 1, 0, b"A2H") == 0
            assert lib.t_stock_sink_active(raw_wl, len(raw_wl), PATH_NONE, 1, b"speaker", 1, 0, b"A2H") == 0
            assert lib.t_stock_sink_active(raw_wl, len(raw_wl), PATH_SPEAKER_FAST, 1, b"speaker", 0, 0, b"A2H") == 0
            assert lib.t_stock_sink_active(raw_wl, len(raw_wl), PATH_SPEAKER_FAST, 1, b"speaker", 1, 1, b"A2H") == 0
            assert lib.t_stock_sink_active(raw_wl, len(raw_wl), PATH_SPEAKER_FAST, 1, b"bluetooth_a2dp", 1, 0, b"A2H") == 0
            assert lib.t_stock_sink_active(raw_off, len(raw_off), PATH_SPEAKER_FAST, 1, b"speaker", 1, 0, b"A2H") == 0
            assert lib.t_stock_sink_active(raw_spk_off, len(raw_spk_off), PATH_SPEAKER_FAST, 1, b"speaker", 1, 0, b"A2H") == 0
            print("  [PASS] 10. Honest idle speaker active_path==none & l4.active_sink requires live A2H")

            # 11. Solo speaker Path 1 -> Path 2 auto-promotion (450 ms grace, sticky, Pause Gate override, resets)
            class PromoBox:
                def __init__(self) -> None:
                    self.pending_uid = C.c_int32(0)
                    self.pending_since = C.c_int64(0)
                    self.saw_off = C.c_int(0)
                    self.promoted_uid = C.c_int32(0)
                    self.promoted = C.c_int(0)
                    self.last_p1_uid = C.c_int32(0)

                def step(self, cfg, route, streams, haptics_src, now_ms,
                         alsa_avail=True, dsp_avail=True, lease_held=False,
                         audio_mode=0, sys_en=True):
                    raw = json.dumps(cfg).encode()
                    arr = (StreamSpec * max(1, len(streams)))()
                    for i, s in enumerate(streams):
                        uid, pkg, usage, flags, active, fg = s
                        arr[i].uid, arr[i].package, arr[i].usage, arr[i].flags = uid, pkg.encode(), usage, flags
                        arr[i].active, arr[i].foreground = (1 if active else 0), (1 if fg else 0)
                    rem = C.c_int64(0)
                    out = PolicyTestOut()
                    rc = lib.t_eval_solo_promo(
                        raw, len(raw), route.encode(), audio_mode, 1, 1 if sys_en else 0,
                        arr, len(streams), 1 if alsa_avail else 0, 1 if dsp_avail else 0,
                        haptics_src.encode(), 1 if lease_held else 0, now_ms,
                        C.byref(self.pending_uid), C.byref(self.pending_since),
                        C.byref(self.saw_off), C.byref(self.promoted_uid),
                        C.byref(self.promoted), C.byref(self.last_p1_uid),
                        C.byref(rem), C.byref(out),
                    )
                    assert rc == 0
                    return {
                        "path": out.path,
                        "reason": out.block_reason.decode(),
                        "suppress": bool(out.suppress_stock_pool),
                        "delay_ms": out.target_delay_ms,
                        "auth_uids": [out.authorized_uids[i] for i in range(out.auth_uid_count)],
                        "rem_ms": rem.value,
                        "promoted": bool(self.promoted.value),
                        "promoted_uid": self.promoted_uid.value,
                        "pending_uid": self.pending_uid.value,
                    }

            cfg_gl_bgoff = make_cfg(mode="global", bg=False)
            pb = PromoBox()
            # Unregistered solo game (Dead Cells FAST 0x4) stays haptics_source=="Off" -> 450 ms grace -> promotes!
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 1000)
            assert r["path"] == PATH_SPEAKER_FAST and r["rem_ms"] == 450 and not r["promoted"] and not r["suppress"], r
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 1300)
            assert r["path"] == PATH_SPEAKER_FAST and r["rem_ms"] == 150 and not r["promoted"], r
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 1450)
            assert r["path"] == PATH_ISOLATED_DSP and r["delay_ms"] == 0 and r["suppress"], r
            assert r["reason"] == "SPEAKER_PATH2_FALLBACK_STOCK_IDLE" and r["promoted"] and r["promoted_uid"] == 10477
            assert r["auth_uids"] == [10477] and r["rem_ms"] == 0
            # Sticky while our own Path 2 lease turns haptics_source=="A2H" (zero flapping!)
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells], "A2H", 5000, lease_held=True)
            assert r["path"] == PATH_ISOLATED_DSP and r["promoted"] and r["suppress"], r
            # CRITICAL: Pause Gate (BG=OFF + 2nd stream Kugou) MUST immediately yield even when promoted!
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells, kugou], "A2H", 5200, lease_held=True)
            assert r["path"] == PATH_PAUSE_GATE and r["reason"] == "MULTI_SOURCE_BG_OFF" and r["suppress"], r
            # 2nd stream exits -> same promoted solo game resumes Path 2 seamlessly
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 5600, lease_held=True)
            assert r["path"] == PATH_ISOLATED_DSP and r["promoted"] and r["promoted_uid"] == 10477, r
            # Active authorized UID changes to Kugou -> resets promotion so Kugou gets zero-overhead Path 1!
            r = pb.step(cfg_gl_bgoff, "speaker", [kugou], "Off", 6000, lease_held=False)
            assert r["path"] == PATH_SPEAKER_FAST and not r["promoted"] and not r["suppress"] and r["rem_ms"] == 450, r
            # Stock HAL activates A2H for Kugou at +150 ms -> grace timer cancelled immediately!
            r = pb.step(cfg_gl_bgoff, "speaker", [kugou], "A2H", 6150)
            assert r["path"] == PATH_SPEAKER_FAST and not r["promoted"] and r["rem_ms"] == 0 and r["pending_uid"] == 0, r
            # Back-to-back UID switch Kugou(A2H) -> DeadCells while A2H still decaying -> 1-shot 450 ms verify -> promotes!
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells], "A2H", 7000)
            assert r["path"] == PATH_SPEAKER_FAST and not r["promoted"] and r["rem_ms"] == 450, r
            r = pb.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 7450)
            assert r["path"] == PATH_ISOLATED_DSP and r["promoted"] and r["promoted_uid"] == 10477, r
            # Stream stops (idle) -> resets promotion cleanly
            r = pb.step(cfg_gl_bgoff, "speaker", [], "Off", 8000)
            assert r["path"] == PATH_NONE and not r["promoted"] and r["promoted_uid"] == 0 and r["rem_ms"] == 0, r

            # Reset/block guards: route switch, mode=off, speaker=off, sys_haptic=0, call red line, RichTap PCM, unauthorized, dsp missing
            for label, fn in [
                ("route->bt", lambda box: box.step(make_cfg(mode="global", bt=True), "bluetooth_a2dp", [deadcells], "Off", 2000)),
                ("mode=off", lambda box: box.step(make_cfg(mode="off"), "speaker", [deadcells], "Off", 2000)),
                ("speaker=off", lambda box: box.step(make_cfg(mode="global", speaker=False), "speaker", [deadcells], "Off", 2000)),
                ("sys_haptic=0", lambda box: box.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 2000, sys_en=False)),
                ("call_mode=2", lambda box: box.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 2000, audio_mode=2)),
            ]:
                b2 = PromoBox()
                b2.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 1000)
                assert b2.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 1450)["promoted"]
                rr = fn(b2)
                assert not rr["promoted"] and rr["rem_ms"] == 0, (label, rr)

            # Foreign PCM (RichTap) & unauthorized stream & missing a2h_dsp & active teardown lease must NEVER promote
            b_pcm = PromoBox()
            assert b_pcm.step(cfg_gl_bgoff, "speaker", [deadcells], "PCM", 1000)["rem_ms"] == 0
            assert not b_pcm.step(cfg_gl_bgoff, "speaker", [deadcells], "PCM", 2000)["promoted"]
            b_unauth = PromoBox()
            r_u = b_unauth.step(make_cfg(mode="whitelist", bg=False), "speaker", [deadcells], "Off", 1000)
            assert r_u["path"] == PATH_NONE and r_u["rem_ms"] == 0 and not r_u["promoted"]
            b_nodsp = PromoBox()
            assert b_nodsp.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 1000, dsp_avail=False)["rem_ms"] == 0
            b_lease = PromoBox()
            assert b_lease.step(cfg_gl_bgoff, "speaker", [deadcells], "Off", 1000, lease_held=True)["rem_ms"] == 0

            # Xiaomi fade_app ghost scenario: BG=OFF sgame+kugou -> PAUSE_GATE -> kugou faded (sgame solo) -> HAL stuck Off -> promotes!
            b_fade = PromoBox()
            cfg_wl_hok = make_cfg(mode="whitelist", bg=False)
            cfg_wl_hok["whitelist"].append({"package": "com.tencent.tmgp.sgame", "enabled": True})
            r_f1 = b_fade.step(cfg_wl_hok, "speaker", [hok, kugou], "Off", 1000)
            assert r_f1["path"] == PATH_PAUSE_GATE and r_f1["reason"] == "MULTI_SOURCE_BG_OFF"
            r_f2 = b_fade.step(cfg_wl_hok, "speaker", [hok], "Off", 1200)
            assert r_f2["path"] == PATH_SPEAKER_FAST and r_f2["rem_ms"] == 450 and not r_f2["promoted"]
            r_f3 = b_fade.step(cfg_wl_hok, "speaker", [hok], "Off", 1650)
            assert r_f3["path"] == PATH_ISOLATED_DSP and r_f3["promoted"] and r_f3["promoted_uid"] == 10376
            print("  [PASS] 11. Solo speaker 450 ms Path 2 auto-promotion, sticky, Pause Gate override & fade_app recovery")

            # 12. Regression: Path 2 -> Path 1 release grace prevents spurious Kugou Lite (10488) promotion!
            # Mirrors live 4-day K80U log (2026-12-06 18:36:25.111 -> 18:36:25.574):
            # browndust2 (10322) + kugou.lite (10488) on Path 2 -> bg=off YIELD -> browndust2 exits -> Path 2 RELEASED.
            assert lib.t_can_unsuppress_stock_pool(0, 1, 1) == 0, "MUST defer stock pool unsuppression while Path 2 release pending!"
            assert lib.t_can_unsuppress_stock_pool(1, 1, 0) == 0, "MUST keep stock pool suppressed when policy wants suppress!"
            assert lib.t_can_unsuppress_stock_pool(0, 0, 0) == 0, "No-op when stock pool is not suppressed!"
            assert lib.t_can_unsuppress_stock_pool(0, 1, 0) == 1, "MUST unsuppress stock pool once Path 2 release completes!"

            browndust2 = (10322, "com.neowizgames.game.browndust2", 14, 0x0, True, True)
            cfg_wl_bgon = make_cfg(mode="whitelist", bg=True)
            cfg_wl_bgon["whitelist"].append({"package": "com.neowizgames.game.browndust2", "enabled": True})
            cfg_wl_bgoff = make_cfg(mode="whitelist", bg=False)
            cfg_wl_bgoff["whitelist"].append({"package": "com.neowizgames.game.browndust2", "enabled": True})

            b_rel = PromoBox()
            # t=1000: Path 2 concurrent active (browndust2 + kugou)
            r_r1 = b_rel.step(cfg_wl_bgon, "speaker", [browndust2, kugou], "A2H", 1000, lease_held=True)
            assert r_r1["path"] == PATH_ISOLATED_DSP and r_r1["suppress"] and r_r1["rem_ms"] == 0
            # t=2000: user toggles bg=off -> Path 2 YIELD (MULTI_SOURCE_BG_OFF), lease still held
            r_r2 = b_rel.step(cfg_wl_bgoff, "speaker", [browndust2, kugou], "Off", 2000, lease_held=True)
            assert r_r2["path"] == PATH_PAUSE_GATE and r_r2["reason"] == "MULTI_SOURCE_BG_OFF" and r_r2["suppress"]
            # t=5000: browndust2 exits -> Path2 RELEASED sent; while ALSA lease/capture teardown in-flight (lease_held=True),
            # solo_promo MUST NOT start its 450 ms timer!
            r_r3 = b_rel.step(cfg_wl_bgoff, "speaker", [kugou], "Off", 5000, lease_held=True)
            assert r_r3["path"] == PATH_SPEAKER_FAST and r_r3["rem_ms"] == 0 and r_r3["pending_uid"] == 0 and not r_r3["promoted"], r_r3
            r_r4 = b_rel.step(cfg_wl_bgoff, "speaker", [kugou], "Off", 5180, lease_held=True)
            assert r_r4["path"] == PATH_SPEAKER_FAST and r_r4["rem_ms"] == 0 and r_r4["pending_uid"] == 0 and not r_r4["promoted"], r_r4
            # t=5200: Path 2 release + capture_stop + stock pool unsuppress + trigger_hal_reeval complete!
            # Clean full 450 ms window starts NOW (deadline=5650).
            r_r5 = b_rel.step(cfg_wl_bgoff, "speaker", [kugou], "Off", 5200, lease_held=False)
            assert r_r5["path"] == PATH_SPEAKER_FAST and r_r5["rem_ms"] == 450 and r_r5["pending_uid"] == 10488 and not r_r5["promoted"], r_r5
            # t=5463 (+463 ms after initial release cmd, where old code spuriously promoted Kugou!) -> STILL on Path 1!
            r_r6 = b_rel.step(cfg_wl_bgoff, "speaker", [kugou], "Off", 5463, lease_held=False)
            assert r_r6["path"] == PATH_SPEAKER_FAST and r_r6["rem_ms"] == 187 and not r_r6["promoted"], r_r6
            # t=5500: stock MTK HAL finishes reclaiming Path 1 (Haptics Source == "A2H") -> grace cancelled immediately!
            r_r7 = b_rel.step(cfg_wl_bgoff, "speaker", [kugou], "A2H", 5500, lease_held=False)
            assert r_r7["path"] == PATH_SPEAKER_FAST and r_r7["rem_ms"] == 0 and r_r7["pending_uid"] == 0 and not r_r7["promoted"], r_r7
            assert b_rel.last_p1_uid.value == 10488
            # Negative control: unregistered solo game (browndust2) staying Off for full 450 ms AFTER clean release still promotes!
            b_rel2 = PromoBox()
            r_n1 = b_rel2.step(cfg_wl_bgoff, "speaker", [browndust2], "Off", 5000, lease_held=True)
            assert r_n1["rem_ms"] == 0 and not r_n1["promoted"]
            r_n2 = b_rel2.step(cfg_wl_bgoff, "speaker", [browndust2], "Off", 5200, lease_held=False)
            assert r_n2["rem_ms"] == 450 and not r_n2["promoted"]
            r_n3 = b_rel2.step(cfg_wl_bgoff, "speaker", [browndust2], "Off", 5650, lease_held=False)
            assert r_n3["path"] == PATH_ISOLATED_DSP and r_n3["promoted"] and r_n3["promoted_uid"] == 10322, r_n3
            print("  [PASS] 12. Path 2 -> Path 1 release grace defers unsuppress & prevents spurious Kugou (10488) promotion")

            # 13. Regression: idle capture_state clears stale raw_zero_windows & capture_clock_stable in status --json
            for idle_state in (b"idle", b""):
                assert lib.t_emit_l2_capture_variant(idle_state, 1, 5, sbuf, 32768) == 0
                l2_idle = json.loads(sbuf.value.decode())["diagnostics"]["l2_policy"]
                assert l2_idle["capture_state"] == "idle", l2_idle
                assert l2_idle["raw_zero_windows"] == 0, l2_idle
                assert l2_idle["capture_clock_stable"] is False, l2_idle
            assert lib.t_emit_l2_capture_variant(b"capturing", 1, 5, sbuf, 32768) == 0
            l2_cap = json.loads(sbuf.value.decode())["diagnostics"]["l2_policy"]
            assert l2_cap["capture_state"] == "capturing"
            assert l2_cap["raw_zero_windows"] == 5
            assert l2_cap["capture_clock_stable"] is True
            assert lib.t_emit_l2_capture_variant(b"error", 0, 5, sbuf, 32768) == 0
            l2_err = json.loads(sbuf.value.decode())["diagnostics"]["l2_policy"]
            assert l2_err["capture_state"] == "error" and l2_err["raw_zero_windows"] == 5
            print("  [PASS] 13. Idle capture_state zeroes stale raw_zero_windows & capture_clock_stable")

            print("\nALL POLICY MATRIX & STATE v3 TESTS PASSED (13/13 suites)")
            return 0
        finally:
            C.windll.kernel32.FreeLibrary(C.c_void_p(lib._handle))


if __name__ == "__main__":
    raise SystemExit(main())
