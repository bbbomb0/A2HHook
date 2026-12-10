/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_SINKS_H
#define A2H_SINKS_H

#include "alsa_lease.h"

#ifndef A2H_FREESTANDING

#ifdef __cplusplus
extern "C" {
#endif

extern const a2h_sink_ops_t a2h_sink_tdm_a2h_ops;
extern const a2h_sink_ops_t a2h_sink_tdm_pcm_ops;
extern const a2h_sink_ops_t a2h_sink_owt_ff_ops;
extern const a2h_sink_ops_t a2h_sink_android_pwle_ops;

/* Access underlying lease telemetry (returns false for non-TDM sinks) */
bool a2h_tdm_sink_get_l3(a2h_sink_t *s, a2h_dsp_l3_telemetry_t *out_l3);
int  a2h_tdm_sink_get_ctl_fd(a2h_sink_t *s);
int  a2h_tdm_sink_get_vibe_fd(a2h_sink_t *s);
int  a2h_tdm_sink_heartbeat(a2h_sink_t *s);
int  a2h_tdm_sink_check_events(a2h_sink_t *s);
const char *a2h_sink_get_endpoint(a2h_sink_t *s);
void a2h_sink_flush_delay(a2h_sink_t *s);
const char *a2h_owt_sink_get_endpoint(a2h_sink_t *raw);
void a2h_owt_sink_flush_delay(a2h_sink_t *raw);

#ifdef __cplusplus
}
#endif

#endif /* !A2H_FREESTANDING */
#endif /* A2H_SINKS_H */
