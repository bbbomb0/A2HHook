#include "a2h/backend.h"
#include "a2h/util.h"

static a2h_cap_state_t usb_probe(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    (void)hal;
    a2h_memset(out, 0, sizeof(*out));
    out->cap        = A2H_CAP_PLANNED;
    out->latency_ms = 25;
    a2h_strlcpy(out->code, "PHASE_4_PLANNED", sizeof(out->code));
    a2h_strlcpy(out->detail,
                "I2SOUT4 unclocked on USB DAC; bit-perfect side-chain tap planned",
                sizeof(out->detail));
    return out->cap;
}

static int usb_noop(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg, a2h_route_result_t *out) {
    (void)cfg;
    a2h_route_probe_t pr;
    usb_probe(hal, &pr);
    a2h_memset(out, 0, sizeof(*out));
    out->rc         = A2H_RC_OK;
    out->cap        = pr.cap;
    out->latency_ms = pr.latency_ms;
    a2h_strlcpy(out->code, pr.code, sizeof(out->code));
    a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
    return A2H_RC_OK;
}

static int usb_rollback(const a2h_hal_ctx_t *hal, a2h_route_result_t *out) {
    return usb_noop(hal, NULL, out);
}

static const a2h_route_backend_t g_usb_backend = {
    .id        = A2H_ROUTE_USB,
    .key       = "usb",
    .impl_name = "sidechain_dsp_pwle",
    .probe     = usb_probe,
    .apply     = usb_noop,
    .verify    = usb_noop,
    .rollback  = usb_rollback
};

const a2h_route_backend_t *a2h_backend_usb(void) {
    return &g_usb_backend;
}
