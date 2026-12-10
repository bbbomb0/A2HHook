#ifndef A2H_BACKEND_H
#define A2H_BACKEND_H

#include "a2h/config.h"
#include "a2h/hal_ctx.h"

typedef enum {
    A2H_ROUTE_SPEAKER    = 0,  /* Phase 1: ACTIVE in Lite v2.0 (Tier-0 Stock HAL) */
    A2H_ROUTE_BACKGROUND = 1,  /* Phase 2: Capability-probed via Tier-1, planned */
    A2H_ROUTE_BLUETOOTH  = 2,  /* Phase 3: Side-chain DSP + latency sync, planned */
    A2H_ROUTE_USB        = 3,  /* Phase 4: Bit-perfect side-chain DSP, planned */
    A2H_ROUTE_COUNT      = 4
} a2h_route_id_t;

typedef enum {
    A2H_CAP_SUPPORTED   = 0,  /* Verified structurally & hardware-ready on this device */
    A2H_CAP_ACTIVE      = 1,  /* Currently applied & live-verified */
    A2H_CAP_PLANNED     = 2,  /* Architecture slot reserved; backend not shipped in v2.0 */
    A2H_CAP_UNAVAILABLE = 3,  /* Hardware/OS prerequisite absent (e.g. a2h prop != 2) */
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
    int32_t         latency_ms;
    char            code[64];
    char            detail[192];
} a2h_route_result_t;

typedef struct a2h_route_backend {
    a2h_route_id_t id;
    const char *key;           /* "speaker" | "background" | "bluetooth" | "usb" */
    const char *impl_name;     /* e.g. "mtk_stock_a2h_tier0" */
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

#endif /* A2H_BACKEND_H */
