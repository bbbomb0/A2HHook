/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/backend.h"
#include "a2h/util.h"

#include <stdio.h>

static a2h_cap_state_t bt_probe(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    return a2h_dsp_probe_common(hal, out, 160, "Bluetooth A2DP/BLE haptics");
}

static int bt_eval_state(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    a2h_route_probe_t pr;
    a2h_cap_state_t cap = bt_probe(hal, &pr);
    out->cap = cap;

    const a2h_dsp_backend_view_t *v = a2h_dsp_backend_get_view();
    int32_t delay_ms = cfg ? a2h_policy_compute_bt_delay(cfg, v->bt_codec, v->bt_device) : 160;
    out->latency_ms = delay_ms;

    if (cap != A2H_CAP_SUPPORTED) {
        out->rc = A2H_RC_UNAVAILABLE;
        a2h_strlcpy(out->code, pr.code, sizeof(out->code));
        a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
        return A2H_RC_OK;
    }
    if (!cfg || cfg->mode == A2H_MODE_OFF || !cfg->routes.bt_enabled) {
        out->rc = A2H_RC_OK;
        a2h_strlcpy(out->code, "IDLE", sizeof(out->code));
        a2h_strlcpy(out->detail, "Bluetooth music haptics disabled", sizeof(out->detail));
        return A2H_RC_OK;
    }

    if (a2h_strcmp(v->active_route, "bluetooth_sco") == 0) {
        out->rc = A2H_RC_OK;
        a2h_strlcpy(out->code, "CALL_OR_VOICE_PROTECTED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Bluetooth SCO call/voice hard-blocked", sizeof(out->detail));
        return A2H_RC_OK;
    }

    bool on_bt = (a2h_strcmp(v->active_route, "bluetooth_a2dp") == 0 ||
                  a2h_strcmp(v->active_route, "bluetooth_ble") == 0);
    if (on_bt && v->active_path == A2H_PATH_ISOLATED_DSP) {
        bool pcm_running = (a2h_strcmp(v->pcm_state, "RUNNING") == 0 && v->hw_ptr > 0);
        out->rc       = A2H_RC_OK;
        out->cap      = A2H_CAP_ACTIVE;
        out->active   = true;
        out->verified = (v->lease_held && pcm_running);
        if (v->busy_foreign) {
            out->active = false;
            out->verified = false;
            a2h_strlcpy(out->code, "BUSY_UNKNOWN_OWNER", sizeof(out->code));
            a2h_strlcpy(out->detail, "ALSA hardware owned by foreign process (fail-closed)", sizeof(out->detail));
        } else if (v->fallback_active) {
            a2h_strlcpy(out->code, "FALLBACK", sizeof(out->code));
            snprintf(out->detail, sizeof(out->detail), "BT fallback (%s, delay=%d ms): %s",
                     v->active_sink[0] ? v->active_sink : "fallback",
                     delay_ms,
                     v->fallback_reason[0] ? v->fallback_reason : "primary TDM unavailable");
        } else if (out->verified) {
            a2h_strlcpy(out->code, "OK", sizeof(out->code));
            snprintf(out->detail, sizeof(out->detail), "BT %s active via TDM Slot 2-3 (delay=%d ms)",
                     v->bt_codec[0] ? v->bt_codec : "A2DP", delay_ms);
        } else {
            a2h_strlcpy(out->code, "ARMING", sizeof(out->code));
            snprintf(out->detail, sizeof(out->detail), "BT %s arming TDM Slot 2-3 (delay=%d ms)",
                     v->bt_codec[0] ? v->bt_codec : "A2DP", delay_ms);
        }
        return A2H_RC_OK;
    }

    if (on_bt && v->active_path == A2H_PATH_PAUSE_GATE) {
        out->rc = A2H_RC_OK;
        a2h_strlcpy(out->code, "PAUSED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Bluetooth Pause Gate active (delay ring flushed)", sizeof(out->detail));
        return A2H_RC_OK;
    }

    out->rc = A2H_RC_OK;
    a2h_strlcpy(out->code, "IDLE", sizeof(out->code));
    snprintf(out->detail, sizeof(out->detail), "Bluetooth haptics ready (auto_comp=%s, offset=%d ms)",
             cfg->routes.bt_auto_codec_comp ? "on" : "off", delay_ms);
    return A2H_RC_OK;
}

static int bt_rollback(const a2h_hal_ctx_t *hal, a2h_route_result_t *out) {
    (void)hal;
    a2h_memset(out, 0, sizeof(*out));
    out->rc = A2H_RC_OK;
    out->cap = A2H_CAP_SUPPORTED;
    out->latency_ms = 160;
    a2h_strlcpy(out->code, "ROLLED_BACK", sizeof(out->code));
    a2h_strlcpy(out->detail, "Bluetooth DSP lease released", sizeof(out->detail));
    return A2H_RC_OK;
}

static const a2h_route_backend_t g_bt_backend = {
    .id        = A2H_ROUTE_BLUETOOTH,
    .key       = "bluetooth",
    .impl_name = "premix_tdm_slot23_dsp",
    .probe     = bt_probe,
    .apply     = bt_eval_state,
    .verify    = bt_eval_state,
    .rollback  = bt_rollback
};

const a2h_route_backend_t *a2h_backend_bluetooth(void) {
    return &g_bt_backend;
}
