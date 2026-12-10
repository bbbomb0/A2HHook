/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/backend.h"
#include "a2h/util.h"

#include <stdio.h>

static a2h_cap_state_t usb_probe(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    return a2h_dsp_probe_common(hal, out, 20, "USB audio haptics");
}

static int usb_eval_state(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    a2h_route_probe_t pr;
    a2h_cap_state_t cap = usb_probe(hal, &pr);
    out->cap = cap;

    const a2h_dsp_backend_view_t *v = a2h_dsp_backend_get_view();
    int32_t delay_ms = cfg ? a2h_policy_compute_usb_delay(cfg, v->usb_device) : 20;
    out->latency_ms = delay_ms;

    if (cap != A2H_CAP_SUPPORTED) {
        out->rc = A2H_RC_UNAVAILABLE;
        a2h_strlcpy(out->code, pr.code, sizeof(out->code));
        a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
        return A2H_RC_OK;
    }
    if (!cfg || cfg->mode == A2H_MODE_OFF || !cfg->routes.usb_enabled) {
        out->rc = A2H_RC_OK;
        a2h_strlcpy(out->code, "IDLE", sizeof(out->code));
        a2h_strlcpy(out->detail, "USB audio music haptics disabled", sizeof(out->detail));
        return A2H_RC_OK;
    }

    bool on_usb = (a2h_strcmp(v->active_route, "usb") == 0);
    if (on_usb && v->active_path == A2H_PATH_ISOLATED_DSP) {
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
            snprintf(out->detail, sizeof(out->detail), "USB fallback (%s, delay=%d ms): %s",
                     v->active_sink[0] ? v->active_sink : "fallback",
                     delay_ms,
                     v->fallback_reason[0] ? v->fallback_reason : "primary TDM unavailable");
        } else if (out->verified) {
            a2h_strlcpy(out->code, "OK", sizeof(out->code));
            snprintf(out->detail, sizeof(out->detail), "USB active via TDM Slot 2-3 (delay=%d ms, hires_guard=%s)",
                     delay_ms, cfg->routes.usb_preserve_hires_direct ? "on" : "off");
        } else {
            a2h_strlcpy(out->code, "ARMING", sizeof(out->code));
            snprintf(out->detail, sizeof(out->detail), "USB arming TDM Slot 2-3 (delay=%d ms)", delay_ms);
        }
        return A2H_RC_OK;
    }

    if (on_usb && v->active_path == A2H_PATH_PAUSE_GATE) {
        out->rc = A2H_RC_OK;
        a2h_strlcpy(out->code, "PAUSED", sizeof(out->code));
        a2h_strlcpy(out->detail, "USB Pause Gate / Hi-Res direct guard active", sizeof(out->detail));
        return A2H_RC_OK;
    }

    out->rc = A2H_RC_OK;
    a2h_strlcpy(out->code, "IDLE", sizeof(out->code));
    snprintf(out->detail, sizeof(out->detail), "USB haptics ready (hires_guard=%s, offset=%d ms)",
             cfg->routes.usb_preserve_hires_direct ? "on" : "off", delay_ms);
    return A2H_RC_OK;
}

static int usb_rollback(const a2h_hal_ctx_t *hal, a2h_route_result_t *out) {
    (void)hal;
    a2h_memset(out, 0, sizeof(*out));
    out->rc = A2H_RC_OK;
    out->cap = A2H_CAP_SUPPORTED;
    out->latency_ms = 20;
    a2h_strlcpy(out->code, "ROLLED_BACK", sizeof(out->code));
    a2h_strlcpy(out->detail, "USB DSP lease released", sizeof(out->detail));
    return A2H_RC_OK;
}

static const a2h_route_backend_t g_usb_backend = {
    .id        = A2H_ROUTE_USB,
    .key       = "usb",
    .impl_name = "premix_tdm_slot23_dsp",
    .probe     = usb_probe,
    .apply     = usb_eval_state,
    .verify    = usb_eval_state,
    .rollback  = usb_rollback
};

const a2h_route_backend_t *a2h_backend_usb(void) {
    return &g_usb_backend;
}
