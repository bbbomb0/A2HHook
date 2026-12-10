/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "dsp_core.h"
#include "a2h/lra_f0.h"
#include "a2h/sha256.h"
#include "a2h/util.h"

/* =========================================================================
 * Freestanding Micro-Utilities (zero libc/libm imports under A2H_FREESTANDING)
 * ========================================================================= */

static void dsp_memset(void *dst, int val, size_t n) {
    uint8_t *p = (uint8_t *)dst;
    for (size_t i = 0; i < n; i++) p[i] = (uint8_t)val;
}

static void dsp_memcpy(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    for (size_t i = 0; i < n; i++) d[i] = s[i];
}

static int dsp_strcmp(const char *a, const char *b) {
    if (!a || !b) return (a == b) ? 0 : (a ? 1 : -1);
    while (*a && (*a == *b)) {
        a++;
        b++;
    }
    return (int)(unsigned char)*a - (int)(unsigned char)*b;
}

static void dsp_strlcpy(char *dst, const char *src, size_t cap) {
    if (!dst || cap == 0) return;
    if (!src) {
        dst[0] = '\0';
        return;
    }
    size_t i = 0;
    while (i + 1u < cap && src[i] != '\0') {
        dst[i] = src[i];
        i++;
    }
    dst[i] = '\0';
}

static inline int16_t dsp_clamp_i16(float x) {
    return a2h_clamp_i16_round(x);
}

/* Accurate sine for phase in [0, 1) (2*pi*phase), max error < 1e-6 */
static float dsp_sin_turn(float phase) {
    phase -= (float)(int)phase;
    if (phase < 0.0f) phase += 1.0f;
    /* Map to [-pi, pi] */
    float x = (phase - 0.5f) * 6.2831853071795864769f;
    /* Reduce to [-pi/2, pi/2] */
    const float pi = 3.14159265358979323846f;
    const float half_pi = 1.57079632679489661923f;
    if (x > half_pi) x = pi - x;
    else if (x < -half_pi) x = -pi - x;
    /* 9th-order Taylor polynomial for sin(x), negate since we shifted by pi */
    float x2 = x * x;
    float s = x * (1.0f - x2 * (0.16666667f - x2 * (0.0083333338f -
              x2 * (0.00019841270f - x2 * 0.0000027557319f))));
    return -s;
}

static float dsp_cos_half_turn(float u) {
    /* cos(pi * u) for u in [0, 1] = sin(2*pi*(0.25 - 0.5*u)) */
    return dsp_sin_turn(0.25f - 0.5f * u);
}

/* Smooth rational tanh approximation: exact slope at 0, saturates cleanly to +-1 */
static float dsp_tanhf(float x) {
    if (x > 4.5f) return 1.0f;
    if (x < -4.5f) return -1.0f;
    float x2 = x * x;
    return x * (27.0f + x2) / (27.0f + 9.0f * x2);
}

/* Fast sqrt via Newton-Raphson (zero libm) */
static float dsp_sqrtf(float x) {
    if (x <= 0.0f) return 0.0f;
    union { float f; uint32_t u; } v;
    v.f = x;
    v.u = (v.u >> 1) + 0x1fc00000u;
    float g = v.f;
    g = 0.5f * (g + x / g);
    g = 0.5f * (g + x / g);
    g = 0.5f * (g + x / g);
    return g;
}

/* Approximate x^0.25 (~x^0.2 partial AGC normalization) using two fast sqrts */
static float dsp_pow_agc(float x) {
    if (x <= 1e-5f) return 0.056f;
    return dsp_sqrtf(dsp_sqrtf(x));
}

/* =========================================================================
 * FIPS 180-4 SHA-256 (delegated to shared a2h/sha256.h)
 * ========================================================================= */

void a2h_dsp_sha256(const uint8_t *data, size_t len, uint8_t out[32]) {
    a2h_sha256_raw(data, len, out);
}

/* =========================================================================
 * Dynamic Q9.14 f0_stored Decoder (delegated to shared a2h/lra_f0.h)
 * ========================================================================= */

bool a2h_decode_f0_q9_14(const char *hex_str, double *out_hz) {
    return a2h_decode_f0_q9_14_inline(hex_str, out_hz);
}

/* =========================================================================
 * 3x 36-Tap Polyphase FIR Upsampler (16 kHz mono -> 48 kHz stereo)
 * Precomputed 4-term Blackman-Harris windowed sinc (fc = 7000 / 48000),
 * unity DC gain per phase, >90 dB stopband attenuation at 12..20 kHz.
 * ========================================================================= */

static const float FIR3X_TAPS[A2H_FIR_PHASES][A2H_FIR_TAPS_PER_PHASE] = {
    {
        -0.00000105f,  0.00030614f, -0.00455534f,  0.02672312f,
        -0.09218895f,  0.25541039f,  0.84077436f, -0.01416546f,
        -0.02087704f,  0.01071078f, -0.00228787f,  0.00015093f
    },
    {
         0.00001774f, -0.00022675f, -0.00182769f,  0.02354378f,
        -0.12016754f,  0.59866048f,  0.59866048f, -0.12016754f,
         0.02354378f, -0.00182769f, -0.00022675f,  0.00001774f
    },
    {
         0.00015093f, -0.00228787f,  0.01071078f, -0.02087704f,
        -0.01416546f,  0.84077436f,  0.25541039f, -0.09218895f,
         0.02672312f, -0.00455534f,  0.00030614f, -0.00000105f
    }
};

void a2h_upsampler_reset(a2h_polyphase_upsampler_t *u) {
    if (!u) return;
    dsp_memset(u, 0, sizeof(*u));
}

size_t a2h_upsampler_process_mono16_to_stereo48(a2h_polyphase_upsampler_t *u,
                                                const int16_t *in_mono,
                                                size_t in_frames,
                                                int16_t *out_stereo,
                                                size_t out_frame_cap) {
    if (!u || !in_mono || !out_stereo || in_frames == 0u) return 0u;
    size_t max_in = out_frame_cap / 3u;
    if (in_frames > max_in) in_frames = max_in;

    size_t out_idx = 0u;
    for (size_t i = 0; i < in_frames; i++) {
        u->history[u->cursor] = (float)in_mono[i];
        for (uint32_t phase = 0u; phase < A2H_FIR_PHASES; phase++) {
            float acc = 0.0f;
            uint32_t idx = u->cursor;
            for (uint32_t k = 0u; k < A2H_FIR_TAPS_PER_PHASE; k++) {
                acc += u->history[idx] * FIR3X_TAPS[phase][k];
                idx = (idx == 0u) ? (A2H_FIR_TAPS_PER_PHASE - 1u) : (idx - 1u);
            }
            int16_t s = dsp_clamp_i16(acc);
            out_stereo[out_idx++] = s;
            out_stereo[out_idx++] = s;
        }
        u->cursor = (u->cursor + 1u) % A2H_FIR_TAPS_PER_PHASE;
    }
    u->in_frames += in_frames;
    u->out_frames += in_frames * 3u;
    return in_frames * 3u;
}

/* =========================================================================
 * Smoothed Gain + 5 ms Raised-Cosine Fade-In / Fade-Out Ramp
 * ========================================================================= */

void a2h_gain_ramp_init(a2h_gain_ramp_t *g, bool follow_volume, float gain_scale) {
    if (!g) return;
    dsp_memset(g, 0, sizeof(*g));
    g->follow_volume = follow_volume;
    if (gain_scale < 0.25f) gain_scale = 0.25f;
    if (gain_scale > 2.00f) gain_scale = 2.00f;
    g->gain_scale = gain_scale;
    g->tgt_gain = 1.0f;
    g->cur_gain = 1.0f;
    g->fade_in_pos = 0u;
}

void a2h_gain_ramp_reset_fade_in(a2h_gain_ramp_t *g) {
    if (!g) return;
    g->fade_in_pos = 0u;
    g->fading_out = false;
    g->fade_out_rem = 0u;
}

void a2h_gain_ramp_set_target_q16(a2h_gain_ramp_t *g, uint16_t gain_q16) {
    if (!g) return;
    g->tgt_gain = (float)gain_q16 / 65535.0f;
}

void a2h_gain_ramp_set_params(a2h_gain_ramp_t *g, bool follow_volume, float gain_scale) {
    if (!g) return;
    g->follow_volume = follow_volume;
    if (gain_scale < 0.25f) gain_scale = 0.25f;
    if (gain_scale > 2.00f) gain_scale = 2.00f;
    g->gain_scale = gain_scale;
}

void a2h_gain_ramp_process_stereo(a2h_gain_ramp_t *g, int16_t *stereo_pcm, size_t frames) {
    if (!g || !stereo_pcm || frames == 0u) return;
    float tgt = g->follow_volume ? g->tgt_gain : 1.0f;
    const float inv_tau = 1.0f / 240.0f; /* 5 ms @ 48 kHz */
    const float denorm = 1e-30f;

    for (size_t i = 0; i < frames; i++) {
        g->cur_gain += (tgt - g->cur_gain) * inv_tau;
        g->cur_gain = (g->cur_gain + denorm) - denorm;
        float env = 1.0f;
        if (g->fade_in_pos < A2H_RAMP_FRAMES) {
            float u = (float)g->fade_in_pos / (float)A2H_RAMP_FRAMES;
            env = 0.5f * (1.0f - dsp_cos_half_turn(u));
            g->fade_in_pos++;
        } else if (g->fading_out) {
            if (g->fade_out_rem > 0u) {
                float u = (float)g->fade_out_rem / (float)A2H_RAMP_FRAMES;
                env = 0.5f * (1.0f - dsp_cos_half_turn(u));
                g->fade_out_rem--;
            } else {
                env = 0.0f;
            }
        }
        float mul = g->cur_gain * g->gain_scale * env;
        stereo_pcm[i * 2u]      = dsp_clamp_i16((float)stereo_pcm[i * 2u] * mul);
        stereo_pcm[i * 2u + 1u] = dsp_clamp_i16((float)stereo_pcm[i * 2u + 1u] * mul);
    }
}

void a2h_vbst_soft_limit_stereo(int16_t *stereo_pcm, size_t frames) {
    if (!stereo_pcm || frames == 0u) return;
    const float knee = (float)A2H_VBST_SOFT_KNEE;
    const float head = (float)(A2H_VBST_SOFT_CEILING - A2H_VBST_SOFT_KNEE);
    const float inv_head = 1.0f / head;
    const size_t n = frames * 2u;
    for (size_t i = 0; i < n; i++) {
        float x = (float)stereo_pcm[i];
        float ax = (x < 0.0f) ? -x : x;
        if (ax <= knee) continue;
        float excess = (ax - knee) * inv_head;
        float limited = knee + head * dsp_tanhf(excess);
        if (limited > (float)A2H_VBST_SOFT_CEILING) {
            limited = (float)A2H_VBST_SOFT_CEILING;
        }
        stereo_pcm[i] = dsp_clamp_i16((x < 0.0f) ? -limited : limited);
    }
}

void a2h_vibe_watchdog_reset(a2h_vibe_watchdog_t *w) {
    if (!w) return;
    w->vibe1_since_ms = 0;
    w->vibe0_stall_since_ms = 0;
    w->vibe_yielded = false;
}

a2h_vibe_watchdog_action_t a2h_vibe_watchdog_step(a2h_vibe_watchdog_t *w,
                                                  int vibe_state,
                                                  bool is_tdm_sink,
                                                  bool armed,
                                                  bool pcm_started,
                                                  bool sink_running,
                                                  bool host_yielded,
                                                  bool boundary_yielded,
                                                  bool parked_for_scope,
                                                  uint64_t now_ms) {
    if (!w) return A2H_VIBE_ACTION_NONE;
    if (!armed) {
        a2h_vibe_watchdog_reset(w);
        return A2H_VIBE_ACTION_NONE;
    }

    if (vibe_state == 1) {
        w->vibe0_stall_since_ms = 0;
        if (!is_tdm_sink) {
            /* Non-TDM EV_FF fallback shares /dev/input/eventX: yield immediately */
            w->vibe_yielded = true;
            return pcm_started ? A2H_VIBE_ACTION_YIELD : A2H_VIBE_ACTION_NONE;
        }
        if (w->vibe1_since_ms == 0) {
            w->vibe1_since_ms = (now_ms > 0) ? now_ms : 1ull;
        }
        if (!w->vibe_yielded && pcm_started && !host_yielded &&
            !boundary_yielded && !parked_for_scope &&
            now_ms >= w->vibe1_since_ms &&
            (now_ms - w->vibe1_since_ms) >= A2H_VIBE_SUSTAINED_YIELD_MS) {
            w->vibe_yielded = true;
            return A2H_VIBE_ACTION_YIELD;
        }
        return A2H_VIBE_ACTION_NONE;
    }

    if (vibe_state == 2) {
        /* Kernel natively auto-resumed ASP I2S */
        w->vibe1_since_ms = 0;
        w->vibe0_stall_since_ms = 0;
        w->vibe_yielded = false;
        return A2H_VIBE_ACTION_NONE;
    }

    if (vibe_state == 0) {
        w->vibe1_since_ms = 0;
        if (w->vibe_yielded) {
            w->vibe_yielded = false;
            w->vibe0_stall_since_ms = 0;
            /* NEVER auto-resume while host_yielded (Pause Gate) or boundary_yielded! */
            if (!pcm_started && !host_yielded && !boundary_yielded && !parked_for_scope) {
                return A2H_VIBE_ACTION_RESUME;
            }
            return A2H_VIBE_ACTION_NONE;
        }
        if (is_tdm_sink && pcm_started && sink_running &&
            !host_yielded && !boundary_yielded && !parked_for_scope) {
            if (w->vibe0_stall_since_ms == 0) {
                w->vibe0_stall_since_ms = (now_ms > 0) ? now_ms : 1ull;
            }
            if (now_ms >= w->vibe0_stall_since_ms &&
                (now_ms - w->vibe0_stall_since_ms) >= A2H_VIBE_ASP_STALL_HEAL_MS) {
                w->vibe0_stall_since_ms = 0;
                return A2H_VIBE_ACTION_SELF_HEAL;
            }
        } else {
            w->vibe0_stall_since_ms = 0;
        }
        return A2H_VIBE_ACTION_NONE;
    }

    /* vibe_state < 0 (sysfs unavailable) */
    w->vibe1_since_ms = 0;
    w->vibe0_stall_since_ms = 0;
    return A2H_VIBE_ACTION_NONE;
}

/* =========================================================================
 * Static Host Ring-Buffer Delay Line (0..600 ms @ 48 kHz stereo)
 * ========================================================================= */

void a2h_delay_ring_init(a2h_delay_ring_t *r, uint32_t delay_ms) {
    if (!r) return;
    dsp_memset(r, 0, sizeof(*r));
    a2h_delay_ring_set_delay_ms(r, delay_ms);
}

void a2h_delay_ring_set_delay_ms(a2h_delay_ring_t *r, uint32_t delay_ms) {
    if (!r) return;
    if (delay_ms > A2H_DSP_MAX_DELAY_MS) delay_ms = A2H_DSP_MAX_DELAY_MS;
    r->delay_frames = delay_ms * (A2H_DSP_OUTPUT_RATE_HZ / 1000u);
}

void a2h_delay_ring_flush(a2h_delay_ring_t *r) {
    if (!r) return;
    dsp_memset(r->buf, 0, sizeof(r->buf));
    r->write_idx = 0u;
    r->filled_frames = 0u;
    r->flush_count++;
}

void a2h_delay_ring_process_stereo(a2h_delay_ring_t *r,
                                   const int16_t *in_stereo,
                                   int16_t *out_stereo,
                                   size_t frames) {
    if (!r || !in_stereo || !out_stereo || frames == 0u) return;
    if (r->delay_frames == 0u) {
        if (out_stereo != in_stereo) {
            dsp_memcpy(out_stereo, in_stereo, frames * 2u * sizeof(int16_t));
        }
        return;
    }

    const uint32_t cap = A2H_DSP_MAX_DELAY_FRAMES;
    const uint32_t d = r->delay_frames;
    for (size_t i = 0; i < frames; i++) {
        int16_t in_l = in_stereo[i * 2u];
        int16_t in_r = in_stereo[i * 2u + 1u];

        uint32_t read_idx = (r->write_idx + cap - d) % cap;
        int16_t out_l = 0;
        int16_t out_r = 0;
        if (r->filled_frames >= d) {
            out_l = r->buf[read_idx * 2u];
            out_r = r->buf[read_idx * 2u + 1u];
        }

        r->buf[r->write_idx * 2u]      = in_l;
        r->buf[r->write_idx * 2u + 1u] = in_r;
        r->write_idx = (r->write_idx + 1u) % cap;
        if (r->filled_frames < cap) r->filled_frames++;

        out_stereo[i * 2u]      = out_l;
        out_stereo[i * 2u + 1u] = out_r;
    }
}

/* =========================================================================
 * 0.5 Hz First-Order DC Blocker + 1e-30 Denormal Flush & Cosine Fade Bridge
 * ========================================================================= */

void a2h_dc_blocker_init(a2h_dc_blocker_t *dc, double sample_rate) {
    if (!dc) return;
    dsp_memset(dc, 0, sizeof(*dc));
    if (sample_rate < 8000.0) sample_rate = (double)A2H_DSP_OUTPUT_RATE_HZ;
    /* r = 1 - 2*pi*0.5 / fs */
    double r = 1.0 - (3.14159265358979323846 / sample_rate);
    if (r < 0.990) r = 0.990;
    if (r > 0.99999) r = 0.99999;
    dc->r = (float)r;
}

void a2h_dc_blocker_reset(a2h_dc_blocker_t *dc) {
    if (!dc) return;
    dc->x_prev[0] = 0.0f; dc->x_prev[1] = 0.0f;
    dc->y_prev[0] = 0.0f; dc->y_prev[1] = 0.0f;
}

void a2h_dc_blocker_process_stereo(a2h_dc_blocker_t *dc, int16_t *stereo_pcm, size_t frames) {
    if (!dc || !stereo_pcm || frames == 0u) return;
    const float r = dc->r;
    const float denorm = 1e-30f;
    for (size_t i = 0; i < frames; i++) {
        for (size_t ch = 0; ch < 2u; ch++) {
            float x = (float)stereo_pcm[i * 2u + ch];
            float y = x - dc->x_prev[ch] + r * dc->y_prev[ch] + denorm;
            y -= denorm;
            dc->x_prev[ch] = x;
            dc->y_prev[ch] = y;
            stereo_pcm[i * 2u + ch] = dsp_clamp_i16(y);
        }
    }
}

void a2h_generate_fade_out_bridge(int16_t last_l, int16_t last_r,
                                  int16_t *out_stereo, size_t frames) {
    if (!out_stereo || frames == 0u) return;
    for (size_t i = 0; i < frames; i++) {
        if (i + 1u == frames) {
            out_stereo[i * 2u] = 0;
            out_stereo[i * 2u + 1u] = 0;
            continue;
        }
        float u = (float)(i + 1u) / (float)frames;
        float env = 0.5f * (1.0f + dsp_cos_half_turn(u));
        out_stereo[i * 2u]      = dsp_clamp_i16((float)last_l * env);
        out_stereo[i * 2u + 1u] = dsp_clamp_i16((float)last_r * env);
    }
}

/* =========================================================================
 * Fallback Haptic Synthesizer (BW4 58 Hz HPF + 180 Hz LPF + f0 NCO + +-7460)
 * ========================================================================= */

static float biquad_step(a2h_biquad_t *q, float x) {
    const float denorm = 1e-30f;
    float y = q->b0 * x + q->z1 + denorm;
    y -= denorm;
    q->z1 = q->b1 * x - q->a1 * y + q->z2;
    q->z2 = q->b2 * x - q->a2 * y;
    return y;
}

static void biquad_design_lpf_q(a2h_biquad_t *q, float fc, float fs, float Q) {
    float turn = fc / fs;
    float s = dsp_sin_turn(turn);
    float c = dsp_sin_turn(turn + 0.25f);
    float alpha = s / (2.0f * Q);
    float a0 = 1.0f + alpha;
    q->b0 = ((1.0f - c) * 0.5f) / a0;
    q->b1 = (1.0f - c) / a0;
    q->b2 = q->b0;
    q->a1 = (-2.0f * c) / a0;
    q->a2 = (1.0f - alpha) / a0;
    q->z1 = 0.0f;
    q->z2 = 0.0f;
}

static void biquad_design_hpf_q(a2h_biquad_t *q, float fc, float fs, float Q) {
    float turn = fc / fs;
    float s = dsp_sin_turn(turn);
    float c = dsp_sin_turn(turn + 0.25f);
    float alpha = s / (2.0f * Q);
    float a0 = 1.0f + alpha;
    q->b0 = ((1.0f + c) * 0.5f) / a0;
    q->b1 = -(1.0f + c) / a0;
    q->b2 = q->b0;
    q->a1 = (-2.0f * c) / a0;
    q->a2 = (1.0f - alpha) / a0;
    q->z1 = 0.0f;
    q->z2 = 0.0f;
}

void a2h_synth_init(a2h_haptic_synth_t *s, double f0_hz, double sample_rate) {
    if (!s) return;
    dsp_memset(s, 0, sizeof(*s));
    if (f0_hz < A2H_LRA_F0_MIN_HZ || f0_hz > A2H_LRA_F0_MAX_HZ) {
        f0_hz = A2H_LRA_F0_DEFAULT_HZ;
    }
    if (sample_rate < 8000.0) sample_rate = (double)A2H_DSP_OUTPUT_RATE_HZ;
    s->f0_hz = f0_hz;
    s->sample_rate = sample_rate;
    s->phase_inc = (float)(f0_hz / sample_rate);
    /* 4th-order Butterworth HPF @ 58 Hz (24 dB/oct) for 0916C subsonic VBST protection */
    biquad_design_hpf_q(&s->hpf1, 58.0f, (float)sample_rate, 0.5411961f);
    biquad_design_hpf_q(&s->hpf2, 58.0f, (float)sample_rate, 1.3065630f);
    biquad_design_lpf_q(&s->lpf, 180.0f, (float)sample_rate, 0.7071068f);
}

void a2h_synth_reset(a2h_haptic_synth_t *s) {
    if (!s) return;
    double f0 = s->f0_hz;
    double sr = s->sample_rate;
    a2h_synth_init(s, f0, sr);
}

void a2h_synth_process_stereo(a2h_haptic_synth_t *s,
                              const int16_t *in_stereo,
                              int16_t *out_stereo,
                              size_t frames) {
    if (!s || !in_stereo || !out_stereo || frames == 0u) return;

    const float sr = (float)s->sample_rate;
    const float atk_a   = 1.0f / (0.002f * sr); /* 2 ms attack */
    const float frel_a  = 1.0f / (0.040f * sr); /* 40 ms fast release */
    const float srel_a  = 1.0f / (0.500f * sr); /* 500 ms slow release */
    const float denorm  = 1e-30f;

    for (size_t i = 0; i < frames; i++) {
        float mono = 0.5f * ((float)in_stereo[i * 2u] + (float)in_stereo[i * 2u + 1u]) * (1.0f / 32768.0f);
        float hp = biquad_step(&s->hpf2, biquad_step(&s->hpf1, mono));
        float bp = biquad_step(&s->lpf, hp);
        float rect = bp >= 0.0f ? bp : -bp;

        /* Dual-release envelope follower with denormal flush */
        if (rect > s->fast_env) s->fast_env += (rect - s->fast_env) * atk_a;
        else                    s->fast_env += (rect - s->fast_env) * frel_a;
        s->fast_env = (s->fast_env + denorm) - denorm;

        if (rect > s->slow_env) s->slow_env += (rect - s->slow_env) * (atk_a * 0.2f);
        else                    s->slow_env += (rect - s->slow_env) * srel_a;
        s->slow_env = (s->slow_env + denorm) - denorm;

        /* Partial AGC normalization (smooth compression, no hard noise gate) */
        float norm_denom = dsp_pow_agc(s->slow_env + 0.02f);
        float env = (s->fast_env / norm_denom) * 1.35f;
        if (env > 1.0f) env = 1.0f;

        if (env > s->ctrl_peak) s->ctrl_peak = env;
        s->ctrl_samples++;

        /* Phase-continuous NCO carrier at dynamically decoded f0_hz + sub-bass fold */
        float carrier = dsp_sin_turn(s->phase);
        s->phase += s->phase_inc;
        if (s->phase >= 1.0f) s->phase -= 1.0f;

        /* Soft ceiling +-7460 (-0.8 dBmfs vs CS40L26A +-8192 = 0 dBmfs) prevents VBST IRQ 610 */
        float drive = dsp_tanhf((env * carrier * 0.85f + bp * 0.35f) * 1.35f);
        int16_t q = dsp_clamp_i16(drive * 7460.0f);
        out_stereo[i * 2u]      = q;
        out_stereo[i * 2u + 1u] = q;
    }
}

bool a2h_synth_poll_owt_frame(a2h_haptic_synth_t *s, uint8_t *out_mag, uint16_t *out_period_ms) {
    if (!s || !out_mag || !out_period_ms) return false;
    uint32_t block = (uint32_t)(s->sample_rate * 0.040); /* 40 ms -> 25 Hz control rate */
    if (block < 160u) block = 160u;
    if (s->ctrl_samples < block) return false;

    float peak = s->ctrl_peak;
    s->ctrl_peak = 0.0f;
    s->ctrl_samples = 0u;

    /* Hysteresis deadband to prevent chattering on noise floor */
    if (!s->owt_gate_open) {
        if (peak >= 0.08f) s->owt_gate_open = true;
    } else {
        if (peak < 0.04f) s->owt_gate_open = false;
    }

    uint8_t mag = 0u;
    if (s->owt_gate_open) {
        float scaled = peak * 255.0f;
        if (scaled > 255.0f) scaled = 255.0f;
        if (scaled < 1.0f) scaled = 1.0f;
        mag = (uint8_t)(scaled + 0.5f);
    }
    s->last_owt_mag = mag;
    *out_mag = mag;

    /* CS40L26A BUZZGEN FF_SINE period clamped [4, 10] ms (130 Hz -> 8 ms = 125 Hz) */
    uint32_t period = (uint32_t)((1000.0 / s->f0_hz) + 0.5);
    if (period < 4u) period = 4u;
    if (period > 10u) period = 10u;
    *out_period_ms = (uint16_t)period;
    return true;
}

/* =========================================================================
 * Scope Generation & Fence State Machine
 * ========================================================================= */

void a2h_scope_state_init(a2h_scope_state_t *st, uint64_t initial_scope_gen) {
    if (!st) return;
    dsp_memset(st, 0, sizeof(*st));
    st->active_scope_gen = initial_scope_gen;
}

bool a2h_scope_state_handle_header(a2h_scope_state_t *st,
                                   const a2fp_header_t *hdr,
                                   bool *out_need_park,
                                   bool *out_need_flush) {
    if (out_need_park) *out_need_park = false;
    if (out_need_flush) *out_need_flush = false;
    if (!st || !hdr || !a2fp_header_is_valid(hdr)) return false;

    switch (hdr->kind) {
        case A2FP_KIND_SCOPE_MARK:
            if (st->active_scope_gen != 0ull && hdr->scope_gen < st->active_scope_gen) {
                st->dropped_stale_packets++;
                return false;
            }
            st->parked_for_scope = true;
            st->pending_scope_gen = hdr->scope_gen;
            if (out_need_park) *out_need_park = true;
            if (out_need_flush) *out_need_flush = true;
            return false;

        case A2FP_KIND_SCOPE_DONE:
            if (st->active_scope_gen != 0ull && hdr->scope_gen < st->active_scope_gen) {
                st->dropped_stale_packets++;
                return false;
            }
            st->parked_for_scope = false;
            st->active_scope_gen = hdr->scope_gen;
            st->scope_fence_ns = hdr->hw_ns;
            if (out_need_flush) *out_need_flush = true;
            return false;

        case A2FP_KIND_BOUNDARY:
        case A2FP_KIND_EOF:
            if (st->active_scope_gen != 0ull && hdr->scope_gen < st->active_scope_gen) {
                st->dropped_stale_packets++;
                return false;
            }
            if (out_need_flush) *out_need_flush = true;
            return false;

        case A2FP_KIND_PCM:
            if (st->parked_for_scope) {
                st->dropped_stale_packets++;
                return false;
            }
            if (!a2fp_pcm_passes_scope_fence(hdr, st->active_scope_gen, st->scope_fence_ns)) {
                st->dropped_stale_packets++;
                return false;
            }
            if (hdr->flags & A2FP_FLAG_RAW_ZERO) {
                st->raw_zero_packets++;
            }
            st->accepted_packets++;
            return true;

        default:
            return false;
    }
}

/* =========================================================================
 * 12 Mandatory CS35L43 SmartPA Isolation Checks (CONTRACT_V3_FULL §5.3)
 * ========================================================================= */

static const char *const CS35L43_CONTROL_NAMES[A2H_CS35L43_CHECK_COUNT] = {
    "B ASPRX1 Slot Position",
    "T ASPRX1 Slot Position",
    "B DSP RX1 Source",
    "B DSP RX2 Source",
    "T DSP RX1 Source",
    "T DSP RX2 Source",
    "B DSP RX3 Source",
    "T DSP RX3 Source",
    "B PCM Source",
    "T PCM Source",
    "B High Rate PCM Source",
    "T High Rate PCM Source"
};

bool a2h_verify_cs35l43_isolation(const a2h_cs35l43_snapshot_t *snap,
                                  a2h_cs35l43_verdict_t *out) {
    a2h_cs35l43_verdict_t v;
    dsp_memset(&v, 0, sizeof(v));
    v.total_count = A2H_CS35L43_CHECK_COUNT;
    if (!snap) {
        v.failed_mask = 0xFFFu;
        dsp_strlcpy(v.failed_control, "NULL_SNAPSHOT", sizeof(v.failed_control));
        if (out) *out = v;
        return false;
    }

    bool checks[A2H_CS35L43_CHECK_COUNT];
    checks[0]  = (snap->b_asprx1_slot == 1);
    checks[1]  = (snap->t_asprx1_slot == 0);
    checks[2]  = (dsp_strcmp(snap->b_dsp_rx1_src, "ASPRX1") == 0);
    checks[3]  = (dsp_strcmp(snap->b_dsp_rx2_src, "ASPRX1") == 0);
    checks[4]  = (dsp_strcmp(snap->t_dsp_rx1_src, "ASPRX1") == 0);
    checks[5]  = (dsp_strcmp(snap->t_dsp_rx2_src, "ASPRX1") == 0);
    checks[6]  = (dsp_strcmp(snap->b_dsp_rx3_src, "VBSTMON") == 0);
    checks[7]  = (dsp_strcmp(snap->t_dsp_rx3_src, "VBSTMON") == 0);
    checks[8]  = (dsp_strcmp(snap->b_pcm_src, "DSP") == 0 ||
                  dsp_strcmp(snap->b_pcm_src, "Zero") == 0);
    checks[9]  = (dsp_strcmp(snap->t_pcm_src, "DSP") == 0 ||
                  dsp_strcmp(snap->t_pcm_src, "Zero") == 0);
    checks[10] = (dsp_strcmp(snap->b_hr_pcm_src, "DSP FS2") == 0);
    checks[11] = (dsp_strcmp(snap->t_hr_pcm_src, "DSP FS2") == 0);

    for (uint32_t i = 0; i < A2H_CS35L43_CHECK_COUNT; i++) {
        if (checks[i]) {
            v.passed_count++;
        } else {
            v.failed_mask |= (1u << i);
            if (v.failed_control[0] == '\0') {
                dsp_strlcpy(v.failed_control, CS35L43_CONTROL_NAMES[i], sizeof(v.failed_control));
            }
        }
    }
    v.ok = (v.passed_count == A2H_CS35L43_CHECK_COUNT);
    if (out) *out = v;
    return v.ok;
}

/* =========================================================================
 * A2DL Lease Record Integrity & Non-Adoption State Machine
 * ========================================================================= */

void a2h_lease_record_sign(a2h_dsp_lease_record_t *rec) {
    if (!rec) return;
    rec->magic = A2H_DSP_LEASE_MAGIC;
    rec->version = A2H_DSP_LEASE_VERSION;
    rec->size = (uint16_t)sizeof(*rec);
    rec->pad0[0] = 0; rec->pad0[1] = 0; rec->pad0[2] = 0;
    rec->reserved = 0;
    size_t body_len = sizeof(*rec) - sizeof(rec->sha256);
    a2h_dsp_sha256((const uint8_t *)rec, body_len, rec->sha256);
}

bool a2h_lease_record_verify(const a2h_dsp_lease_record_t *rec) {
    if (!rec) return false;
    if (rec->magic != A2H_DSP_LEASE_MAGIC) return false;
    if (rec->version != A2H_DSP_LEASE_VERSION) return false;
    if (rec->size != (uint16_t)sizeof(*rec)) return false;
    uint8_t digest[32];
    size_t body_len = sizeof(*rec) - sizeof(rec->sha256);
    a2h_dsp_sha256((const uint8_t *)rec, body_len, digest);
    uint8_t diff = 0;
    for (size_t i = 0; i < 32u; i++) {
        diff |= (uint8_t)(digest[i] ^ rec->sha256[i]);
    }
    return diff == 0;
}

a2h_probe_status_t a2h_lease_evaluate_non_adoption(const a2h_lease_probe_input_t *in,
                                                   a2h_cs35l43_verdict_t *out_iso,
                                                   bool *out_can_clean_stale_lock,
                                                   char *reason,
                                                   size_t reason_cap) {
    if (out_can_clean_stale_lock) *out_can_clean_stale_lock = false;
    if (!in) {
        dsp_strlcpy(reason, "NULL_PROBE_INPUT", reason_cap);
        return A2H_PROBE_IO_ERROR;
    }

    a2h_cs35l43_verdict_t iso;
    a2h_verify_cs35l43_isolation(&in->cs35l43, &iso);
    if (out_iso) *out_iso = iso;

    /* 1. Static hardware preconditions (read-only) */
    if (in->dsp_bypass) {
        dsp_strlcpy(reason, "CS40L26A_DSP_BYPASS_ON", reason_cap);
        return A2H_PROBE_UNSUPPORTED;
    }
    if (!in->bus_4ch_master_dspa_ok) {
        dsp_strlcpy(reason, "TDM_BUS_TOPOLOGY_MISMATCH", reason_cap);
        return A2H_PROBE_UNSUPPORTED;
    }

    /* 2. Non-Adoption: Foreign kernel ELEM_LOCK or non-baseline hardware state */
    if (in->any_foreign_elem_lock) {
        dsp_strlcpy(reason, "BUSY_UNKNOWN_OWNER:foreign_elem_lock", reason_cap);
        return A2H_PROBE_BUSY_FOREIGN;
    }
    if (in->haptics_source != 0u) {
        dsp_strlcpy(reason, "BUSY_UNKNOWN_OWNER:haptics_source_not_off", reason_cap);
        return A2H_PROBE_BUSY_FOREIGN;
    }
    if (in->asp_a2h_slot != 0u || in->ch3_dl3_on != 0u || in->ch4_dl3_on != 0u) {
        dsp_strlcpy(reason, "BUSY_UNKNOWN_OWNER:tdm_slot23_not_baseline", reason_cap);
        return A2H_PROBE_BUSY_FOREIGN;
    }

    /* 3. Non-Adoption: Existing dsp_lease.lock on disk */
    if (in->lock_file_present) {
        if (!in->lock_file_nlink_ok || !in->lock_file_sha_ok) {
            dsp_strlcpy(reason, "BUSY_UNKNOWN_OWNER:corrupt_or_linked_lease_file", reason_cap);
            return A2H_PROBE_BUSY_FOREIGN;
        }
        if (in->lock_same_boot_id) {
            if (in->lock_holder_alive || in->lock_guardian_alive) {
                dsp_strlcpy(reason, "BUSY_UNKNOWN_OWNER:active_lease_holder", reason_cap);
                return A2H_PROBE_BUSY_FOREIGN;
            }
            if (!in->lock_same_owner_token) {
                /* Previous instance died cleanly and all kernel controls are verified baseline */
                /* Per Non-Adoption rule: only allow cleaning if boot_id differs OR verified dead + baseline */
                if (out_can_clean_stale_lock) *out_can_clean_stale_lock = true;
            } else {
                if (out_can_clean_stale_lock) *out_can_clean_stale_lock = true;
            }
        } else {
            /* Rebooted (different boot_id) + hardware verified baseline -> safe to clean stale lock */
            if (out_can_clean_stale_lock) *out_can_clean_stale_lock = true;
        }
    }

    /* 4. Mandatory 12-control CS35L43 SmartPA isolation check */
    if (!iso.ok) {
        dsp_strlcpy(reason, "ISOLATION_FAIL", reason_cap);
        return A2H_PROBE_ISOLATION_FAIL;
    }

    dsp_strlcpy(reason, "OK", reason_cap);
    return A2H_PROBE_OK;
}

/* =========================================================================
 * Self-Test Transient UI Haptic Settle & Failure Diagnostics (Pure Helpers)
 * ========================================================================= */

bool a2h_dsp_test_wait_vibe_idle(a2h_vibe_read_fn read_fn,
                                 a2h_sleep_ms_fn sleep_fn,
                                 void *ctx,
                                 uint32_t max_wait_ms,
                                 uint32_t poll_ms,
                                 uint32_t *out_waited_ms) {
    if (out_waited_ms) *out_waited_ms = 0u;
    if (!read_fn) return true;
    if (poll_ms == 0u) poll_ms = A2H_DSP_TEST_VIBE_POLL_MS;

    uint32_t waited = 0u;
    for (;;) {
        int vibe = read_fn(ctx);
        if (vibe != 1) {
            if (out_waited_ms) *out_waited_ms = waited;
            return true;
        }
        if (waited >= max_wait_ms) {
            if (out_waited_ms) *out_waited_ms = waited;
            return false;
        }
        uint32_t step = max_wait_ms - waited;
        if (step > poll_ms) step = poll_ms;
        if (sleep_fn) sleep_fn(ctx, step);
        waited += step;
    }
}

const char *a2h_dsp_test_failure_message(int write_errno,
                                         bool start_failed,
                                         bool restored_ok,
                                         bool hw_advanced) {
    /* Linux AArch64 errno constants (freestanding-safe, identical on Android arm64) */
    if (write_errno == 125 /* ECANCELED */) {
        return "系统短振短暂抢占马达 (ECANCELED)";
    }
    if (write_errno == 16 /* EBUSY */) {
        return "ALSA 触感通道正被其他进程占用 (EBUSY)";
    }
    if (write_errno == 32 /* EPIPE */) {
        return "TDM 音频缓冲欠载中断 (EPIPE/XRUN)";
    }
    if (write_errno == 13 /* EACCES */ || write_errno == 1 /* EPERM */) {
        return "CS35L43 扬声器隔离校验或权限中断 (EACCES)";
    }
    if (write_errno == 110 /* ETIMEDOUT */) {
        return "TDM PCM 写入超时 (ETIMEDOUT)";
    }
    if (write_errno == 71 /* EPROTO */) {
        return "ALSA PCM 状态协议异常 (EPROTO)";
    }
    if (write_errno == 19 /* ENODEV */) {
        return "未找到可用的 TDM 触感输出设备 (ENODEV)";
    }
    if (start_failed) {
        return "TDM 触感流启动失败";
    }
    if (write_errno != 0) {
        return "TDM PCM 写入失败";
    }
    if (!restored_ok) {
        return "自测结束但 ALSA 混音器基线还原校验未通过";
    }
    if (!hw_advanced) {
        return "PCM 帧已提交但硬件指针 (hw_ptr) 未推进";
    }
    return "";
}
