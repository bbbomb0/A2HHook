#include "a2h/backend.h"
#include "a2h/util.h"

static a2h_cap_state_t bg_probe(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    out->cap        = A2H_CAP_PLANNED;
    out->latency_ms = 12;
    if (hal && hal->tier1.valid) {
        a2h_strlcpy(out->code, "PHASE_2_READY_PROBED", sizeof(out->code));
        a2h_strlcpy(out->detail,
                    "Tier-1 dynamic offsets resolved; Phase 2 multi-source policy planned",
                    sizeof(out->detail));
    } else {
        a2h_strlcpy(out->code, "PHASE_2_PLANNED", sizeof(out->code));
        a2h_strlcpy(out->detail,
                    "Phase 2 multi-source speaker background policy planned",
                    sizeof(out->detail));
    }
    return out->cap;
}

static int bg_noop(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out) {
    (void)cfg;
    a2h_route_probe_t pr;
    bg_probe(hal, &pr);
    a2h_memset(out, 0, sizeof(*out));
    out->rc         = A2H_RC_OK;
    out->cap        = pr.cap;
    out->latency_ms = pr.latency_ms;
    a2h_strlcpy(out->code, pr.code, sizeof(out->code));
    a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
    return A2H_RC_OK;
}

static int bg_rollback(const a2h_hal_ctx_t *hal, a2h_route_result_t *out) {
    return bg_noop(hal, NULL, out);
}

static const a2h_route_backend_t g_bg_backend = {
    .id        = A2H_ROUTE_BACKGROUND,
    .key       = "background",
    .impl_name = "tier1_policy_modifier",
    .probe     = bg_probe,
    .apply     = bg_noop,
    .verify    = bg_noop,
    .rollback  = bg_rollback
};

const a2h_route_backend_t *a2h_backend_background(void) {
    return &g_bg_backend;
}
