/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/backend.h"
#include "a2h/util.h"

#include <stdio.h>
#include <unistd.h>

static a2h_dsp_backend_view_t g_dsp_view;

void a2h_dsp_backend_set_view(const a2h_dsp_backend_view_t *view) {
    if (view) {
        g_dsp_view = *view;
    } else {
        a2h_memset(&g_dsp_view, 0, sizeof(g_dsp_view));
    }
}

const a2h_dsp_backend_view_t *a2h_dsp_backend_get_view(void) {
    return &g_dsp_view;
}

static bool dsp_binary_available(const a2h_hal_ctx_t *hal) {
    if (g_dsp_view.dsp_binary_present) return true;
    const char *mdir = (hal && hal->module_dir[0]) ? hal->module_dir : A2H_DEFAULT_MODULE_DIR;
    char path[320];
    snprintf(path, sizeof(path), "%s/bin/a2h_dsp", mdir);
    return access(path, X_OK) == 0;
}

a2h_cap_state_t a2h_dsp_probe_common(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out,
                                     int32_t default_latency_ms, const char *route_label) {
    a2h_memset(out, 0, sizeof(*out));
    out->latency_ms = default_latency_ms;

    if (!hal) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "NO_HAL_CTX", sizeof(out->code));
        a2h_strlcpy(out->detail, "Audio HAL / ALSA telemetry unavailable", sizeof(out->detail));
        return out->cap;
    }
    if (!hal->alsa.available || !hal->alsa.haptics_source_has_a2h) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "ALSA_A2H_ABSENT", sizeof(out->code));
        a2h_strlcpy(out->detail, "CS40L26A ALSA 'Haptics Source' A2H control absent", sizeof(out->detail));
        return out->cap;
    }
    if (hal->alsa.dsp_bypass) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "DSP_BYPASS_ON", sizeof(out->code));
        a2h_strlcpy(out->detail, "CS40L26A DSP Bypass is On (blocks A2H hardware path)", sizeof(out->detail));
        return out->cap;
    }
    if (!dsp_binary_available(hal)) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "DSP_BIN_MISSING", sizeof(out->code));
        a2h_strlcpy(out->detail, "a2h_dsp helper binary not found in module bin/", sizeof(out->detail));
        return out->cap;
    }
    out->cap = A2H_CAP_SUPPORTED;
    a2h_strlcpy(out->code, "READY", sizeof(out->code));
    snprintf(out->detail, sizeof(out->detail),
             "%s ready: Pre-mix per-UID AudioPolicy -> a2h_dsp -> TDM Slot 2-3",
             route_label ? route_label : "Path 2 DSP");
    return out->cap;
}

static a2h_cap_state_t bg_probe(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    a2h_cap_state_t cap = a2h_dsp_probe_common(hal, out, 28, "Background concurrent isolation");
    if (cap == A2H_CAP_SUPPORTED && hal && hal->tier1.valid) {
        snprintf(out->detail, sizeof(out->detail),
                 "Path 2 isolated TDM Slot 2-3 DSP + Tier-1 verified (0x%x..0x%x)",
                 hal->tier1.a2h_support, hal->tier1.app_map_size);
    }
    return cap;
}

static int bg_eval_state(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    a2h_route_probe_t pr;
    a2h_cap_state_t cap = bg_probe(hal, &pr);
    out->cap = cap;
    out->latency_ms = 28;

    if (cap != A2H_CAP_SUPPORTED) {
        out->rc = A2H_RC_UNAVAILABLE;
        a2h_strlcpy(out->code, pr.code, sizeof(out->code));
        a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
        return A2H_RC_OK;
    }
    if (!cfg || cfg->mode == A2H_MODE_OFF || !cfg->routes.bg_enabled) {
        out->rc = A2H_RC_OK;
        out->active = false;
        out->verified = false;
        a2h_strlcpy(out->code, "IDLE", sizeof(out->code));
        a2h_strlcpy(out->detail, "Background concurrent isolation disabled (Pause Gate on 2+ sources)", sizeof(out->detail));
        return A2H_RC_OK;
    }

    const a2h_dsp_backend_view_t *v = &g_dsp_view;
    bool on_speaker = (v->active_route[0] == '\0' ||
                       a2h_strcmp(v->active_route, "speaker") == 0 ||
                       a2h_strcmp(v->active_route, "idle") == 0);
    if (on_speaker && v->active_path == A2H_PATH_ISOLATED_DSP) {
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
            snprintf(out->detail, sizeof(out->detail), "Fallback sink active (%s): %s",
                     v->active_sink[0] ? v->active_sink : "fallback",
                     v->fallback_reason[0] ? v->fallback_reason : "primary TDM unavailable");
        } else if (out->verified) {
            a2h_strlcpy(out->code, "OK", sizeof(out->code));
            a2h_strlcpy(out->detail, "Path 2 pre-mix per-UID TDM Slot 2-3 active & verified", sizeof(out->detail));
        } else {
            a2h_strlcpy(out->code, "ARMING", sizeof(out->code));
            a2h_strlcpy(out->detail, "Path 2 pre-mix capture arming TDM Slot 2-3 sink", sizeof(out->detail));
        }
        return A2H_RC_OK;
    }

    out->rc = A2H_RC_OK;
    out->active = false;
    out->verified = false;
    a2h_strlcpy(out->code, "STANDBY", sizeof(out->code));
    a2h_strlcpy(out->detail, "Armed standby: single speaker source uses Path 1 fast-path (~12 ms)", sizeof(out->detail));
    return A2H_RC_OK;
}

static int bg_rollback(const a2h_hal_ctx_t *hal, a2h_route_result_t *out) {
    (void)hal;
    a2h_memset(out, 0, sizeof(*out));
    out->rc = A2H_RC_OK;
    out->cap = A2H_CAP_SUPPORTED;
    out->latency_ms = 28;
    a2h_strlcpy(out->code, "ROLLED_BACK", sizeof(out->code));
    a2h_strlcpy(out->detail, "Path 2 background DSP lease released", sizeof(out->detail));
    return A2H_RC_OK;
}

static const a2h_route_backend_t g_bg_backend = {
    .id        = A2H_ROUTE_BACKGROUND,
    .key       = "background",
    .impl_name = "premix_tdm_slot23_dsp",
    .probe     = bg_probe,
    .apply     = bg_eval_state,
    .verify    = bg_eval_state,
    .rollback  = bg_rollback
};

const a2h_route_backend_t *a2h_backend_background(void) {
    return &g_bg_backend;
}
