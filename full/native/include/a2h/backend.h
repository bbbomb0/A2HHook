/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_BACKEND_H
#define A2H_BACKEND_H

#include "a2h/config.h"
#include "a2h/hal_ctx.h"
#include "a2h/policy.h"

typedef enum {
    A2H_ROUTE_SPEAKER    = 0,  /* Path 1: Tier-0 Stock HAL fast-path (~12 ms) */
    A2H_ROUTE_BACKGROUND = 1,  /* Path 2: Pre-mix per-UID AudioPolicy -> a2h_dsp -> TDM Slot 2-3 */
    A2H_ROUTE_BLUETOOTH  = 2,  /* Path 2: Pre-mix per-UID + BT codec delay comp -> a2h_dsp -> TDM Slot 2-3 */
    A2H_ROUTE_USB        = 3,  /* Path 2: Pre-mix per-UID + USB Hi-Res direct -> a2h_dsp -> TDM Slot 2-3 */
    A2H_ROUTE_COUNT      = 4
} a2h_route_id_t;

typedef enum {
    A2H_CAP_SUPPORTED   = 0,  /* Verified structurally & hardware-ready on this device */
    A2H_CAP_ACTIVE      = 1,  /* Currently applied & live-verified */
    A2H_CAP_PLANNED     = 2,  /* Reserved (not used by any shipped v3 backend) */
    A2H_CAP_UNAVAILABLE = 3,  /* Hardware/OS prerequisite absent (e.g. a2h prop != 2 or DSP Bypass On) */
    A2H_CAP_UNSUPPORTED = 4   /* Expected target found, but OTA drifted invariants (fail-closed) */
} a2h_cap_state_t;

static inline const char *a2h_cap_state_json_str(a2h_cap_state_t c) {
    switch (c) {
        case A2H_CAP_SUPPORTED:
        case A2H_CAP_ACTIVE:      return "supported";
        case A2H_CAP_PLANNED:     return "planned";
        case A2H_CAP_UNAVAILABLE: return "unavailable";
        case A2H_CAP_UNSUPPORTED: return "unsupported";
    }
    return "unsupported";
}

typedef struct {
    a2h_cap_state_t cap;
    int32_t         latency_ms;
    char            code[64];
    char            detail[192];
} a2h_route_probe_t;

typedef struct {
    int             rc;
    a2h_cap_state_t cap;
    bool            active;
    bool            verified;
    bool            rollback_armed;
    bool            rollback_verified_disk;
    uint8_t         effective_pool_mode;
    int32_t         latency_ms;
    char            code[64];
    char            detail[192];
} a2h_route_result_t;

/* Shared live Path 2 DSP supervisor snapshot consumed by background/bt/usb backends */
typedef struct {
    bool              dsp_binary_present;
    bool              dsp_connected;
    bool              lease_held;
    bool              busy_foreign;
    bool              cs35l43_isolation_ok;
    bool              fallback_active;
    char              fallback_reason[128];
    char              active_sink[32];
    char              pcm_state[16];
    uint64_t          hw_ptr;
    uint64_t          appl_ptr;
    int32_t           delay_comp_ms;
    a2h_active_path_t active_path;
    char              active_route[32];
    char              bt_codec[32];
    char              bt_device[64];
    char              usb_device[64];
} a2h_dsp_backend_view_t;

typedef struct a2h_route_backend {
    a2h_route_id_t id;
    const char *key;           /* "speaker" | "background" | "bluetooth" | "usb" */
    const char *impl_name;     /* "mtk_stock_a2h_tier0" | "premix_tdm_slot23_dsp" */
    a2h_cap_state_t (*probe)(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out);
    int (*apply)(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out);
    int (*verify)(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out);
    int (*rollback)(const a2h_hal_ctx_t *hal, a2h_route_result_t *out);
} a2h_route_backend_t;

const a2h_route_backend_t *a2h_backend_get(a2h_route_id_t id);
const a2h_route_backend_t *a2h_backend_speaker(void);
const a2h_route_backend_t *a2h_backend_background(void);
const a2h_route_backend_t *a2h_backend_bluetooth(void);
const a2h_route_backend_t *a2h_backend_usb(void);

/* Read-only route probe dispatch (avoids linking ptrace/patch mutators into thin CLI) */
a2h_cap_state_t a2h_speaker_probe_readonly(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out);
a2h_cap_state_t a2h_backend_probe_route(a2h_route_id_t id, const a2h_hal_ctx_t *hal,
                                        a2h_route_probe_t *out, const char **out_impl_name);

/* Shared DSP supervisor view update + wait-free speaker pool suppression for Path 2 */
void a2h_dsp_backend_set_view(const a2h_dsp_backend_view_t *view);
const a2h_dsp_backend_view_t *a2h_dsp_backend_get_view(void);
a2h_cap_state_t a2h_dsp_probe_common(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out,
                                     int32_t default_latency_ms, const char *route_label);

#ifndef A2H_FREESTANDING
int a2h_speaker_set_pool_suppressed(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg,
                                    bool suppress, uint8_t *out_eff_mode);
#endif

#endif /* A2H_BACKEND_H */
