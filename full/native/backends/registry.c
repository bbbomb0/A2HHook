/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/backend.h"

const a2h_route_backend_t *a2h_backend_get(a2h_route_id_t id) {
    switch (id) {
        case A2H_ROUTE_SPEAKER:    return a2h_backend_speaker();
        case A2H_ROUTE_BACKGROUND: return a2h_backend_background();
        case A2H_ROUTE_BLUETOOTH:  return a2h_backend_bluetooth();
        case A2H_ROUTE_USB:        return a2h_backend_usb();
        default:                   return NULL;
    }
}

a2h_cap_state_t a2h_backend_probe_route(a2h_route_id_t id, const a2h_hal_ctx_t *hal,
                                        a2h_route_probe_t *out, const char **out_impl_name) {
    if (id == A2H_ROUTE_SPEAKER) {
        if (out_impl_name) *out_impl_name = "mtk_stock_a2h_tier0";
        return a2h_speaker_probe_readonly(hal, out);
    }
    const a2h_route_backend_t *be = a2h_backend_get(id);
    if (!be) {
        if (out_impl_name) *out_impl_name = "unknown";
        return A2H_CAP_UNSUPPORTED;
    }
    if (out_impl_name) *out_impl_name = be->impl_name;
    return be->probe(hal, out);
}
