/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_POLICY_H
#define A2H_POLICY_H

#include "a2h/config.h"
#include "a2h/types.h"

/* Hybrid 2-Path Policy Arbiter (CONTRACT_V3_FULL §3.4) */

typedef enum {
    A2H_PATH_NONE            = 0,  /* Mode off or route disabled */
    A2H_PATH_SPEAKER_FAST    = 1,  /* Path 1: Tier-0 stock HAL (~12 ms, zero DSP) */
    A2H_PATH_ISOLATED_DSP    = 2,  /* Path 2: Pre-mix per-UID AudioPolicy -> a2h_dsp -> TDM Slot 2-3 */
    A2H_PATH_PAUSE_GATE      = 3,  /* Lightweight pause gate (2+ sources when bg=off, or 0 auth sources) */
    A2H_PATH_BLOCKED_CALL    = 4,  /* Hard block: audio_mode != 0 or SCO/earpiece/voice (PERMANENT RED LINE) */
    A2H_PATH_BLOCKED_SETTING = 5,  /* System haptic_media_feedback == 0 */
    A2H_PATH_UNSUPPORTED     = 6   /* Wired analog / unknown route */
} a2h_active_path_t;

static inline const char *a2h_active_path_str(a2h_active_path_t p) {
    switch (p) {
        case A2H_PATH_SPEAKER_FAST:    return "path1_speaker_fast";
        case A2H_PATH_ISOLATED_DSP:    return "path2_isolated_dsp";
        case A2H_PATH_PAUSE_GATE:      return "pause_gate";
        case A2H_PATH_BLOCKED_CALL:    return "blocked_call";
        case A2H_PATH_BLOCKED_SETTING: return "blocked_setting";
        case A2H_PATH_UNSUPPORTED:     return "unsupported";
        case A2H_PATH_NONE:
        default:                       return "none";
    }
}

typedef struct {
    int32_t uid;
    char    package[A2H_MAX_PKG_LEN + 1];
    int32_t piid;
    int32_t session;
    int32_t usage;
    int32_t flags;
    bool    active;
    bool    foreground;
    char    route[32];
    bool    authorized;
    bool    capture_allowed;
    int32_t gain_db_centi; /* gain in 0.01 dB units (0 = 0.0 dB) */
} a2h_stream_info_t;

typedef struct {
    bool              helper_connected;
    char              active_route[32];
    int32_t           audio_mode;
    bool              playing;
    int32_t           active_players;
    int32_t           foreground_uid;
    bool              vibrator_active;
    char              bt_codec[32];
    char              bt_device[64];
    char              usb_device[64];
    bool              usb_hires_direct;
    int64_t           observed_at_ms;
    bool              has_haptic_setting;
    bool              system_haptic_media_enabled;
    uint32_t          stream_count;
    a2h_stream_info_t streams[A2H_MAX_STREAMS];
} a2h_playback_state_t;

typedef struct {
    a2h_active_path_t path;
    char              block_reason[64];
    bool              call_blocked;
    bool              suppress_stock_pool;
    int32_t           target_delay_ms;
    uint32_t          total_media_uids;
    uint32_t          auth_uid_count;
    int32_t           authorized_uids[A2H_MAX_POLICY_UIDS];
    uint32_t          blocked_uid_count;
    int32_t           blocked_uids[A2H_MAX_POLICY_UIDS];
    uint32_t          mute_haptic_ignored_count;
} a2h_policy_decision_t;

/* Bounded grace window keeping active BT/USB Path 2 armed across brief seek device==null transients */
#define A2H_ROUTE_PENDING_GRACE_MS 750LL

/* Bounded grace window before auto-promoting an unserved solo speaker stream to Path 2 TDM DSP */
#define A2H_SOLO_PROMO_GRACE_MS    450LL

typedef struct {
    char    last_concrete_route[32];
    char    last_bt_codec[32];
    char    last_bt_device[64];
    char    last_usb_device[64];
    int64_t pending_since_ms;
} a2h_route_hysteresis_t;

typedef struct {
    int32_t pending_uid;          /* Solo authorized UID awaiting 450 ms Path 1 grace (0 if none) */
    int64_t pending_since_ms;     /* Monotonic ms when grace started (0 if none) */
    bool    saw_off;              /* True once haptics_source=="Off" was observed during pending grace */
    int32_t promoted_uid;         /* Currently sticky-promoted solo speaker UID (0 if none) */
    bool    promoted;             /* True while solo speaker UID is auto-promoted to Path 2 */
    int32_t last_verified_p1_uid; /* Last solo UID confirmed active on stock Path 1 ("A2H") */
} a2h_solo_promo_t;

/* Pure freestanding deterministic policy functions */
int32_t a2h_policy_compute_bt_delay(const a2h_config_t *cfg,
                                    const char *bt_codec,
                                    const char *bt_device);
int32_t a2h_policy_compute_usb_delay(const a2h_config_t *cfg,
                                     const char *usb_device);
bool    a2h_policy_is_pkg_whitelisted(const a2h_config_t *cfg, const char *pkg);
int64_t a2h_policy_apply_route_hysteresis(a2h_route_hysteresis_t *h,
                                          const a2h_playback_state_t *in_pb,
                                          bool path2_armed,
                                          int64_t now_mono_ms,
                                          a2h_playback_state_t *out_eval_pb,
                                          bool *out_keep_suppress);
void    a2h_policy_evaluate(const a2h_config_t *cfg,
                            const a2h_playback_state_t *pb,
                            a2h_policy_decision_t *out);
void    a2h_policy_solo_promo_reset(a2h_solo_promo_t *p);
bool    a2h_policy_can_unsuppress_stock_pool(bool want_suppress,
                                             bool currently_suppressed,
                                             bool path2_release_pending);
int64_t a2h_policy_apply_solo_speaker_promo(a2h_solo_promo_t *p,
                                            const a2h_config_t *cfg,
                                            const char *effective_route,
                                            bool alsa_available,
                                            bool dsp_available,
                                            const char *haptics_source,
                                            bool path2_release_busy,
                                            int64_t now_mono_ms,
                                            a2h_policy_decision_t *dec);
bool    a2h_policy_stock_sink_is_active(const a2h_config_t *cfg,
                                        a2h_active_path_t active_path,
                                        uint32_t auth_uid_count,
                                        const char *effective_route,
                                        bool playing,
                                        bool stock_pool_suppressed,
                                        const char *haptics_source);

#endif /* A2H_POLICY_H */
