/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_DSP_CORE_H
#define A2H_DSP_CORE_H

#include "a2h/dsp_proto.h"
#include "a2h/sink.h"

#ifdef __cplusplus
extern "C" {
#endif

/* =========================================================================
 * Self-Contained SHA-256 (FIPS 180-4) for A2DL Lease Integrity
 * ========================================================================= */

void a2h_dsp_sha256(const uint8_t *data, size_t len, uint8_t out[32]);

/* =========================================================================
 * Dynamic Q9.14 f0_stored Decoder (K80U: "00208000" -> 130.0 Hz)
 * ========================================================================= */

#define A2H_LRA_F0_MIN_HZ     50.0
#define A2H_LRA_F0_MAX_HZ     300.0
#define A2H_LRA_F0_DEFAULT_HZ 150.0

bool a2h_decode_f0_q9_14(const char *hex_str, double *out_hz);

/* =========================================================================
 * 3x 36-Tap Polyphase FIR Upsampler (16 kHz mono -> 48 kHz stereo)
 * 12 taps/phase, Blackman-Harris windowed sinc (fc = 7.0 kHz), unity DC,
 * >90 dB alias rejection at 12..20 kHz, 0.375 ms constant group delay.
 * ========================================================================= */

#define A2H_FIR_PHASES         3u
#define A2H_FIR_TAPS_PER_PHASE 12u
#define A2H_FIR_TOTAL_TAPS     36u

typedef struct {
    float    history[A2H_FIR_TAPS_PER_PHASE];
    uint32_t cursor;
    uint64_t in_frames;
    uint64_t out_frames;
} a2h_polyphase_upsampler_t;

void a2h_upsampler_reset(a2h_polyphase_upsampler_t *u);
size_t a2h_upsampler_process_mono16_to_stereo48(a2h_polyphase_upsampler_t *u,
                                                const int16_t *in_mono,
                                                size_t in_frames,
                                                int16_t *out_stereo,
                                                size_t out_frame_cap);

/* =========================================================================
 * Smoothed Media Volume Gain + 5 ms Raised-Cosine Fade-In / Fade-Out Ramp
 * ========================================================================= */

#define A2H_RAMP_FRAMES 240u /* 5 ms @ 48 kHz */

typedef struct {
    float    cur_gain;        /* single-pole 5 ms tau smoothed linear gain */
    float    tgt_gain;
    float    gain_scale;      /* 0.25 .. 2.00 */
    bool     follow_volume;
    uint32_t fade_in_pos;     /* 0 .. A2H_RAMP_FRAMES */
    bool     fading_out;
    uint32_t fade_out_rem;
} a2h_gain_ramp_t;

void a2h_gain_ramp_init(a2h_gain_ramp_t *g, bool follow_volume, float gain_scale);
void a2h_gain_ramp_reset_fade_in(a2h_gain_ramp_t *g);
void a2h_gain_ramp_set_target_q16(a2h_gain_ramp_t *g, uint16_t gain_q16);
void a2h_gain_ramp_set_params(a2h_gain_ramp_t *g, bool follow_volume, float gain_scale);
void a2h_gain_ramp_process_stereo(a2h_gain_ramp_t *g, int16_t *stereo_pcm, size_t frames);

/* =========================================================================
 * CS40L26A VBST-Safe Soft-Limiter Ceiling (TDM Slot 2-3 A2H Path)
 * Linear & bit-exact up to +-22000 (~-3.5 dBFS); smooth rational tanh knee
 * capped at +-26214 (~-1.9 dBFS) so high gain_scale (e.g. 2.0x) never trips
 * CS40L26A VBST boost brownout attenuation or floods kernel dmesg.
 * ========================================================================= */

#define A2H_VBST_SOFT_KNEE    22000
#define A2H_VBST_SOFT_CEILING 26214

void a2h_vbst_soft_limit_stereo(int16_t *stereo_pcm, size_t frames);

/* =========================================================================
 * Seamless Path 2 TDM Continuity Watchdog (v3.0.0 Continuity Fix)
 * On K80U CS40L26A, cs40l26-core.ko natively preempts ASP during brief EV_FF
 * UI clicks (vibe_state: 2 -> 1 -> 2) and auto-resumes ASP in ~1.9 ms as long
 * as pcmC0D3p stays RUNNING (asp_enable == 1). Only yield TDM after >=1500 ms
 * of continuous vibe_state == 1 (ringtone/alarm/sustained rumble), or self-heal
 * if vibe_state == 0 stalls >=500 ms while TDM is RUNNING.
 * ========================================================================= */

#define A2H_VIBE_SUSTAINED_YIELD_MS 1500ull
#define A2H_VIBE_ASP_STALL_HEAL_MS  500ull

typedef enum {
    A2H_VIBE_ACTION_NONE      = 0,
    A2H_VIBE_ACTION_YIELD     = 1,
    A2H_VIBE_ACTION_RESUME    = 2,
    A2H_VIBE_ACTION_SELF_HEAL = 3
} a2h_vibe_watchdog_action_t;

typedef struct {
    uint64_t vibe1_since_ms;
    uint64_t vibe0_stall_since_ms;
    bool     vibe_yielded;
} a2h_vibe_watchdog_t;

void a2h_vibe_watchdog_reset(a2h_vibe_watchdog_t *w);
a2h_vibe_watchdog_action_t a2h_vibe_watchdog_step(a2h_vibe_watchdog_t *w,
                                                  int vibe_state,
                                                  bool is_tdm_sink,
                                                  bool armed,
                                                  bool pcm_started,
                                                  bool sink_running,
                                                  bool host_yielded,
                                                  bool boundary_yielded,
                                                  bool parked_for_scope,
                                                  uint64_t now_ms);

/* =========================================================================
 * Static Host Ring-Buffer Delay Line (0..600 ms @ 48 kHz stereo = 115.2 KiB)
 * Mandatory for BT/USB sync because CS40L26A A2H Delay is samples (<=8.33ms).
 * Immediately flushed on pause, yield, scope change, or clock reset!
 * ========================================================================= */

typedef struct {
    int16_t  buf[A2H_DSP_MAX_DELAY_FRAMES * 2u];
    uint32_t write_idx;       /* frame index [0 .. MAX_DELAY_FRAMES - 1] */
    uint32_t delay_frames;    /* current target delay in frames [0 .. 28800] */
    uint32_t filled_frames;   /* frames written since last flush */
    uint32_t flush_count;
} a2h_delay_ring_t;

void a2h_delay_ring_init(a2h_delay_ring_t *r, uint32_t delay_ms);
void a2h_delay_ring_set_delay_ms(a2h_delay_ring_t *r, uint32_t delay_ms);
void a2h_delay_ring_flush(a2h_delay_ring_t *r);
void a2h_delay_ring_process_stereo(a2h_delay_ring_t *r,
                                   const int16_t *in_stereo,
                                   int16_t *out_stereo,
                                   size_t frames);

/* =========================================================================
 * 0.5 Hz First-Order DC Blocker + 1e-30 Denormal Flush (G5 Physical Polish)
 * ========================================================================= */

typedef struct {
    float x_prev[2];
    float y_prev[2];
    float r; /* pole radius ~0.9999345 @ 48 kHz or ~0.9998037 @ 16 kHz */
} a2h_dc_blocker_t;

void a2h_dc_blocker_init(a2h_dc_blocker_t *dc, double sample_rate);
void a2h_dc_blocker_reset(a2h_dc_blocker_t *dc);
void a2h_dc_blocker_process_stereo(a2h_dc_blocker_t *dc, int16_t *stereo_pcm, size_t frames);
void a2h_generate_fade_out_bridge(int16_t last_l, int16_t last_r,
                                  int16_t *out_stereo, size_t frames);

/* =========================================================================
 * Fallback Haptic Synthesizer (for fallback_asp_pcm & fallback_owt_pwle)
 * BW4 58 Hz (24 dB/oct) subsonic HPF + 180 Hz LPF -> dual-release envelope +
 * partial AGC -> phase-continuous NCO locked to dynamic f0_hz (130 Hz K80U) ->
 * +-7460 (-0.8 dBmfs) soft ceiling preventing CS40L26A IRQ 610 VBST brownouts.
 * ========================================================================= */

typedef struct {
    float b0, b1, b2, a1, a2;
    float z1, z2;
} a2h_biquad_t;

typedef struct {
    double       f0_hz;
    double       sample_rate;
    a2h_biquad_t hpf1;        /* 58 Hz 4th-order Butterworth HPF stage 1 (Q=0.5412) */
    a2h_biquad_t hpf2;        /* 58 Hz 4th-order Butterworth HPF stage 2 (Q=1.3066) */
    a2h_biquad_t lpf;         /* 180 Hz 2nd-order Butterworth LPF (Q=0.7071) */
    float        fast_env;
    float        slow_env;
    float        phase;       /* normalized [0, 1) */
    float        phase_inc;
    /* Downsampled control-frame output for OWT/FF (25 Hz with hysteresis) */
    float        ctrl_peak;
    uint32_t     ctrl_samples;
    bool         owt_gate_open;
    uint8_t      last_owt_mag;
} a2h_haptic_synth_t;

void a2h_synth_init(a2h_haptic_synth_t *s, double f0_hz, double sample_rate);
void a2h_synth_reset(a2h_haptic_synth_t *s);
void a2h_synth_process_stereo(a2h_haptic_synth_t *s,
                              const int16_t *in_stereo,
                              int16_t *out_stereo,
                              size_t frames);
/* Returns true every ~40 ms (1920 frames @ 48kHz) with quantized [0..255] mag */
bool a2h_synth_poll_owt_frame(a2h_haptic_synth_t *s, uint8_t *out_mag, uint16_t *out_period_ms);

/* =========================================================================
 * Scope Generation & Fence State Machine
 * ========================================================================= */

typedef struct {
    uint64_t active_scope_gen;
    uint64_t scope_fence_ns;
    bool     parked_for_scope;
    uint64_t pending_scope_gen;
    uint64_t accepted_packets;
    uint64_t dropped_stale_packets;
    uint64_t raw_zero_packets;
} a2h_scope_state_t;

void a2h_scope_state_init(a2h_scope_state_t *st, uint64_t initial_scope_gen);
/* Returns true if PCM packet should be rendered; false if dropped or control */
bool a2h_scope_state_handle_header(a2h_scope_state_t *st,
                                   const a2fp_header_t *hdr,
                                   bool *out_need_park,
                                   bool *out_need_flush);

/* =========================================================================
 * 12-Control CS35L43 Isolation Verifier (Pure & Host-Testable)
 * ========================================================================= */

bool a2h_verify_cs35l43_isolation(const a2h_cs35l43_snapshot_t *snap,
                                  a2h_cs35l43_verdict_t *out);

/* =========================================================================
 * Non-Adoption Lease State Machine & A2DL Record Sign/Verify
 * ========================================================================= */

typedef struct {
    bool     any_foreign_elem_lock;
    uint32_t haptics_source;       /* 0="Off", 1="PCM", 2="A2H" */
    uint32_t asp_a2h_slot;         /* 0="0", 1="2", ... */
    uint32_t ch3_dl3_on;
    uint32_t ch4_dl3_on;
    bool     dsp_bypass;
    bool     bus_4ch_master_dspa_ok;
    a2h_cs35l43_snapshot_t cs35l43;

    /* Existing dsp_lease.lock metadata (if present on disk) */
    bool     lock_file_present;
    bool     lock_file_nlink_ok;   /* st_nlink == 1 */
    bool     lock_file_sha_ok;
    bool     lock_same_boot_id;
    bool     lock_same_owner_token;
    bool     lock_holder_alive;
    bool     lock_guardian_alive;
} a2h_lease_probe_input_t;

void a2h_lease_record_sign(a2h_dsp_lease_record_t *rec);
bool a2h_lease_record_verify(const a2h_dsp_lease_record_t *rec);

a2h_probe_status_t a2h_lease_evaluate_non_adoption(const a2h_lease_probe_input_t *in,
                                                   a2h_cs35l43_verdict_t *out_iso,
                                                   bool *out_can_clean_stale_lock,
                                                   char *reason,
                                                   size_t reason_cap);

/* =========================================================================
 * Self-Test Transient UI Haptic Settle & Failure Diagnostics (Pure Helpers)
 * ========================================================================= */

#define A2H_DSP_TEST_PRE_WAIT_MS    400u
#define A2H_DSP_TEST_RETRY_WAIT_MS  350u
#define A2H_DSP_TEST_VIBE_POLL_MS   20u
#define A2H_DSP_TEST_MAX_RETRIES    1u

typedef int (*a2h_vibe_read_fn)(void *ctx);
typedef void (*a2h_sleep_ms_fn)(void *ctx, uint32_t ms);

/* Polls read_fn every poll_ms up to max_wait_ms while vibe_state == 1 (UI short click/waveform).
 * Returns true if settled (vibe_state != 1, including 0, 2, or <0 unavailable); false if still 1. */
bool a2h_dsp_test_wait_vibe_idle(a2h_vibe_read_fn read_fn,
                                 a2h_sleep_ms_fn sleep_fn,
                                 void *ctx,
                                 uint32_t max_wait_ms,
                                 uint32_t poll_ms,
                                 uint32_t *out_waited_ms);

/* Crisp UTF-8 failure summary for dsp-test JSON "message" field (returns "" when all checks pass). */
const char *a2h_dsp_test_failure_message(int write_errno,
                                         bool start_failed,
                                         bool restored_ok,
                                         bool hw_advanced);

#ifdef __cplusplus
}
#endif

#endif /* A2H_DSP_CORE_H */
