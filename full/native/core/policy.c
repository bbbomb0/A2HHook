/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/policy.h"
#include "a2h/util.h"

/* Android AudioAttributes usage constants */
#define USAGE_UNKNOWN                       0
#define USAGE_MEDIA                         1
#define USAGE_VOICE_COMMUNICATION           2
#define USAGE_VOICE_COMMUNICATION_SIGNALING 3
#define USAGE_GAME                          14

#define FLAG_MUTE_HAPTIC                    0x800

bool a2h_policy_is_pkg_whitelisted(const a2h_config_t *cfg, const char *pkg) {
    if (!cfg || !pkg || !pkg[0]) return false;
    for (uint32_t i = 0; i < cfg->whitelist_count && i < A2H_MAX_WHITELIST; i++) {
        if (cfg->whitelist[i].enabled && a2h_strcmp(cfg->whitelist[i].package, pkg) == 0) {
            return true;
        }
    }
    return false;
}

int32_t a2h_policy_compute_bt_delay(const a2h_config_t *cfg,
                                    const char *bt_codec,
                                    const char *bt_device) {
    if (!cfg) return 160;
    /* 1. Per-device override takes highest priority */
    if (bt_device && bt_device[0]) {
        for (uint32_t i = 0; i < cfg->routes.bt_device_offset_count && i < A2H_MAX_DEVICE_OFFSETS; i++) {
            if (a2h_strcmp(cfg->routes.bt_device_offsets[i].device, bt_device) == 0) {
                return a2h_clamp_i32(cfg->routes.bt_device_offsets[i].offset_ms, 0, A2H_BT_DELAY_MAX_MS);
            }
        }
    }
    /* 2. Auto-codec latency table (CONTRACT_V3_FULL §3.4) */
    if (cfg->routes.bt_auto_codec_comp && bt_codec && bt_codec[0]) {
        if (a2h_strcasecmp(bt_codec, "LC3") == 0)            return 25;
        if (a2h_strcasecmp(bt_codec, "APTX_LL") == 0)        return 35;
        if (a2h_strcasecmp(bt_codec, "LHDC_LL") == 0)        return 45;
        if (a2h_strcasecmp(bt_codec, "APTX_ADAPTIVE") == 0)  return 65;
        if (a2h_strcasecmp(bt_codec, "MIHC") == 0)           return 80;
        if (a2h_strcasecmp(bt_codec, "APTX") == 0)           return 100;
        if (a2h_strcasecmp(bt_codec, "LHDC") == 0)           return 120;
        if (a2h_strcasecmp(bt_codec, "APTX_HD") == 0)        return 155;
        if (a2h_strcasecmp(bt_codec, "AAC") == 0)            return 160;
        if (a2h_strcasecmp(bt_codec, "SBC") == 0)            return 190;
        if (a2h_strcasecmp(bt_codec, "LDAC") == 0)           return 240;
    }
    return a2h_clamp_i32(cfg->routes.bt_latency_offset_ms, 0, A2H_BT_DELAY_MAX_MS);
}

int32_t a2h_policy_compute_usb_delay(const a2h_config_t *cfg,
                                     const char *usb_device) {
    if (!cfg) return 20;
    if (usb_device && usb_device[0]) {
        for (uint32_t i = 0; i < cfg->routes.usb_device_offset_count && i < A2H_MAX_DEVICE_OFFSETS; i++) {
            if (a2h_strcmp(cfg->routes.usb_device_offsets[i].device, usb_device) == 0) {
                return a2h_clamp_i32(cfg->routes.usb_device_offsets[i].offset_ms, 0, A2H_USB_DELAY_MAX_MS);
            }
        }
    }
    return a2h_clamp_i32(cfg->routes.usb_latency_offset_ms, 0, A2H_USB_DELAY_MAX_MS);
}

static bool uid_array_contains(const int32_t *arr, uint32_t count, int32_t uid) {
    for (uint32_t i = 0; i < count; i++) {
        if (arr[i] == uid) return true;
    }
    return false;
}

static void uid_array_insert_sorted(int32_t *arr, uint32_t *count, uint32_t cap, int32_t uid) {
    if (uid_array_contains(arr, *count, uid)) return;
    if (*count >= cap) return;
    uint32_t pos = *count;
    while (pos > 0 && arr[pos - 1u] > uid) {
        arr[pos] = arr[pos - 1u];
        pos--;
    }
    arr[pos] = uid;
    (*count)++;
}

static void uid_array_remove(int32_t *arr, uint32_t *count, int32_t uid) {
    for (uint32_t i = 0; i < *count; i++) {
        if (arr[i] == uid) {
            for (uint32_t j = i; j + 1u < *count; j++) {
                arr[j] = arr[j + 1u];
            }
            (*count)--;
            return;
        }
    }
}

static bool is_bt_route(const char *route) {
    return route && (a2h_strcmp(route, "bluetooth_a2dp") == 0 ||
                     a2h_strcmp(route, "bluetooth_ble") == 0);
}

static bool is_ext_dsp_route(const char *route) {
    return is_bt_route(route) || (route && a2h_strcmp(route, "usb") == 0);
}

static bool is_pending_route(const char *route) {
    return route && (a2h_strcmp(route, "pending") == 0 ||
                     a2h_strcmp(route, "discovery_pending") == 0);
}

static bool has_active_voice_stream(const a2h_playback_state_t *pb) {
    uint32_t sc = pb->stream_count;
    if (sc > A2H_MAX_STREAMS) sc = A2H_MAX_STREAMS;
    for (uint32_t i = 0; i < sc; i++) {
        const a2h_stream_info_t *s = &pb->streams[i];
        if (s->active && (s->usage == USAGE_VOICE_COMMUNICATION ||
                          s->usage == USAGE_VOICE_COMMUNICATION_SIGNALING)) {
            return true;
        }
    }
    return false;
}

static bool has_active_media_stream(const a2h_playback_state_t *pb) {
    uint32_t sc = pb->stream_count;
    if (sc > A2H_MAX_STREAMS) sc = A2H_MAX_STREAMS;
    for (uint32_t i = 0; i < sc; i++) {
        const a2h_stream_info_t *s = &pb->streams[i];
        if (!s->active) continue;
        if (s->usage == USAGE_MEDIA || s->usage == USAGE_GAME ||
            (s->usage == USAGE_UNKNOWN && s->uid >= 10000)) {
            return true;
        }
    }
    return false;
}

int64_t a2h_policy_apply_route_hysteresis(a2h_route_hysteresis_t *h,
                                          const a2h_playback_state_t *in_pb,
                                          bool path2_armed,
                                          int64_t now_mono_ms,
                                          a2h_playback_state_t *out_eval_pb,
                                          bool *out_keep_suppress) {
    if (out_keep_suppress) *out_keep_suppress = false;
    if (!in_pb || !out_eval_pb) return 0;
    *out_eval_pb = *in_pb;
    if (!h) return 0;

    /* Permanent red line: NEVER hold route grace during call/voice */
    if (in_pb->audio_mode != 0 || has_active_voice_stream(in_pb)) {
        h->pending_since_ms = 0;
        return 0;
    }

    const char *route = in_pb->active_route[0] ? in_pb->active_route : "idle";
    if (!is_pending_route(route)) {
        h->pending_since_ms = 0;
        if (a2h_strcmp(route, "idle") != 0) {
            bool was_bt  = is_bt_route(h->last_concrete_route);
            bool was_usb = (a2h_strcmp(h->last_concrete_route, "usb") == 0);
            a2h_strlcpy(h->last_concrete_route, route, sizeof(h->last_concrete_route));
            if (is_bt_route(route)) {
                if (!was_bt) {
                    h->last_bt_codec[0]  = '\0';
                    h->last_bt_device[0] = '\0';
                }
                if (in_pb->bt_codec[0]) {
                    a2h_strlcpy(h->last_bt_codec, in_pb->bt_codec, sizeof(h->last_bt_codec));
                }
                if (in_pb->bt_device[0]) {
                    a2h_strlcpy(h->last_bt_device, in_pb->bt_device, sizeof(h->last_bt_device));
                }
                h->last_usb_device[0] = '\0';
            } else if (a2h_strcmp(route, "usb") == 0) {
                if (!was_usb) h->last_usb_device[0] = '\0';
                if (in_pb->usb_device[0]) {
                    a2h_strlcpy(h->last_usb_device, in_pb->usb_device, sizeof(h->last_usb_device));
                }
                h->last_bt_codec[0]  = '\0';
                h->last_bt_device[0] = '\0';
            } else {
                h->last_bt_codec[0]   = '\0';
                h->last_bt_device[0]  = '\0';
                h->last_usb_device[0] = '\0';
            }
        }
        return 0;
    }

    /* Route is "pending" / "discovery_pending" */
    bool prev_ext = is_ext_dsp_route(h->last_concrete_route);
    if (!prev_ext) {
        h->pending_since_ms = 0;
        return 0;
    }

    /* Keep stock HAL RW pool suppressed throughout pending seek on BT/USB so MTK HAL cannot grab Haptics Source */
    if (out_keep_suppress) *out_keep_suppress = true;

    bool media_active = has_active_media_stream(in_pb);
    if (!in_pb->playing && !media_active) {
        /* Paused/idle on BT/USB: resolve honestly to BLUETOOTH_IDLE / USB_IDLE instead of pending pause gate */
        a2h_strlcpy(out_eval_pb->active_route, h->last_concrete_route, sizeof(out_eval_pb->active_route));
        h->pending_since_ms = 0;
        return 0;
    }

    if (path2_armed && media_active) {
        if (h->pending_since_ms == 0) {
            h->pending_since_ms = (now_mono_ms > 0) ? now_mono_ms : 1LL;
        }
        int64_t elapsed = (now_mono_ms >= h->pending_since_ms) ? (now_mono_ms - h->pending_since_ms) : 0LL;
        if (elapsed < A2H_ROUTE_PENDING_GRACE_MS) {
            a2h_strlcpy(out_eval_pb->active_route, h->last_concrete_route, sizeof(out_eval_pb->active_route));
            if (is_bt_route(h->last_concrete_route)) {
                if (!out_eval_pb->bt_codec[0] && h->last_bt_codec[0]) {
                    a2h_strlcpy(out_eval_pb->bt_codec, h->last_bt_codec, sizeof(out_eval_pb->bt_codec));
                }
                if (!out_eval_pb->bt_device[0] && h->last_bt_device[0]) {
                    a2h_strlcpy(out_eval_pb->bt_device, h->last_bt_device, sizeof(out_eval_pb->bt_device));
                }
            } else if (a2h_strcmp(h->last_concrete_route, "usb") == 0) {
                if (!out_eval_pb->usb_device[0] && h->last_usb_device[0]) {
                    a2h_strlcpy(out_eval_pb->usb_device, h->last_usb_device, sizeof(out_eval_pb->usb_device));
                }
            }
            return A2H_ROUTE_PENDING_GRACE_MS - elapsed;
        }
    } else {
        h->pending_since_ms = 0;
    }

    return 0;
}

void a2h_policy_evaluate(const a2h_config_t *cfg,
                         const a2h_playback_state_t *pb,
                         a2h_policy_decision_t *out) {
    if (!out) return;
    a2h_memset(out, 0, sizeof(*out));
    if (!cfg || !pb) {
        out->path = A2H_PATH_NONE;
        a2h_strlcpy(out->block_reason, "INVALID_INPUT", sizeof(out->block_reason));
        return;
    }

    const char *route = pb->active_route[0] ? pb->active_route : "idle";

    /* 1. PERMANENT RED LINE: Call / Voice Hard Block (FIRST!) */
    bool has_active_voice = false;
    uint32_t sc = pb->stream_count;
    if (sc > A2H_MAX_STREAMS) sc = A2H_MAX_STREAMS;
    for (uint32_t i = 0; i < sc; i++) {
        const a2h_stream_info_t *s = &pb->streams[i];
        if (s->active && (s->usage == USAGE_VOICE_COMMUNICATION ||
                          s->usage == USAGE_VOICE_COMMUNICATION_SIGNALING)) {
            has_active_voice = true;
            break;
        }
    }
    if (pb->audio_mode != 0 ||
        a2h_strcmp(route, "bluetooth_sco") == 0 ||
        a2h_strcmp(route, "earpiece") == 0 ||
        has_active_voice) {
        out->path                = A2H_PATH_BLOCKED_CALL;
        out->call_blocked        = true;
        out->suppress_stock_pool = false;
        out->auth_uid_count      = 0;
        a2h_strlcpy(out->block_reason, "CALL_OR_VOICE_PROTECTED", sizeof(out->block_reason));
        return;
    }

    /* 2. Mode OFF */
    if (cfg->mode == A2H_MODE_OFF) {
        out->path = A2H_PATH_NONE;
        a2h_strlcpy(out->block_reason, "MODE_OFF", sizeof(out->block_reason));
        return;
    }

    /* 3. System Setting OFF */
    if (pb->has_haptic_setting && !pb->system_haptic_media_enabled) {
        out->path = A2H_PATH_BLOCKED_SETTING;
        a2h_strlcpy(out->block_reason, "SYSTEM_HAPTIC_DISABLED", sizeof(out->block_reason));
        return;
    }

    /* 4. Filter Active Media/Game Streams (ignore clicks=13, notif=5..10, alarm=4, ringtone=6, voice=2..3) */
    int32_t all_media_uids[A2H_MAX_POLICY_UIDS];
    uint32_t all_media_count = 0;

    for (uint32_t i = 0; i < sc; i++) {
        const a2h_stream_info_t *s = &pb->streams[i];
        if (!s->active) continue;
        bool is_media_or_game = (s->usage == USAGE_MEDIA ||
                                 s->usage == USAGE_GAME ||
                                 (s->usage == USAGE_UNKNOWN && s->uid >= 10000));
        if (!is_media_or_game) continue;

        /* FLAG_MUTE_HAPTIC (0x800 / 0xA00) MUST NOT reject music/video streams */
        if ((s->flags & FLAG_MUTE_HAPTIC) != 0) {
            out->mute_haptic_ignored_count++;
        }

        uid_array_insert_sorted(all_media_uids, &all_media_count, A2H_MAX_POLICY_UIDS, s->uid);

        bool authorized = (cfg->mode == A2H_MODE_GLOBAL) ||
                          (cfg->mode == A2H_MODE_WHITELIST &&
                           a2h_policy_is_pkg_whitelisted(cfg, s->package));
        if (authorized) {
            uid_array_insert_sorted(out->authorized_uids, &out->auth_uid_count,
                                    A2H_MAX_POLICY_UIDS, s->uid);
            uid_array_remove(out->blocked_uids, &out->blocked_uid_count, s->uid);
        } else if (!uid_array_contains(out->authorized_uids, out->auth_uid_count, s->uid)) {
            uid_array_insert_sorted(out->blocked_uids, &out->blocked_uid_count,
                                    A2H_MAX_POLICY_UIDS, s->uid);
        }
    }

    out->total_media_uids = all_media_count;

    /* G3: Transient route discovery pending -> lightweight park without teardown */
    if (a2h_strcmp(route, "pending") == 0 || a2h_strcmp(route, "discovery_pending") == 0) {
        out->path = A2H_PATH_PAUSE_GATE;
        a2h_strlcpy(out->block_reason, "ROUTE_DISCOVERY_PENDING", sizeof(out->block_reason));
        return;
    }

    /* 5. Route Dispatch */
    if (a2h_strcmp(route, "idle") == 0 && out->total_media_uids == 0u) {
        if (pb->bt_codec[0] || pb->bt_device[0]) {
            out->path                = A2H_PATH_NONE;
            out->suppress_stock_pool = true;
            a2h_strlcpy(out->block_reason, "BLUETOOTH_IDLE", sizeof(out->block_reason));
            return;
        }
        if (pb->usb_device[0]) {
            out->path                = A2H_PATH_NONE;
            out->suppress_stock_pool = true;
            a2h_strlcpy(out->block_reason, "USB_IDLE", sizeof(out->block_reason));
            return;
        }
        out->path                = A2H_PATH_NONE;
        out->suppress_stock_pool = false;
        a2h_strlcpy(out->block_reason, "IDLE", sizeof(out->block_reason));
        return;
    }

    if (a2h_strcmp(route, "speaker") == 0 || a2h_strcmp(route, "idle") == 0) {
        if (!cfg->routes.speaker_enabled) {
            out->path = A2H_PATH_NONE;
            a2h_strlcpy(out->block_reason, "SPEAKER_ROUTE_DISABLED", sizeof(out->block_reason));
            return;
        }
        if (out->total_media_uids == 0u) {
            out->path                = A2H_PATH_NONE;
            out->suppress_stock_pool = false;
            a2h_strlcpy(out->block_reason, "IDLE", sizeof(out->block_reason));
            return;
        }
        if (!cfg->routes.bg_enabled) {
            if (out->total_media_uids == 1u && out->auth_uid_count == 1u) {
                out->path                = A2H_PATH_SPEAKER_FAST;
                out->suppress_stock_pool = false;
                out->block_reason[0]     = '\0';
            } else if (out->total_media_uids >= 2u) {
                /* Suppress stock RW .bss pool + nudge updateA2HMode() so non-low-latency games
                 * sharing PRIMARY/DEEP_BUFFER pause background Path 1 haptics immediately! */
                out->path                = A2H_PATH_PAUSE_GATE;
                out->suppress_stock_pool = true;
                a2h_strlcpy(out->block_reason, "MULTI_SOURCE_BG_OFF", sizeof(out->block_reason));
            } else {
                out->path                = A2H_PATH_NONE;
                out->suppress_stock_pool = false;
                a2h_strlcpy(out->block_reason, "NO_AUTHORIZED_STREAM", sizeof(out->block_reason));
            }
            return;
        }
        /* bg_enabled == true */
        if (out->auth_uid_count == 0u) {
            out->path                = A2H_PATH_PAUSE_GATE;
            out->suppress_stock_pool = false;
            a2h_strlcpy(out->block_reason, "NO_AUTHORIZED_STREAM", sizeof(out->block_reason));
        } else if (out->total_media_uids == 1u && out->auth_uid_count == 1u) {
            out->path                = A2H_PATH_SPEAKER_FAST;
            out->suppress_stock_pool = false;
            a2h_strlcpy(out->block_reason, "SINGLE_SOURCE_FAST_PATH", sizeof(out->block_reason));
        } else {
            out->path                = A2H_PATH_ISOLATED_DSP;
            out->suppress_stock_pool = true;
            out->target_delay_ms     = 0;
            a2h_strlcpy(out->block_reason, "SPEAKER_CONCURRENT_ISOLATED", sizeof(out->block_reason));
        }
        return;
    }

    if (a2h_strcmp(route, "bluetooth_a2dp") == 0 || a2h_strcmp(route, "bluetooth_ble") == 0) {
        /* Suppress stock HAL RW .bss pool on ALL Bluetooth states (active, pause gate, AND idle!):
         * Stock MTK isA2HAllowed() returns 2 (truthy!) when primary playback handler count == 0
         * (e.g. cold play or resume after AudioFlinger's ~2-3s standby), which otherwise causes
         * stock HAL to latch Haptics Source=A2H and lock out a2h_dsp with BUSY_UNKNOWN_OWNER! */
        out->suppress_stock_pool = true;
        if (!cfg->routes.bt_enabled) {
            out->path = A2H_PATH_NONE;
            a2h_strlcpy(out->block_reason, "BLUETOOTH_ROUTE_DISABLED", sizeof(out->block_reason));
            return;
        }
        if (out->total_media_uids == 0u) {
            out->path = A2H_PATH_NONE;
            a2h_strlcpy(out->block_reason, "BLUETOOTH_IDLE", sizeof(out->block_reason));
            return;
        }
        if (!cfg->routes.bg_enabled && out->total_media_uids >= 2u) {
            out->path = A2H_PATH_PAUSE_GATE;
            a2h_strlcpy(out->block_reason, "MULTI_SOURCE_BG_OFF", sizeof(out->block_reason));
            return;
        }
        if (out->auth_uid_count == 0u) {
            out->path = A2H_PATH_PAUSE_GATE;
            a2h_strlcpy(out->block_reason, "NO_AUTHORIZED_STREAM", sizeof(out->block_reason));
            return;
        }
        const char *codec = pb->bt_codec[0]
                          ? pb->bt_codec
                          : (a2h_strcmp(route, "bluetooth_ble") == 0 ? "LC3" : "");
        out->path            = A2H_PATH_ISOLATED_DSP;
        out->target_delay_ms = a2h_policy_compute_bt_delay(cfg, codec, pb->bt_device);
        a2h_strlcpy(out->block_reason, "BLUETOOTH_DSP_ACTIVE", sizeof(out->block_reason));
        return;
    }

    if (a2h_strcmp(route, "usb") == 0) {
        /* Suppress stock HAL RW .bss pool on ALL USB states (active, pause gate, AND idle!):
         * USB audio runs on USB HAL / Card 1, leaving primary HAL playback handler count == 0,
         * where stock MTK isA2HAllowed() returns 2 (truthy!) and would latch Haptics Source=A2H. */
        out->suppress_stock_pool = true;
        if (!cfg->routes.usb_enabled) {
            out->path = A2H_PATH_NONE;
            a2h_strlcpy(out->block_reason, "USB_ROUTE_DISABLED", sizeof(out->block_reason));
            return;
        }
        if (out->total_media_uids == 0u) {
            out->path = A2H_PATH_NONE;
            a2h_strlcpy(out->block_reason, "USB_IDLE", sizeof(out->block_reason));
            return;
        }
        if (!cfg->routes.bg_enabled && out->total_media_uids >= 2u) {
            out->path = A2H_PATH_PAUSE_GATE;
            a2h_strlcpy(out->block_reason, "MULTI_SOURCE_BG_OFF", sizeof(out->block_reason));
            return;
        }
        if (out->auth_uid_count == 0u) {
            out->path = A2H_PATH_PAUSE_GATE;
            a2h_strlcpy(out->block_reason, "NO_AUTHORIZED_STREAM", sizeof(out->block_reason));
            return;
        }
        /* G3: Honor preserve_hires_direct when hardware USB BitPerfect/DIRECT is active */
        if (cfg->routes.usb_preserve_hires_direct && pb->usb_hires_direct) {
            out->path = A2H_PATH_PAUSE_GATE;
            a2h_strlcpy(out->block_reason, "USB_HIRES_DIRECT_PRESERVED", sizeof(out->block_reason));
            return;
        }
        out->path            = A2H_PATH_ISOLATED_DSP;
        out->target_delay_ms = a2h_policy_compute_usb_delay(cfg, pb->usb_device);
        a2h_strlcpy(out->block_reason, "USB_DSP_ACTIVE", sizeof(out->block_reason));
        return;
    }

    /* wired / unknown */
    out->path = A2H_PATH_UNSUPPORTED;
    a2h_strlcpy(out->block_reason, "ROUTE_UNSUPPORTED_ANALOG_OR_UNKNOWN", sizeof(out->block_reason));
}

void a2h_policy_solo_promo_reset(a2h_solo_promo_t *p) {
    if (!p) return;
    a2h_memset(p, 0, sizeof(*p));
}

bool a2h_policy_can_unsuppress_stock_pool(bool want_suppress,
                                          bool currently_suppressed,
                                          bool path2_release_pending) {
    return !want_suppress && currently_suppressed && !path2_release_pending;
}

int64_t a2h_policy_apply_solo_speaker_promo(a2h_solo_promo_t *p,
                                            const a2h_config_t *cfg,
                                            const char *effective_route,
                                            bool alsa_available,
                                            bool dsp_available,
                                            const char *haptics_source,
                                            bool path2_release_busy,
                                            int64_t now_mono_ms,
                                            a2h_policy_decision_t *dec) {
    if (!p || !dec) return 0;

    /* Hard resets: off, speaker disabled, call/setting/unsupported red lines, non-speaker route, or idle */
    if (!cfg || cfg->mode == A2H_MODE_OFF || !cfg->routes.speaker_enabled ||
        dec->call_blocked ||
        dec->path == A2H_PATH_BLOCKED_CALL ||
        dec->path == A2H_PATH_BLOCKED_SETTING ||
        dec->path == A2H_PATH_UNSUPPORTED ||
        dec->path == A2H_PATH_NONE ||
        !effective_route || a2h_strcmp(effective_route, "speaker") != 0 ||
        dec->total_media_uids == 0u ||
        dec->auth_uid_count == 0u) {
        a2h_policy_solo_promo_reset(p);
        return 0;
    }

    /* Pause Gate (e.g. BG=OFF with 2+ streams): MUST ALWAYS yield immediately!
     * Cancel any in-flight grace timer; keep sticky promoted_uid only if still in authorized_uids
     * so returning to the same solo unregistered game resumes warm Path 2 without flapping,
     * while switching to another UID (e.g. Kugou) resets promotion back to Path 1. */
    if (dec->path == A2H_PATH_PAUSE_GATE) {
        p->pending_uid      = 0;
        p->pending_since_ms = 0;
        p->saw_off          = false;
        if (p->promoted &&
            !uid_array_contains(dec->authorized_uids, dec->auth_uid_count, p->promoted_uid)) {
            p->promoted     = false;
            p->promoted_uid = 0;
        }
        return 0;
    }

    /* Already on Path 2 (e.g. BG=ON concurrent 2+ sources): cancel pending grace */
    if (dec->path == A2H_PATH_ISOLATED_DSP) {
        p->pending_uid      = 0;
        p->pending_since_ms = 0;
        p->saw_off          = false;
        if (p->promoted &&
            !uid_array_contains(dec->authorized_uids, dec->auth_uid_count, p->promoted_uid)) {
            p->promoted     = false;
            p->promoted_uid = 0;
        }
        return 0;
    }

    /* Only consider solo authorized speaker stream routed to Path 1 fast-path */
    if (dec->path != A2H_PATH_SPEAKER_FAST ||
        dec->total_media_uids != 1u ||
        dec->auth_uid_count != 1u) {
        a2h_policy_solo_promo_reset(p);
        return 0;
    }

    int32_t solo_uid = dec->authorized_uids[0];

    if (!dsp_available) {
        a2h_policy_solo_promo_reset(p);
        return 0;
    }

    /* Sticky promotion: keep the same solo speaker UID on Path 2 (zero Path 1 <-> Path 2 flap) */
    if (p->promoted && p->promoted_uid == solo_uid) {
        p->pending_uid      = 0;
        p->pending_since_ms = 0;
        p->saw_off          = false;
        dec->path                = A2H_PATH_ISOLATED_DSP;
        dec->suppress_stock_pool = true;
        dec->target_delay_ms     = 0;
        a2h_strlcpy(dec->block_reason, "SPEAKER_PATH2_FALLBACK_STOCK_IDLE", sizeof(dec->block_reason));
        return 0;
    }

    /* Authorized solo UID changed -> clear stale promotion so new stream gets a fair Path 1 shot */
    if (p->promoted && p->promoted_uid != solo_uid) {
        p->promoted     = false;
        p->promoted_uid = 0;
    }

    /* Wait until any previous Path 2 lease/capture finishes async teardown before evaluating stock Path 1 */
    if (!alsa_available || path2_release_busy) {
        p->pending_uid      = 0;
        p->pending_since_ms = 0;
        p->saw_off          = false;
        return 0;
    }

    bool src_is_off = (haptics_source != NULL && a2h_strcmp(haptics_source, "Off") == 0);
    bool src_is_a2h = (haptics_source != NULL && a2h_strcmp(haptics_source, "A2H") == 0);
    bool src_is_pcm = (haptics_source != NULL && a2h_strcmp(haptics_source, "PCM") == 0);

    /* Never preempt foreign PCM haptic owner (e.g. RichTap, Non-Adoption red line) */
    if (src_is_pcm) {
        p->pending_uid      = 0;
        p->pending_since_ms = 0;
        p->saw_off          = false;
        return 0;
    }

    if (src_is_a2h) {
        /* If stock HAL transitioned Off -> A2H during grace, cancel immediately (Path 1 works!). */
        if (p->pending_uid == solo_uid && p->saw_off) {
            p->pending_uid          = 0;
            p->pending_since_ms     = 0;
            p->saw_off              = false;
            p->last_verified_p1_uid = solo_uid;
            return 0;
        }
        /* Direct back-to-back UID switch while previous UID's A2H hasn't dropped to Off yet:
         * arm a single 450 ms verify check so switching Kugou -> DeadCells never gets stuck silent. */
        if (p->last_verified_p1_uid != 0 && p->last_verified_p1_uid != solo_uid) {
            if (p->pending_uid != solo_uid || p->pending_since_ms == 0) {
                p->pending_uid      = solo_uid;
                p->pending_since_ms = (now_mono_ms > 0) ? now_mono_ms : 1LL;
                p->saw_off          = false;
                return A2H_SOLO_PROMO_GRACE_MS;
            }
            int64_t elapsed = (now_mono_ms >= p->pending_since_ms)
                            ? (now_mono_ms - p->pending_since_ms) : 0LL;
            if (elapsed < A2H_SOLO_PROMO_GRACE_MS) {
                return A2H_SOLO_PROMO_GRACE_MS - elapsed;
            }
        }
        p->pending_uid          = 0;
        p->pending_since_ms     = 0;
        p->saw_off              = false;
        p->last_verified_p1_uid = solo_uid;
        return 0;
    }

    if (!src_is_off) {
        /* Unknown ALSA source string -> fail safe without promoting */
        p->pending_uid      = 0;
        p->pending_since_ms = 0;
        p->saw_off          = false;
        return 0;
    }

    /* haptics_source == "Off" while solo authorized speaker stream is playing */
    if (p->pending_uid != solo_uid || p->pending_since_ms == 0) {
        p->pending_uid      = solo_uid;
        p->pending_since_ms = (now_mono_ms > 0) ? now_mono_ms : 1LL;
        p->saw_off          = true;
        return A2H_SOLO_PROMO_GRACE_MS;
    }
    p->saw_off = true;

    int64_t elapsed = (now_mono_ms >= p->pending_since_ms)
                    ? (now_mono_ms - p->pending_since_ms) : 0LL;
    if (elapsed < A2H_SOLO_PROMO_GRACE_MS) {
        return A2H_SOLO_PROMO_GRACE_MS - elapsed;
    }

    /* 450 ms grace expired and stock MTK HAL is still "Off" -> auto-promote to Path 2 TDM! */
    p->pending_uid           = 0;
    p->pending_since_ms      = 0;
    p->saw_off               = false;
    p->promoted              = true;
    p->promoted_uid          = solo_uid;
    p->last_verified_p1_uid  = 0;
    dec->path                = A2H_PATH_ISOLATED_DSP;
    dec->suppress_stock_pool = true;
    dec->target_delay_ms     = 0;
    a2h_strlcpy(dec->block_reason, "SPEAKER_PATH2_FALLBACK_STOCK_IDLE", sizeof(dec->block_reason));
    return 0;
}

bool a2h_policy_stock_sink_is_active(const a2h_config_t *cfg,
                                     a2h_active_path_t active_path,
                                     uint32_t auth_uid_count,
                                     const char *effective_route,
                                     bool playing,
                                     bool stock_pool_suppressed,
                                     const char *haptics_source) {
    if (!cfg || cfg->mode == A2H_MODE_OFF || !cfg->routes.speaker_enabled) return false;
    if (active_path != A2H_PATH_SPEAKER_FAST || auth_uid_count == 0u) return false;
    if (stock_pool_suppressed || !playing) return false;
    if (!effective_route || a2h_strcmp(effective_route, "speaker") != 0) return false;
    if (!haptics_source || a2h_strcmp(haptics_source, "A2H") != 0) return false;
    return true;
}
