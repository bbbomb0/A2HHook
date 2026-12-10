/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_FREESTANDING

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "sinks.h"

#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define BITS_PER_LONG_A2H (sizeof(unsigned long) * 8u)
#define TEST_BIT_A2H(bit, arr) (((arr)[(bit) / BITS_PER_LONG_A2H] >> ((bit) % BITS_PER_LONG_A2H)) & 1ul)

#define A2H_OWT_MIN_INTERVAL_NS 40000000ull /* >= 40 ms monotonic pacing (<= 25 Hz I2C rate) */
#define A2H_OWT_PULSE_LEN_MS    44u         /* slight overlap over 40 ms control period */

typedef struct {
    a2h_sink_kind_t    kind;
    int                ev_fd;
    int                vibe_fd;
    char               endpoint[64];
    double             lra_f0_hz;
    bool               active;
    uint32_t           delay_ms;

    /* Strict 2-slot ping-pong using zero-OWT-RAM FF_SINE (BUZZGEN 2..6) with EVIOCRMFF cleanup */
    int                slot_id[2];
    int                slot_idx;
    uint64_t           last_pulse_ns;
    uint64_t           stream_start_ns;

    uint64_t           submitted_frames;
    uint64_t           played_frames;
    int32_t            last_errno;

    a2h_dc_blocker_t   dc_blocker;
    a2h_delay_ring_t   delay_ring;
    a2h_haptic_synth_t synth;
} a2h_owt_sink_t;

static bool discover_cs40l26_input(char *out_path, size_t cap,
                                   bool *out_has_sine, bool *out_has_custom) {
    if (out_has_sine) *out_has_sine = false;
    if (out_has_custom) *out_has_custom = false;

    for (int i = 0; i < 16; i++) {
        char path[64];
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
        if (fd < 0) continue;

        char name[64];
        memset(name, 0, sizeof(name));
        bool match = (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) >= 0 &&
                      strstr(name, "cs40l26") != NULL);
        if (match) {
            unsigned long ff_bits[(FF_MAX / BITS_PER_LONG_A2H) + 2];
            memset(ff_bits, 0, sizeof(ff_bits));
            if (ioctl(fd, EVIOCGBIT(EV_FF, sizeof(ff_bits)), ff_bits) >= 0) {
                bool periodic = TEST_BIT_A2H(FF_PERIODIC, ff_bits) != 0;
                if (out_has_sine)   *out_has_sine   = periodic && (TEST_BIT_A2H(FF_SINE, ff_bits) != 0);
                if (out_has_custom) *out_has_custom = periodic && (TEST_BIT_A2H(FF_CUSTOM, ff_bits) != 0);
            }
            close(fd);
            snprintf(out_path, cap, "%s", path);
            return true;
        }
        close(fd);
    }
    return false;
}

static int read_owt_free_space(void) {
    static const char *const paths[] = {
        "/sys/bus/i2c/drivers/cs40l26/1-0043/input/input3/default/owt_free_space",
        "/sys/bus/i2c/devices/1-0043/input/input3/default/owt_free_space",
        "/sys/devices/platform/soc/13930000.i2c/i2c-1/1-0043/input/input3/default/owt_free_space"
    };
    for (size_t i = 0; i < sizeof(paths) / sizeof(paths[0]); i++) {
        int fd = open(paths[i], O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
        if (fd < 0) continue;
        char buf[32];
        ssize_t n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n > 0) {
            buf[n] = '\0';
            int val = 0;
            if (sscanf(buf, "%d", &val) == 1) return val;
        }
    }
    return 0;
}

static void owt_remove_slot(a2h_owt_sink_t *s, int idx, bool settle_delay) {
    if (!s || s->ev_fd < 0 || idx < 0 || idx > 1) return;
    if (s->slot_id[idx] >= 0) {
        struct input_event stop_ev;
        memset(&stop_ev, 0, sizeof(stop_ev));
        stop_ev.type = EV_FF;
        stop_ev.code = (uint16_t)s->slot_id[idx];
        stop_ev.value = 0;
        (void)write(s->ev_fd, &stop_ev, sizeof(stop_ev));
        if (settle_delay) {
            usleep(4000);
        }
        (void)ioctl(s->ev_fd, EVIOCRMFF, s->slot_id[idx]);
        s->slot_id[idx] = -1;
    }
}

static void owt_cleanup_all_slots(a2h_owt_sink_t *s) {
    owt_remove_slot(s, 0, true);
    owt_remove_slot(s, 1, true);
}

static a2h_probe_status_t owt_probe(a2h_sink_probe_info_t *out) {
    a2h_sink_probe_info_t p;
    memset(&p, 0, sizeof(p));
    p.kind = A2H_SINK_INPUT_FF_OWT;
    p.sample_rate = A2H_DSP_OUTPUT_RATE_HZ;
    p.channels = 2;
    p.period_frames = 1920u; /* 40 ms = 25 Hz control rate */
    p.lra_f0_hz = a2h_read_lra_f0_hz();

    bool has_sine = false, has_custom = false;
    if (!discover_cs40l26_input(p.endpoint, sizeof(p.endpoint), &has_sine, &has_custom)) {
        p.status = A2H_PROBE_UNSUPPORTED;
        snprintf(p.reason, sizeof(p.reason), "cs40l26_input event device not found");
        if (out) *out = p;
        return p.status;
    }
    if (!has_sine) {
        p.status = A2H_PROBE_UNSUPPORTED;
        snprintf(p.reason, sizeof(p.reason), "cs40l26_input lacks FF_SINE BUZZGEN");
        if (out) *out = p;
        return p.status;
    }

    int free_owt = read_owt_free_space();
    p.status = A2H_PROBE_OK;
    snprintf(p.reason, sizeof(p.reason), "OK (TDM-free FF_SINE BUZZGEN: sine=1 custom=%d owt_free=%dB)",
             has_custom ? 1 : 0, free_owt);
    if (out) *out = p;
    return p.status;
}

static int owt_acquire(a2h_sink_t **out, const char *runtime_dir,
                       const uint8_t owner_token[16], uint64_t generation) {
    (void)runtime_dir; (void)owner_token; (void)generation;
    if (!out) return -EINVAL;
    *out = NULL;

    char ep[64];
    bool has_sine = false, has_custom = false;
    if (!discover_cs40l26_input(ep, sizeof(ep), &has_sine, &has_custom) || !has_sine) {
        return -ENODEV;
    }

    int fd = open(ep, O_RDWR | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return -errno;

    a2h_owt_sink_t *s = calloc(1, sizeof(*s));
    if (!s) {
        close(fd);
        return -ENOMEM;
    }
    s->kind = A2H_SINK_INPUT_FF_OWT;
    s->ev_fd = fd;
    s->vibe_fd = a2h_open_vibe_state_fd();
    snprintf(s->endpoint, sizeof(s->endpoint), "%s", ep);
    s->lra_f0_hz = a2h_read_lra_f0_hz();
    s->slot_id[0] = -1;
    s->slot_id[1] = -1;

    a2h_dc_blocker_init(&s->dc_blocker, (double)A2H_DSP_OUTPUT_RATE_HZ);
    a2h_delay_ring_init(&s->delay_ring, 0u);
    a2h_synth_init(&s->synth, s->lra_f0_hz, (double)A2H_DSP_OUTPUT_RATE_HZ);

    *out = (a2h_sink_t *)s;
    return 0;
}

static int owt_start(a2h_sink_t *raw) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s || s->ev_fd < 0) return -EINVAL;
    /* Never write EV_FF concurrently with ASP streaming! */
    int vibe = a2h_read_vibe_state(s->vibe_fd);
    if (vibe == 2) return -EBUSY;
    s->active = true;
    s->last_pulse_ns = 0;
    s->stream_start_ns = a2h_mono_ns();
    s->submitted_frames = 0;
    s->played_frames = 0;
    return 0;
}

/*
 * Safe zero-OWT-RAM FF_SINE (CS40L26A BUZZGEN 2..6) upload & trigger:
 * - Never sends raw custom OWT_PUSH (0x03000008) bytes that can wedge CS40L26A DSP mailbox.
 * - Enforces >= 40 ms real monotonic interval between I2C FF updates.
 * - Keeps previous slot intact until after the new slot starts, avoiding EVIOCRMFF storms.
 */
static int owt_trigger_pulse(a2h_owt_sink_t *s, uint8_t mag, uint16_t period_ms) {
    /* Enforce >= 40 ms real wall-clock pacing so I2C mailbox is never saturated */
    uint64_t now = a2h_mono_ns();
    if (s->last_pulse_ns != 0 && now < s->last_pulse_ns + A2H_OWT_MIN_INTERVAL_NS) {
        uint64_t wait_us = (s->last_pulse_ns + A2H_OWT_MIN_INTERVAL_NS - now) / 1000ull;
        if (wait_us > 0 && wait_us <= 45000ull) {
            usleep((useconds_t)wait_us);
        }
        now = a2h_mono_ns();
    }

    if (mag == 0u) {
        owt_cleanup_all_slots(s);
        s->last_pulse_ns = now;
        return 0;
    }

    /* Check vibe_state: never collide with ASP (2) */
    int vibe = a2h_read_vibe_state(s->vibe_fd);
    if (vibe == 2) return -EBUSY;

    int next_slot = s->slot_idx ^ 1;
    /* Free ONLY the inactive slot before uploading into it (zero active interruption) */
    owt_remove_slot(s, next_slot, false);

    if (period_ms < 4u) period_ms = 4u;
    if (period_ms > 10u) period_ms = 10u;

    struct ff_effect eff;
    memset(&eff, 0, sizeof(eff));
    eff.type = FF_PERIODIC;
    eff.id = -1;
    eff.replay.length = A2H_OWT_PULSE_LEN_MS;
    eff.replay.delay = 0u;
    eff.u.periodic.waveform = FF_SINE;
    eff.u.periodic.period = period_ms;       /* [4..10] ms; 8 ms = 125 Hz near 130 Hz */
    eff.u.periodic.magnitude = (int16_t)mag; /* CS40L26A BUZZGEN [0..255] */

    if (ioctl(s->ev_fd, EVIOCSFF, &eff) != 0 || eff.id < 0) {
        s->last_errno = errno;
        return -errno;
    }

    s->slot_id[next_slot] = eff.id;
    struct input_event play_ev;
    memset(&play_ev, 0, sizeof(play_ev));
    play_ev.type = EV_FF;
    play_ev.code = (uint16_t)eff.id;
    play_ev.value = 1;
    if (write(s->ev_fd, &play_ev, sizeof(play_ev)) != (ssize_t)sizeof(play_ev)) {
        int e = errno;
        owt_remove_slot(s, next_slot, false);
        s->last_errno = e;
        return -e;
    }

    s->slot_idx = next_slot;
    s->last_pulse_ns = a2h_mono_ns();
    return 0;
}

static int owt_write_pcm(a2h_sink_t *raw, const int16_t *pcm, uint32_t frames,
                         uint64_t deadline_mono_ns) {
    (void)deadline_mono_ns;
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s || !pcm || frames == 0u || !s->active) return -EINVAL;

    int16_t stage_a[1440 * 2];
    int16_t stage_b[1440 * 2];
    uint32_t done = 0;

    while (done < frames) {
        uint32_t chunk = frames - done;
        if (chunk > 1440u) chunk = 1440u;

        memcpy(stage_a, pcm + done * 2u, chunk * 2u * sizeof(int16_t));
        a2h_dc_blocker_process_stereo(&s->dc_blocker, stage_a, chunk);
        a2h_delay_ring_process_stereo(&s->delay_ring, stage_a, stage_b, chunk);
        a2h_synth_process_stereo(&s->synth, stage_b, stage_a, chunk);

        uint8_t mag = 0;
        uint16_t period_ms = 8;
        if (a2h_synth_poll_owt_frame(&s->synth, &mag, &period_ms)) {
            int rc = owt_trigger_pulse(s, mag, period_ms);
            if (rc != 0) return rc;
        }

        done += chunk;
        s->submitted_frames += chunk;
        s->played_frames += chunk;

        /* Real-time wall-clock pacing for non-blocking callers (e.g. --dsp-test) */
        if (s->stream_start_ns != 0) {
            uint64_t target_ns = s->stream_start_ns +
                                 (s->submitted_frames * 1000000000ull) / A2H_DSP_OUTPUT_RATE_HZ;
            uint64_t now = a2h_mono_ns();
            if (target_ns > now) {
                uint64_t diff_us = (target_ns - now) / 1000ull;
                if (diff_us > 0 && diff_us <= 45000ull) {
                    usleep((useconds_t)diff_us);
                }
            }
        }
    }
    return (int)done;
}

static int owt_pause_yield(a2h_sink_t *raw, uint64_t *stopped_ns, uint64_t *closed_ns) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s) return -EINVAL;
    s->active = false;
    owt_cleanup_all_slots(s);
    a2h_delay_ring_flush(&s->delay_ring);
    a2h_dc_blocker_reset(&s->dc_blocker);
    a2h_synth_reset(&s->synth);
    uint64_t now = a2h_mono_ns();
    if (stopped_ns) *stopped_ns = now;
    if (closed_ns) *closed_ns = now;
    return 0;
}

static int owt_get_status(a2h_sink_t *raw, a2h_sink_status_t *out) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s || !out) return -EINVAL;
    memset(out, 0, sizeof(*out));
    out->state = s->active ? A2H_SINK_STATE_RUNNING : A2H_SINK_STATE_YIELDED;
    out->submitted_frames = s->submitted_frames;
    out->played_frames = s->played_frames;
    out->appl_ptr = s->submitted_frames;
    out->hw_ptr = s->played_frames;
    out->delay_comp_ms = s->delay_ms;
    out->vibe_state = a2h_read_vibe_state(s->vibe_fd);
    out->last_errno = s->last_errno;
    out->status_mono_ns = a2h_mono_ns();
    return 0;
}

static int owt_set_delay_ms(a2h_sink_t *raw, uint32_t delay_ms) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s) return -EINVAL;
    if (delay_ms > A2H_DSP_MAX_DELAY_MS) delay_ms = A2H_DSP_MAX_DELAY_MS;
    s->delay_ms = delay_ms;
    a2h_delay_ring_set_delay_ms(&s->delay_ring, delay_ms);
    return 0;
}

static int owt_release(a2h_sink_t *raw) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s) return 0;
    s->active = false;
    owt_cleanup_all_slots(s);
    if (s->vibe_fd >= 0) close(s->vibe_fd);
    if (s->ev_fd >= 0) close(s->ev_fd);
    free(s);
    return 0;
}

static int owt_recover_owned(a2h_sink_t *raw) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s) return -EINVAL;
    owt_cleanup_all_slots(s);
    return 0;
}

const char *a2h_owt_sink_get_endpoint(a2h_sink_t *raw) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s || s->kind != A2H_SINK_INPUT_FF_OWT) return "";
    return s->endpoint[0] ? s->endpoint : "/dev/input/event3";
}

void a2h_owt_sink_flush_delay(a2h_sink_t *raw) {
    a2h_owt_sink_t *s = (a2h_owt_sink_t *)raw;
    if (!s || s->kind != A2H_SINK_INPUT_FF_OWT) return;
    a2h_delay_ring_flush(&s->delay_ring);
    a2h_dc_blocker_reset(&s->dc_blocker);
    a2h_synth_reset(&s->synth);
}

/* Android Framework PWLE read-only honest probe (UNSUPPORTED on K80U OS4.0.3.0) */
static a2h_probe_status_t android_pwle_probe(a2h_sink_probe_info_t *out) {
    if (out) {
        memset(out, 0, sizeof(*out));
        out->kind = A2H_SINK_ANDROID_PWLE;
        out->status = A2H_PROBE_UNSUPPORTED;
        out->lra_f0_hz = a2h_read_lra_f0_hz();
        snprintf(out->endpoint, sizeof(out->endpoint), "vibrator_manager");
        snprintf(out->reason, sizeof(out->reason),
                 "UNSUPPORTED (mMaxEnvelopeEffectSize=0, hapticChannelMaxAmplitude=0.0)");
    }
    return A2H_PROBE_UNSUPPORTED;
}

const a2h_sink_ops_t a2h_sink_owt_ff_ops = {
    .kind          = A2H_SINK_INPUT_FF_OWT,
    .name          = "fallback_owt_pwle",
    .probe         = owt_probe,
    .acquire       = owt_acquire,
    .start         = owt_start,
    .write_pcm     = owt_write_pcm,
    .pause_yield   = owt_pause_yield,
    .get_status    = owt_get_status,
    .set_delay_ms  = owt_set_delay_ms,
    .release       = owt_release,
    .recover_owned = owt_recover_owned
};

const a2h_sink_ops_t a2h_sink_android_pwle_ops = {
    .kind          = A2H_SINK_ANDROID_PWLE,
    .name          = "android_pwle",
    .probe         = android_pwle_probe,
    .acquire       = NULL,
    .start         = NULL,
    .write_pcm     = NULL,
    .pause_yield   = NULL,
    .get_status    = NULL,
    .set_delay_ms  = NULL,
    .release       = NULL,
    .recover_owned = NULL
};

#endif /* !A2H_FREESTANDING */
