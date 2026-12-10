#include "a2h/backend.h"
#include "a2h/util.h"

static a2h_cap_state_t bt_probe(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    (void)hal;
    a2h_memset(out, 0, sizeof(*out));
    out->cap        = A2H_CAP_PLANNED;
    out->latency_ms = 180;
    a2h_strlcpy(out->code, "PHASE_3_PLANNED", sizeof(out->code));
    a2h_strlcpy(out->detail,
                "I2SOUT4 unclocked on A2DP/BLE; side-chain DSP + latency sync planned",
                sizeof(out->detail));
    return out->cap;
}

static int bt_noop(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out) {
    (void)cfg;
    a2h_route_probe_t pr;
    bt_probe(hal, &pr);
    a2h_memset(out, 0, sizeof(*out));
    out->rc         = A2H_RC_OK;
    out->cap        = pr.cap;
    out->latency_ms = pr.latency_ms;
    a2h_strlcpy(out->code, pr.code, sizeof(out->code));
    a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
    return A2H_RC_OK;
}

static int bt_rollback(const a2h_hal_ctx_t *hal, a2h_route_result_t *out) {
    return bt_noop(hal, NULL, out);
}

static const a2h_route_backend_t g_bt_backend = {
    .id        = A2H_ROUTE_BLUETOOTH,
    .key       = "bluetooth",
    .impl_name = "sidechain_dsp_pwle",
    .probe     = bt_probe,
    .apply     = bt_noop,
    .verify    = bt_noop,
    .rollback  = bt_rollback
};

const a2h_route_backend_t *a2h_backend_bluetooth(void) {
    return &g_bt_backend;
}
