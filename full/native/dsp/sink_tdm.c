/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_FREESTANDING

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "sinks.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

/* Android kernel headers may omit SNDRV_PCM_TSTAMP_TYPE_MONOTONIC / PVERSION macros */
#ifndef SNDRV_PROTOCOL_VERSION
#define SNDRV_PROTOCOL_VERSION(major, minor, subminor) (((major)<<16)|((minor)<<8)|(subminor))
#endif
#ifndef SNDRV_PCM_TSTAMP_TYPE_MONOTONIC
#define SNDRV_PCM_TSTAMP_TYPE_MONOTONIC 1
#endif

struct a2h_sink {
    a2h_sink_kind_t      kind;
    a2h_alsa_lease_t     lease;
    int                  pcm_fd;
    bool                 hw_configured;
    bool                 prepared;

    unsigned long        boundary;
    uint64_t             base_appl_ptr;
    uint64_t             last_hw_ptr;
    bool                 ptr_initialized;
    uint64_t             submitted_frames;
    uint64_t             played_frames;
    uint32_t             queued_frames;
    uint32_t             xrun_count;
    uint32_t             delay_ms;
    int32_t              last_errno;

    int16_t              last_l;
    int16_t              last_r;
    a2h_dc_blocker_t     dc_blocker;
    a2h_delay_ring_t     delay_ring;
    a2h_haptic_synth_t   synth;
};

static void hw_set_mask(struct snd_pcm_hw_params *p, unsigned param, unsigned bit) {
    struct snd_mask *m = &p->masks[param - SNDRV_PCM_HW_PARAM_FIRST_MASK];
    memset(m, 0, sizeof(*m));
    m->bits[bit / 32u] = 1u << (bit % 32u);
}

static void hw_set_exact(struct snd_pcm_hw_params *p, unsigned param, unsigned val) {
    struct snd_interval *iv = &p->intervals[param - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL];
    iv->min = val;
    iv->max = val;
    iv->integer = 1;
    iv->openmin = 0;
    iv->openmax = 0;
}

static int tdm_close_pcm_and_off(struct a2h_sink *s, bool send_fade_bridge,
                                 uint64_t *stopped_ns, uint64_t *closed_ns) {
    int rc = 0;
    if (s->pcm_fd >= 0) {
        /* G4/G5: Write 2 blocks (480 frames = 10 ms) raised-cosine fade-out bridge before DROP */
        if (send_fade_bridge && s->prepared && (s->last_l != 0 || s->last_r != 0)) {
            struct snd_pcm_status st;
            memset(&st, 0, sizeof(st));
            if (ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_STATUS, &st) == 0 &&
                st.state == SNDRV_PCM_STATE_RUNNING) {
                int16_t bridge[480 * 2];
                a2h_generate_fade_out_bridge(s->last_l, s->last_r, bridge, 480u);
                struct snd_xferi xf;
                memset(&xf, 0, sizeof(xf));
                xf.buf = bridge;
                xf.frames = 480u;
                (void)ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_WRITEI_FRAMES, &xf);
                usleep(6000);
            }
        }

        if (s->prepared) {
            if (ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_DROP) != 0) {
                rc = -errno;
            } else {
                struct snd_pcm_status st;
                memset(&st, 0, sizeof(st));
                if (ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_STATUS, &st) == 0 &&
                    st.state == SNDRV_PCM_STATE_SETUP) {
                    if (stopped_ns) *stopped_ns = a2h_mono_ns();
                } else {
                    rc = -EPROTO;
                }
            }
            s->prepared = false;
        }
        if (s->hw_configured) {
            (void)ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_HW_FREE);
            s->hw_configured = false;
        }
        if (close(s->pcm_fd) == 0) {
            if (closed_ns) *closed_ns = a2h_mono_ns();
        } else if (rc == 0) {
            rc = -errno;
        }
        s->pcm_fd = -1;
    }

    if (s->lease.source_active) {
        int src_rc = a2h_alsa_lease_activate_source(&s->lease, false);
        if (src_rc != 0 && rc == 0) rc = src_rc;
    }

    /* Flush delay ring & state so zero stale audio crosses pause/yield/scope boundary */
    a2h_delay_ring_flush(&s->delay_ring);
    a2h_dc_blocker_reset(&s->dc_blocker);
    a2h_synth_reset(&s->synth);
    s->last_l = 0;
    s->last_r = 0;
    s->queued_frames = 0;
    s->ptr_initialized = false;
    return rc;
}

static a2h_probe_status_t tdm_probe_a2h(a2h_sink_probe_info_t *out) {
    return a2h_alsa_probe_readonly("/data/local/tmp/a2h_v2", A2H_SINK_TDM_A2H_SLOT23, out, NULL);
}

static a2h_probe_status_t tdm_probe_pcm(a2h_sink_probe_info_t *out) {
    return a2h_alsa_probe_readonly("/data/local/tmp/a2h_v2", A2H_SINK_TDM_PCM_SLOT2, out, NULL);
}

static int tdm_acquire_common(a2h_sink_kind_t kind, a2h_sink_t **out,
                              const char *runtime_dir,
                              const uint8_t owner_token[16], uint64_t generation) {
    if (!out) return -EINVAL;
    *out = NULL;
    struct a2h_sink *s = calloc(1, sizeof(*s));
    if (!s) return -ENOMEM;
    s->kind = kind;
    s->pcm_fd = -1;

    a2h_probe_status_t pst = A2H_PROBE_OK;
    char err_buf[128];
    memset(err_buf, 0, sizeof(err_buf));
    int rc = a2h_alsa_lease_acquire(&s->lease, runtime_dir, kind, owner_token,
                                    generation, &pst, err_buf, sizeof(err_buf));
    if (rc != 0) {
        free(s);
        return rc;
    }

    a2h_dc_blocker_init(&s->dc_blocker, (double)A2H_DSP_OUTPUT_RATE_HZ);
    a2h_delay_ring_init(&s->delay_ring, 0u);
    a2h_synth_init(&s->synth, s->lease.lra_f0_hz, (double)A2H_DSP_OUTPUT_RATE_HZ);
    *out = s;
    return 0;
}

static int tdm_acquire_a2h(a2h_sink_t **out, const char *runtime_dir,
                           const uint8_t owner_token[16], uint64_t generation) {
    return tdm_acquire_common(A2H_SINK_TDM_A2H_SLOT23, out, runtime_dir, owner_token, generation);
}

static int tdm_acquire_pcm(a2h_sink_t **out, const char *runtime_dir,
                           const uint8_t owner_token[16], uint64_t generation) {
    return tdm_acquire_common(A2H_SINK_TDM_PCM_SLOT2, out, runtime_dir, owner_token, generation);
}

static int tdm_start(a2h_sink_t *s) {
    if (!s || !s->lease.lease_held) return -EINVAL;
    if (s->pcm_fd >= 0 && s->prepared && s->lease.source_active) return 0;

    /* Verify isolation & lease before opening PCM */
    int ev_rc = a2h_alsa_lease_check_events(&s->lease);
    if (ev_rc != 0) return ev_rc;

    int fd = open(s->lease.pcm_path, O_RDWR | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return -errno;

    struct stat fst;
    struct snd_pcm_info info;
    memset(&info, 0, sizeof(info));
    if (fstat(fd, &fst) != 0 || !S_ISCHR(fst.st_mode) ||
        ioctl(fd, SNDRV_PCM_IOCTL_INFO, &info) != 0 ||
        info.card != s->lease.pcm_card || info.device != (unsigned int)s->lease.pcm_device ||
        info.subdevice != 0 || info.stream != SNDRV_PCM_STREAM_PLAYBACK) {
        close(fd);
        return -ENODEV;
    }

    struct snd_pcm_hw_params hw;
    memset(&hw, 0, sizeof(hw));
    for (size_t i = 0; i < sizeof(hw.masks) / sizeof(hw.masks[0]); i++) {
        memset(&hw.masks[i], 0xFF, sizeof(hw.masks[i]));
    }
    for (size_t i = 0; i < sizeof(hw.intervals) / sizeof(hw.intervals[0]); i++) {
        hw.intervals[i].max = UINT_MAX;
    }
    hw.rmask = UINT_MAX;
    hw_set_mask(&hw, SNDRV_PCM_HW_PARAM_ACCESS, SNDRV_PCM_ACCESS_RW_INTERLEAVED);
    hw_set_mask(&hw, SNDRV_PCM_HW_PARAM_FORMAT, SNDRV_PCM_FORMAT_S16_LE);
    hw_set_mask(&hw, SNDRV_PCM_HW_PARAM_SUBFORMAT, SNDRV_PCM_SUBFORMAT_STD);
    hw_set_exact(&hw, SNDRV_PCM_HW_PARAM_RATE, A2H_DSP_OUTPUT_RATE_HZ);
    hw_set_exact(&hw, SNDRV_PCM_HW_PARAM_CHANNELS, 2u);
    hw_set_exact(&hw, SNDRV_PCM_HW_PARAM_PERIOD_SIZE, A2H_DSP_PERIOD_FRAMES);
    hw_set_exact(&hw, SNDRV_PCM_HW_PARAM_PERIODS, A2H_DSP_BUFFER_FRAMES / A2H_DSP_PERIOD_FRAMES);
    hw_set_exact(&hw, SNDRV_PCM_HW_PARAM_BUFFER_SIZE, A2H_DSP_BUFFER_FRAMES);

    if (ioctl(fd, SNDRV_PCM_IOCTL_HW_REFINE, &hw) != 0 ||
        ioctl(fd, SNDRV_PCM_IOCTL_HW_PARAMS, &hw) != 0) {
        int e = errno;
        close(fd);
        return -e;
    }
    s->pcm_fd = fd;
    s->hw_configured = true;

    /* MANDATORY: Query SNDRV_PCM_IOCTL_PVERSION and set sw.proto >= 2.0.12
     * to enable CLOCK_MONOTONIC timestamps and prevent CLOCK_REALTIME EPROTO 71! */
    int pver = 0;
    if (ioctl(fd, SNDRV_PCM_IOCTL_PVERSION, &pver) != 0 ||
        pver < SNDRV_PROTOCOL_VERSION(2, 0, 12)) {
        pver = SNDRV_PROTOCOL_VERSION(2, 0, 12);
    }

    unsigned long boundary = A2H_DSP_BUFFER_FRAMES;
    while (boundary <= ((unsigned long)LONG_MAX - A2H_DSP_BUFFER_FRAMES) / 2ul) {
        boundary *= 2ul;
    }
    s->boundary = boundary;

    struct snd_pcm_sw_params sw;
    memset(&sw, 0, sizeof(sw));
    sw.tstamp_mode     = SNDRV_PCM_TSTAMP_ENABLE;
    sw.period_step     = 1;
    sw.avail_min       = A2H_DSP_PERIOD_FRAMES;
    sw.start_threshold = A2H_DSP_PREROLL_FRAMES;
    sw.stop_threshold  = A2H_DSP_BUFFER_FRAMES;
    sw.xfer_align      = 1;
    sw.boundary        = boundary;
    sw.proto           = (unsigned int)pver;
    sw.tstamp_type     = SNDRV_PCM_TSTAMP_TYPE_MONOTONIC;

    if (ioctl(fd, SNDRV_PCM_IOCTL_SW_PARAMS, &sw) != 0 ||
        ioctl(fd, SNDRV_PCM_IOCTL_PREPARE) != 0) {
        int e = errno;
        (void)tdm_close_pcm_and_off(s, false, NULL, NULL);
        return -e;
    }
    s->prepared = true;

    /* Snapshot initial PREPARED status baseline */
    struct snd_pcm_status st;
    memset(&st, 0, sizeof(st));
    if (ioctl(fd, SNDRV_PCM_IOCTL_STATUS, &st) == 0) {
        s->base_appl_ptr = (uint64_t)st.appl_ptr;
        s->last_hw_ptr   = (uint64_t)st.hw_ptr;
        s->ptr_initialized = true;
    }
    s->submitted_frames = 0;
    s->played_frames = 0;
    s->queued_frames = 0;

    /* Activate Haptics Source = A2H (or PCM) AFTER PREPARE! */
    int act_rc = a2h_alsa_lease_activate_source(&s->lease, true);
    if (act_rc != 0) {
        (void)tdm_close_pcm_and_off(s, false, NULL, NULL);
        return act_rc;
    }
    return 0;
}

static void update_hw_ledger(struct a2h_sink *s, const struct snd_pcm_status *st) {
    if (!s->ptr_initialized) {
        s->base_appl_ptr = (uint64_t)st->appl_ptr;
        s->last_hw_ptr   = (uint64_t)st->hw_ptr;
        s->ptr_initialized = true;
    } else {
        uint64_t cur_hw = (uint64_t)st->hw_ptr;
        uint64_t delta = (cur_hw >= s->last_hw_ptr)
                             ? (cur_hw - s->last_hw_ptr)
                             : ((uint64_t)s->boundary - s->last_hw_ptr + cur_hw);
        if (s->played_frames + delta <= s->submitted_frames) {
            s->played_frames += delta;
        }
        s->last_hw_ptr = cur_hw;
    }
    if (st->delay >= 0 && (uint64_t)st->delay <= A2H_DSP_BUFFER_FRAMES) {
        s->queued_frames = (uint32_t)st->delay;
    }
}

static int tdm_write_pcm(a2h_sink_t *s, const int16_t *pcm, uint32_t frames,
                         uint64_t deadline_mono_ns) {
    if (!s || !pcm || frames == 0u) return -EINVAL;
    if (s->pcm_fd < 0 || !s->prepared) return -EBADFD;

    if (a2h_alsa_lease_heartbeat(&s->lease) != 0) return -EPIPE;
    int ev_rc = a2h_alsa_lease_check_events(&s->lease);
    if (ev_rc != 0) return ev_rc;

    /* Seamless Path 2 continuity: do NOT abort on transient vibe_state == 1 UI clicks!
     * cs40l26-core.ko natively preempts ASP and auto-resumes in ~1.9 ms while DL3 stays RUNNING.
     * Sustained >=1500 ms vibe_state == 1 is handled by a2h_vibe_watchdog_step() in a2h_dsp.c. */

    /* Process in bounded chunks (<= 1440 stereo frames) through DC blocker + delay ring + optional synth */
    int16_t stage_a[1440 * 2];
    int16_t stage_b[1440 * 2];
    uint32_t total_written = 0;

    while (total_written < frames) {
        uint32_t chunk = frames - total_written;
        if (chunk > 1440u) chunk = 1440u;

        memcpy(stage_a, pcm + total_written * 2u, chunk * 2u * sizeof(int16_t));
        a2h_dc_blocker_process_stereo(&s->dc_blocker, stage_a, chunk);
        a2h_delay_ring_process_stereo(&s->delay_ring, stage_a, stage_b, chunk);

        const int16_t *out_ptr = stage_b;
        if (s->kind == A2H_SINK_TDM_PCM_SLOT2) {
            a2h_synth_process_stereo(&s->synth, stage_b, stage_a, chunk);
            out_ptr = stage_a;
        } else {
            /* VBST-safe soft-limiter ceiling (~-1.9 dBFS) prevents CS40L26A brownout spam at high gain_scale */
            a2h_vbst_soft_limit_stereo(stage_b, chunk);
        }
        s->last_l = out_ptr[(chunk - 1u) * 2u];
        s->last_r = out_ptr[(chunk - 1u) * 2u + 1u];

        uint32_t sent = 0;
        while (sent < chunk) {
            if (deadline_mono_ns != 0 && a2h_mono_ns() >= deadline_mono_ns) {
                return total_written > 0 ? (int)total_written : -ETIMEDOUT;
            }

            struct snd_xferi xf;
            memset(&xf, 0, sizeof(xf));
            xf.buf = (void *)(out_ptr + sent * 2u);
            xf.frames = chunk - sent;

            if (ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_WRITEI_FRAMES, &xf) != 0) {
                int e = errno;
                if (e == EAGAIN || e == EINTR) {
                    usleep(1000);
                    continue;
                }
                if (e == EPIPE) {
                    s->xrun_count++;
                    s->last_errno = EPIPE;
                    return -EPIPE;
                }
                s->last_errno = e;
                return -e;
            }
            if (xf.result < 0) {
                int e = (int)(-xf.result);
                if (e == EAGAIN || e == EINTR) {
                    usleep(1000);
                    continue;
                }
                if (e == EPIPE) {
                    s->xrun_count++;
                    s->last_errno = EPIPE;
                    return -EPIPE;
                }
                s->last_errno = e;
                return -e;
            }
            if (xf.result == 0) {
                usleep(1000);
                continue;
            }
            sent += (uint32_t)xf.result;
            s->submitted_frames += (uint64_t)xf.result;
        }
        total_written += chunk;

        /* Refresh real hardware pointers from SNDRV_PCM_IOCTL_STATUS */
        struct snd_pcm_status st;
        memset(&st, 0, sizeof(st));
        if (ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_STATUS, &st) == 0) {
            if (st.state == SNDRV_PCM_STATE_XRUN) {
                s->xrun_count++;
                s->last_errno = EPIPE;
                return -EPIPE;
            }
            update_hw_ledger(s, &st);
        }
    }

    return (int)total_written;
}

static int tdm_pause_yield(a2h_sink_t *s, uint64_t *stopped_ns, uint64_t *closed_ns) {
    if (!s) return -EINVAL;
    return tdm_close_pcm_and_off(s, true, stopped_ns, closed_ns);
}

static int tdm_get_status(a2h_sink_t *s, a2h_sink_status_t *out) {
    if (!s || !out) return -EINVAL;
    memset(out, 0, sizeof(*out));
    out->delay_comp_ms = s->delay_ms;
    out->xrun_count = s->xrun_count;
    out->submitted_frames = s->submitted_frames;
    out->played_frames = s->played_frames;
    out->queued_frames = s->queued_frames;
    out->vibe_state = a2h_read_vibe_state(s->lease.vibe_fd);
    out->last_errno = s->last_errno;
    out->status_mono_ns = a2h_mono_ns();

    if (s->pcm_fd < 0 || !s->prepared) {
        out->state = s->lease.lease_held ? A2H_SINK_STATE_YIELDED : A2H_SINK_STATE_STOPPED;
        return 0;
    }

    struct snd_pcm_status st;
    memset(&st, 0, sizeof(st));
    if (ioctl(s->pcm_fd, SNDRV_PCM_IOCTL_STATUS, &st) != 0) {
        out->state = A2H_SINK_STATE_FAULT;
        out->last_errno = errno;
        return -errno;
    }

    update_hw_ledger(s, &st);
    out->appl_ptr = (uint64_t)st.appl_ptr;
    out->hw_ptr   = (uint64_t)st.hw_ptr;
    out->submitted_frames = s->submitted_frames;
    out->played_frames    = s->played_frames;
    out->queued_frames    = s->queued_frames;

    switch (st.state) {
        case SNDRV_PCM_STATE_SETUP:    out->state = A2H_SINK_STATE_SETUP;    break;
        case SNDRV_PCM_STATE_PREPARED: out->state = A2H_SINK_STATE_PREPARED; break;
        case SNDRV_PCM_STATE_RUNNING:  out->state = A2H_SINK_STATE_RUNNING;  break;
        case SNDRV_PCM_STATE_XRUN:     out->state = A2H_SINK_STATE_XRUN;     break;
        default:                       out->state = A2H_SINK_STATE_STOPPED;  break;
    }
    return 0;
}

static int tdm_set_delay_ms(a2h_sink_t *s, uint32_t delay_ms) {
    if (!s) return -EINVAL;
    if (delay_ms > A2H_DSP_MAX_DELAY_MS) delay_ms = A2H_DSP_MAX_DELAY_MS;
    s->delay_ms = delay_ms;
    a2h_delay_ring_set_delay_ms(&s->delay_ring, delay_ms);
    return 0;
}

static int tdm_release(a2h_sink_t *s) {
    if (!s) return 0;
    int rc1 = tdm_close_pcm_and_off(s, true, NULL, NULL);
    int rc2 = a2h_alsa_lease_release(&s->lease);
    free(s);
    return rc1 != 0 ? rc1 : rc2;
}

static int tdm_recover_owned(a2h_sink_t *s) {
    if (!s) return -EINVAL;
    return a2h_alsa_lease_recover_owned(&s->lease);
}

bool a2h_tdm_sink_get_l3(a2h_sink_t *s, a2h_dsp_l3_telemetry_t *out_l3) {
    if (!s || !out_l3) return false;
    if (s->kind != A2H_SINK_TDM_A2H_SLOT23 && s->kind != A2H_SINK_TDM_PCM_SLOT2) {
        return false;
    }
    a2h_alsa_lease_fill_l3(&s->lease, out_l3);
    return true;
}

int a2h_tdm_sink_get_ctl_fd(a2h_sink_t *s) {
    if (!s || (s->kind != A2H_SINK_TDM_A2H_SLOT23 && s->kind != A2H_SINK_TDM_PCM_SLOT2)) {
        return -1;
    }
    return s->lease.ctl_fd;
}

int a2h_tdm_sink_get_vibe_fd(a2h_sink_t *s) {
    if (!s || (s->kind != A2H_SINK_TDM_A2H_SLOT23 && s->kind != A2H_SINK_TDM_PCM_SLOT2)) {
        return -1;
    }
    return s->lease.vibe_fd;
}

int a2h_tdm_sink_heartbeat(a2h_sink_t *s) {
    if (!s || (s->kind != A2H_SINK_TDM_A2H_SLOT23 && s->kind != A2H_SINK_TDM_PCM_SLOT2)) {
        return 0;
    }
    return a2h_alsa_lease_heartbeat(&s->lease);
}

int a2h_tdm_sink_check_events(a2h_sink_t *s) {
    if (!s || (s->kind != A2H_SINK_TDM_A2H_SLOT23 && s->kind != A2H_SINK_TDM_PCM_SLOT2)) {
        return 0;
    }
    return a2h_alsa_lease_check_events(&s->lease);
}

const char *a2h_sink_get_endpoint(a2h_sink_t *s) {
    if (!s) return "";
    if (s->kind == A2H_SINK_TDM_A2H_SLOT23 || s->kind == A2H_SINK_TDM_PCM_SLOT2) {
        return s->lease.pcm_path;
    }
    return a2h_owt_sink_get_endpoint(s);
}

void a2h_sink_flush_delay(a2h_sink_t *s) {
    if (!s) return;
    if (s->kind == A2H_SINK_TDM_A2H_SLOT23 || s->kind == A2H_SINK_TDM_PCM_SLOT2) {
        a2h_delay_ring_flush(&s->delay_ring);
        a2h_dc_blocker_reset(&s->dc_blocker);
        a2h_synth_reset(&s->synth);
        s->last_l = 0;
        s->last_r = 0;
    } else if (s->kind == A2H_SINK_INPUT_FF_OWT) {
        a2h_owt_sink_flush_delay(s);
    }
}

const a2h_sink_ops_t a2h_sink_tdm_a2h_ops = {
    .kind          = A2H_SINK_TDM_A2H_SLOT23,
    .name          = "tdm_a2h_slot23",
    .probe         = tdm_probe_a2h,
    .acquire       = tdm_acquire_a2h,
    .start         = tdm_start,
    .write_pcm     = tdm_write_pcm,
    .pause_yield   = tdm_pause_yield,
    .get_status    = tdm_get_status,
    .set_delay_ms  = tdm_set_delay_ms,
    .release       = tdm_release,
    .recover_owned = tdm_recover_owned
};

const a2h_sink_ops_t a2h_sink_tdm_pcm_ops = {
    .kind          = A2H_SINK_TDM_PCM_SLOT2,
    .name          = "fallback_asp_pcm",
    .probe         = tdm_probe_pcm,
    .acquire       = tdm_acquire_pcm,
    .start         = tdm_start,
    .write_pcm     = tdm_write_pcm,
    .pause_yield   = tdm_pause_yield,
    .get_status    = tdm_get_status,
    .set_delay_ms  = tdm_set_delay_ms,
    .release       = tdm_release,
    .recover_owned = tdm_recover_owned
};

#endif /* !A2H_FREESTANDING */
