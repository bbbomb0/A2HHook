/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_SINK_H
#define A2H_SINK_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* =========================================================================
 * Honest Sink Identification & Policy Enums (CONTRACT_V3_FULL §3.6 & §5.4)
 * ========================================================================= */

typedef enum {
    A2H_SINK_NONE           = 0, /* "none" */
    A2H_SINK_TDM_A2H_SLOT23 = 1, /* "tdm_a2h_slot23" (Primary hardware CS40L26A A2H) */
    A2H_SINK_TDM_PCM_SLOT2  = 2, /* "fallback_asp_pcm" (Fallback 1: ASP PCM Slot 2 synth) */
    A2H_SINK_INPUT_FF_OWT   = 3, /* "fallback_owt_pwle" (Fallback 2: /dev/input/event3 FF/OWT) */
    A2H_SINK_ANDROID_PWLE   = 4  /* "android_pwle" (Probe-only; unsupported on OS4.0.3.0) */
} a2h_sink_kind_t;

typedef enum {
    A2H_SINK_POLICY_AUTO     = 0, /* "auto": tdm_a2h -> tdm_pcm -> input_ff */
    A2H_SINK_POLICY_TDM_A2H  = 1, /* "tdm_a2h" */
    A2H_SINK_POLICY_TDM_PCM  = 2, /* "tdm_pcm" */
    A2H_SINK_POLICY_INPUT_FF = 3  /* "input_ff" */
} a2h_sink_policy_t;

typedef enum {
    A2H_PROBE_OK             = 0,
    A2H_PROBE_UNSUPPORTED    = 1, /* Missing hardware/HAL/control or capability == 0 */
    A2H_PROBE_BUSY_FOREIGN   = 2, /* Non-Adoption: foreign lock/owner or Source != Off */
    A2H_PROBE_ISOLATION_FAIL = 3, /* 12-control CS35L43 isolation invariant violated */
    A2H_PROBE_PERM_DENIED    = 4, /* SELinux / UID / permission failure */
    A2H_PROBE_IO_ERROR       = 5
} a2h_probe_status_t;

typedef enum {
    A2H_SINK_STATE_STOPPED  = 0,
    A2H_SINK_STATE_SETUP    = 1,
    A2H_SINK_STATE_PREPARED = 2,
    A2H_SINK_STATE_RUNNING  = 3,
    A2H_SINK_STATE_XRUN     = 4,
    A2H_SINK_STATE_YIELDED  = 5,
    A2H_SINK_STATE_FAULT    = 6
} a2h_sink_state_t;

/* =========================================================================
 * 12 Mandatory CS35L43 SmartPA Isolation Controls (CONTRACT_V3_FULL §5.3)
 * ========================================================================= */

#define A2H_CS35L43_CHECK_COUNT 12u

typedef struct {
    int32_t b_asprx1_slot;          /* must == 1 */
    int32_t t_asprx1_slot;          /* must == 0 */
    char    b_dsp_rx1_src[24];      /* must == "ASPRX1" */
    char    b_dsp_rx2_src[24];      /* must == "ASPRX1" */
    char    t_dsp_rx1_src[24];      /* must == "ASPRX1" */
    char    t_dsp_rx2_src[24];      /* must == "ASPRX1" */
    char    b_dsp_rx3_src[24];      /* must == "VBSTMON" */
    char    t_dsp_rx3_src[24];      /* must == "VBSTMON" */
    char    b_pcm_src[24];          /* must in {"DSP", "Zero"} */
    char    t_pcm_src[24];          /* must in {"DSP", "Zero"} */
    char    b_hr_pcm_src[24];       /* must == "DSP FS2" */
    char    t_hr_pcm_src[24];       /* must == "DSP FS2" */
} a2h_cs35l43_snapshot_t;

typedef struct {
    bool     ok;
    uint32_t passed_count;
    uint32_t total_count;           /* always 12 */
    uint32_t failed_mask;           /* bit i = control i failed */
    char     failed_control[40];    /* first failing ALSA control name */
} a2h_cs35l43_verdict_t;

/* =========================================================================
 * Sink Probe & Live Layer-3 / Layer-4 Telemetry Structures
 * ========================================================================= */

typedef struct {
    a2h_sink_kind_t    kind;
    a2h_probe_status_t status;
    uint32_t           sample_rate;       /* 48000 */
    uint16_t           channels;          /* 2 */
    uint16_t           period_frames;     /* 240 */
    uint32_t           hw_delay_max_ms;   /* 0 (software ring handles 0..600 ms) */
    double             lra_f0_hz;         /* decoded from Q9.14 f0_stored (130.0 Hz on K80U) */
    bool               dsp_bypass;
    bool               cs35l43_ok;
    uint32_t           cs35l43_passed;
    char               endpoint[64];      /* e.g. "/dev/snd/pcmC0D3p" or "/dev/input/event3" */
    char               reason[128];       /* honest human/machine-readable status */
} a2h_sink_probe_info_t;

typedef struct {
    a2h_sink_state_t state;
    uint64_t         appl_ptr;
    uint64_t         hw_ptr;
    uint64_t         submitted_frames;
    uint64_t         played_frames;
    uint32_t         queued_frames;
    uint32_t         xrun_count;
    uint32_t         delay_comp_ms;
    uint64_t         status_mono_ns;
    int32_t          vibe_state;          /* -1=unavail, 0=STOPPED, 1=HAPTIC, 2=ASP */
    int32_t          last_errno;
} a2h_sink_status_t;

typedef struct {
    bool     lease_held;
    bool     busy_foreign;
    int32_t  dsp_pid;
    int32_t  guardian_pid;
    uint64_t lease_generation;
    char     lease_owner[16];             /* "none" | "self" | "foreign" */
    char     haptics_source[16];          /* "Off" | "PCM" | "A2H" */
    char     asp_a2h_slot[8];             /* "0" | "2" | "4" | "6" */
    char     asp_pcm_slot[8];             /* "0" .. "7" */
    bool     dl3_ch3_on;
    bool     dl3_ch4_on;
    bool     cs35l43_isolation_ok;
    uint32_t cs35l43_checks_passed;
    uint32_t cs35l43_checks_total;
    char     cs35l43_failed_control[40];
} a2h_dsp_l3_telemetry_t;

typedef struct {
    a2h_sink_kind_t active_sink;
    bool            fallback_active;
    char            fallback_reason[128];
    char            pcm_device[64];
    a2h_sink_status_t status;
} a2h_dsp_l4_telemetry_t;

/* Abstract sink vtable (implemented in native/dsp/) */
typedef struct a2h_sink a2h_sink_t;

typedef struct {
    a2h_sink_kind_t kind;
    const char     *name;
    a2h_probe_status_t (*probe)(a2h_sink_probe_info_t *out);
    int (*acquire)(a2h_sink_t **out, const char *runtime_dir,
                   const uint8_t owner_token[16], uint64_t generation);
    int (*start)(a2h_sink_t *s);
    int (*write_pcm)(a2h_sink_t *s, const int16_t *pcm, uint32_t frames,
                     uint64_t deadline_mono_ns);
    int (*pause_yield)(a2h_sink_t *s, uint64_t *stopped_ns, uint64_t *closed_ns);
    int (*get_status)(a2h_sink_t *s, a2h_sink_status_t *out);
    int (*set_delay_ms)(a2h_sink_t *s, uint32_t delay_ms);
    int (*release)(a2h_sink_t *s);
    int (*recover_owned)(a2h_sink_t *s);
} a2h_sink_ops_t;

/* Canonical string mapping matching CONTRACT_V3_FULL §3.6 */
static inline const char *a2h_sink_kind_name(a2h_sink_kind_t kind) {
    switch (kind) {
        case A2H_SINK_TDM_A2H_SLOT23: return "tdm_a2h_slot23";
        case A2H_SINK_TDM_PCM_SLOT2:  return "fallback_asp_pcm";
        case A2H_SINK_INPUT_FF_OWT:   return "fallback_owt_pwle";
        case A2H_SINK_ANDROID_PWLE:   return "android_pwle";
        case A2H_SINK_NONE:
        default:                      return "none";
    }
}

static inline const char *a2h_sink_state_name(a2h_sink_state_t st) {
    switch (st) {
        case A2H_SINK_STATE_SETUP:    return "SETUP";
        case A2H_SINK_STATE_PREPARED: return "PREPARED";
        case A2H_SINK_STATE_RUNNING:  return "RUNNING";
        case A2H_SINK_STATE_XRUN:     return "XRUN";
        case A2H_SINK_STATE_YIELDED:  return "YIELDED";
        case A2H_SINK_STATE_FAULT:    return "FAULT";
        case A2H_SINK_STATE_STOPPED:
        default:                      return "STOPPED";
    }
}

static inline const char *a2h_probe_status_name(a2h_probe_status_t st) {
    switch (st) {
        case A2H_PROBE_OK:             return "OK";
        case A2H_PROBE_UNSUPPORTED:    return "UNSUPPORTED";
        case A2H_PROBE_BUSY_FOREIGN:   return "BUSY_UNKNOWN_OWNER";
        case A2H_PROBE_ISOLATION_FAIL: return "ISOLATION_FAIL";
        case A2H_PROBE_PERM_DENIED:    return "PERM_DENIED";
        case A2H_PROBE_IO_ERROR:
        default:                       return "IO_ERROR";
    }
}

#ifdef __cplusplus
}
#endif

#endif /* A2H_SINK_H */
