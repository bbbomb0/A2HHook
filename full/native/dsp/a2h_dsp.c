/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "sinks.h"

#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <poll.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/random.h>
#include <sys/stat.h>
#include <sys/vfs.h>
#include <unistd.h>

#define A2H_DSP_VERSION_STR "3.0.0"

static volatile sig_atomic_t g_stop_requested = 0;

static void on_term_signal(int sig) {
    (void)sig;
    g_stop_requested = 1;
}

static a2h_sink_policy_t parse_sink_policy(const char *s) {
    if (!s || !s[0] || strcmp(s, "auto") == 0) return A2H_SINK_POLICY_AUTO;
    if (strcmp(s, "tdm_a2h") == 0 || strcmp(s, "tdm_a2h_slot23") == 0) return A2H_SINK_POLICY_TDM_A2H;
    if (strcmp(s, "tdm_pcm") == 0 || strcmp(s, "fallback_asp_pcm") == 0) return A2H_SINK_POLICY_TDM_PCM;
    if (strcmp(s, "input_ff") == 0 || strcmp(s, "fallback_owt_pwle") == 0) return A2H_SINK_POLICY_INPUT_FF;
    return A2H_SINK_POLICY_AUTO;
}

/* JSON string escaper for safe single-line UTF-8 stdout events */
static void json_print_escaped(FILE *fp, const char *s) {
    fputc('"', fp);
    if (s) {
        for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
            if (*p == '"' || *p == '\\') {
                fputc('\\', fp);
                fputc((int)*p, fp);
            } else if (*p == '\n') {
                fputs("\\n", fp);
            } else if (*p == '\r') {
                fputs("\\r", fp);
            } else if (*p == '\t') {
                fputs("\\t", fp);
            } else if (*p >= 0x20u && *p != 0x7fu) {
                fputc((int)*p, fp);
            }
        }
    }
    fputc('"', fp);
}

/* =========================================================================
 * Mandatory Anonymous pipefs Verification (CONTRACT_V3_FULL §5.1)
 * NEVER reject st_nlink == 1! Android kernel anonymous pipes have st_nlink==1.
 * ========================================================================= */

static bool verify_anonymous_pipefs(int fd, uint64_t expected_dev, uint64_t expected_ino,
                                    char *err_buf, size_t err_cap) {
    if (fd < 0) {
        snprintf(err_buf, err_cap, "invalid pipe fd");
        return false;
    }
    struct stat st;
    struct statfs fs;
    if (fstat(fd, &st) != 0) {
        snprintf(err_buf, err_cap, "fstat(pipe_fd) failed: errno=%d", errno);
        return false;
    }
    if (fstatfs(fd, &fs) != 0) {
        snprintf(err_buf, err_cap, "fstatfs(pipe_fd) failed: errno=%d", errno);
        return false;
    }
    int fl = fcntl(fd, F_GETFL);
    if (fl < 0) {
        snprintf(err_buf, err_cap, "fcntl(F_GETFL) failed: errno=%d", errno);
        return false;
    }
    if (!S_ISFIFO(st.st_mode)) {
        snprintf(err_buf, err_cap, "pipe_fd is not a FIFO");
        return false;
    }
    if (st.st_uid != 0) {
        snprintf(err_buf, err_cap, "pipe_fd uid=%u != 0", (unsigned)st.st_uid);
        return false;
    }
    if (st.st_nlink > 1) {
        snprintf(err_buf, err_cap, "pipe_fd st_nlink=%lu > 1", (unsigned long)st.st_nlink);
        return false;
    }
    if ((st.st_mode & 0777u) != 0600u) {
        snprintf(err_buf, err_cap, "pipe_fd mode=%04o != 0600", (unsigned)(st.st_mode & 0777u));
        return false;
    }
    if ((unsigned long)fs.f_type != A2H_PIPEFS_MAGIC) {
        snprintf(err_buf, err_cap, "pipe_fd f_type=0x%lx != PIPEFS_MAGIC", (unsigned long)fs.f_type);
        return false;
    }
    if (expected_dev != 0 && (uint64_t)st.st_dev != expected_dev) {
        snprintf(err_buf, err_cap, "pipe_fd st_dev mismatch");
        return false;
    }
    if (expected_ino != 0 && (uint64_t)st.st_ino != expected_ino) {
        snprintf(err_buf, err_cap, "pipe_fd st_ino mismatch");
        return false;
    }
    if ((fl & O_ACCMODE) != O_RDONLY) {
        snprintf(err_buf, err_cap, "pipe_fd not O_RDONLY");
        return false;
    }
    (void)fcntl(fd, F_SETFL, fl | O_NONBLOCK);
    return true;
}

/* =========================================================================
 * Honest Sink Selection & Acquisition (NEVER fall back on BUSY/ISOLATION!)
 * ========================================================================= */

typedef struct {
    const a2h_sink_ops_t *ops;
    a2h_sink_t           *handle;
    a2h_sink_kind_t       kind;
    bool                  fallback_active;
    char                  fallback_reason[128];
    a2h_probe_status_t    last_probe_status;
    char                  last_error_code[40];
    char                  last_error_msg[128];
} active_sink_ctx_t;

static int select_and_acquire_sink(active_sink_ctx_t *ctx,
                                   const char *runtime_dir,
                                   a2h_sink_policy_t policy,
                                   const uint8_t owner_token[16],
                                   uint64_t generation) {
    memset(ctx, 0, sizeof(*ctx));
    const a2h_sink_ops_t *order[3];
    int count = 0;

    switch (policy) {
        case A2H_SINK_POLICY_TDM_A2H:
            order[count++] = &a2h_sink_tdm_a2h_ops;
            break;
        case A2H_SINK_POLICY_TDM_PCM:
            order[count++] = &a2h_sink_tdm_pcm_ops;
            break;
        case A2H_SINK_POLICY_INPUT_FF:
            order[count++] = &a2h_sink_owt_ff_ops;
            break;
        case A2H_SINK_POLICY_AUTO:
        default:
            order[count++] = &a2h_sink_tdm_a2h_ops;
            order[count++] = &a2h_sink_tdm_pcm_ops;
            order[count++] = &a2h_sink_owt_ff_ops;
            break;
    }

    char primary_fail_reason[128] = "";

    for (int i = 0; i < count; i++) {
        const a2h_sink_ops_t *ops = order[i];
        a2h_sink_probe_info_t pinfo;
        a2h_probe_status_t pst = A2H_PROBE_OK;
        if (ops->kind == A2H_SINK_TDM_A2H_SLOT23 || ops->kind == A2H_SINK_TDM_PCM_SLOT2) {
            /* Path 1 -> Path 2 handoff grace window (read-only! NEVER adopts or mutates ALSA):
             * When stock HAL releases Path 1 after pool suppress=1, Haptics Source -> Off
             * can take 50..250 ms. Poll read-only up to 750 ms before failing BUSY_UNKNOWN_OWNER. */
            for (int attempt = 0; attempt < 16 && !g_stop_requested; attempt++) {
                pst = a2h_alsa_probe_readonly(runtime_dir, ops->kind, &pinfo, NULL);
                if (pst != A2H_PROBE_BUSY_FOREIGN) break;
                if (strstr(pinfo.reason, "haptics_source_not_off") == NULL &&
                    strstr(pinfo.reason, "tdm_slot23_not_baseline") == NULL) {
                    break;
                }
                if (attempt < 15) usleep(50000);
            }
        } else {
            pst = ops->probe(&pinfo);
        }

        ctx->last_probe_status = pst;
        if (pst == A2H_PROBE_BUSY_FOREIGN) {
            /* Non-Adoption hard stop: NEVER silently fall back when another owner holds ALSA! */
            snprintf(ctx->last_error_code, sizeof(ctx->last_error_code), "BUSY_UNKNOWN_OWNER");
            snprintf(ctx->last_error_msg, sizeof(ctx->last_error_msg), "%s", pinfo.reason);
            return -EBUSY;
        }
        if (pst == A2H_PROBE_ISOLATION_FAIL) {
            /* Safety hard stop: NEVER silently fall back on CS35L43 speaker isolation failure! */
            snprintf(ctx->last_error_code, sizeof(ctx->last_error_code), "ISOLATION_FAIL");
            snprintf(ctx->last_error_msg, sizeof(ctx->last_error_msg), "%s", pinfo.reason);
            return -EACCES;
        }
        if (pst != A2H_PROBE_OK) {
            if (i == 0) snprintf(primary_fail_reason, sizeof(primary_fail_reason), "%s", pinfo.reason);
            continue;
        }

        a2h_sink_t *h = NULL;
        int rc = ops->acquire(&h, runtime_dir, owner_token, generation);
        if (rc == 0 && h != NULL) {
            ctx->ops = ops;
            ctx->handle = h;
            ctx->kind = ops->kind;
            ctx->fallback_active = (ops->kind != A2H_SINK_TDM_A2H_SLOT23);
            if (ctx->fallback_active) {
                if (primary_fail_reason[0] != '\0') {
                    snprintf(ctx->fallback_reason, sizeof(ctx->fallback_reason),
                             "primary_blocked:%s", primary_fail_reason);
                } else if (policy != A2H_SINK_POLICY_AUTO) {
                    snprintf(ctx->fallback_reason, sizeof(ctx->fallback_reason),
                             "explicit_policy:%s", ops->name);
                }
            }
            return 0;
        }
        if (rc == -EBUSY) {
            snprintf(ctx->last_error_code, sizeof(ctx->last_error_code), "BUSY_UNKNOWN_OWNER");
            snprintf(ctx->last_error_msg, sizeof(ctx->last_error_msg), "acquire returned EBUSY");
            return -EBUSY;
        }
        if (i == 0) {
            snprintf(primary_fail_reason, sizeof(primary_fail_reason), "acquire_err_%d", -rc);
        }
    }

    snprintf(ctx->last_error_code, sizeof(ctx->last_error_code), "IO_ERROR");
    snprintf(ctx->last_error_msg, sizeof(ctx->last_error_msg),
             "%s", primary_fail_reason[0] ? primary_fail_reason : "no_supported_sink");
    return -ENODEV;
}

/* =========================================================================
 * Mode 1: --probe-only (Pure Read-Only JSON Output, Zero ALSA Writes!)
 * ========================================================================= */

static int run_probe_only(const char *runtime_dir) {
    a2h_sink_probe_info_t p_a2h, p_pcm, p_owt, p_pwle;
    a2h_dsp_l3_telemetry_t l3;

    a2h_alsa_probe_readonly(runtime_dir, A2H_SINK_TDM_A2H_SLOT23, &p_a2h, &l3);
    a2h_alsa_probe_readonly(runtime_dir, A2H_SINK_TDM_PCM_SLOT2, &p_pcm, NULL);
    a2h_sink_owt_ff_ops.probe(&p_owt);
    a2h_sink_android_pwle_ops.probe(&p_pwle);

    int vfd = a2h_open_vibe_state_fd();
    int vibe = a2h_read_vibe_state(vfd);
    if (vfd >= 0) close(vfd);

    printf("{\"ok\":true,\"version\":\"%s\",\"lra_f0_hz\":%.2f,\"dsp_bypass\":%s,\"vibe_state\":%d,",
           A2H_DSP_VERSION_STR, p_a2h.lra_f0_hz, p_a2h.dsp_bypass ? "true" : "false", vibe);

    printf("\"l3\":{\"lease_held\":%s,\"lease_owner\":", l3.lease_held ? "true" : "false");
    json_print_escaped(stdout, l3.lease_owner);
    printf(",\"lease_generation\":%llu,\"busy_foreign\":%s,\"haptics_source\":",
           (unsigned long long)l3.lease_generation, l3.busy_foreign ? "true" : "false");
    json_print_escaped(stdout, l3.haptics_source);
    printf(",\"asp_a2h_slot\":");
    json_print_escaped(stdout, l3.asp_a2h_slot);
    printf(",\"asp_pcm_slot\":");
    json_print_escaped(stdout, l3.asp_pcm_slot);
    printf(",\"dl3_ch3_on\":%s,\"dl3_ch4_on\":%s,\"cs35l43_isolation_ok\":%s,"
           "\"cs35l43_checks_passed\":%u,\"cs35l43_checks_total\":%u,\"cs35l43_failed_control\":",
           l3.dl3_ch3_on ? "true" : "false",
           l3.dl3_ch4_on ? "true" : "false",
           l3.cs35l43_isolation_ok ? "true" : "false",
           l3.cs35l43_checks_passed, l3.cs35l43_checks_total);
    json_print_escaped(stdout, l3.cs35l43_failed_control);
    printf("},\"sinks\":[");

    const a2h_sink_probe_info_t *arr[4] = { &p_a2h, &p_pcm, &p_owt, &p_pwle };
    for (int i = 0; i < 4; i++) {
        if (i > 0) putchar(',');
        printf("{\"sink\":");
        json_print_escaped(stdout, a2h_sink_kind_name(arr[i]->kind));
        printf(",\"status\":");
        json_print_escaped(stdout, a2h_probe_status_name(arr[i]->status));
        printf(",\"endpoint\":");
        json_print_escaped(stdout, arr[i]->endpoint);
        printf(",\"reason\":");
        json_print_escaped(stdout, arr[i]->reason);
        putchar('}');
    }
    printf("]}\n");
    fflush(stdout);
    return 0;
}

/* =========================================================================
 * Mode 2: --dsp-test (Bounded Hardware Self-Test at Dynamic f0_stored)
 * ========================================================================= */

typedef struct {
    int vibe_fd;
} dsp_test_vibe_ctx_t;

static int dsp_test_read_vibe_cb(void *ctx) {
    if (g_stop_requested) return 0;
    const dsp_test_vibe_ctx_t *vc = (const dsp_test_vibe_ctx_t *)ctx;
    if (!vc || vc->vibe_fd < 0) return -1;
    return a2h_read_vibe_state(vc->vibe_fd);
}

static void dsp_test_sleep_ms_cb(void *ctx, uint32_t ms) {
    (void)ctx;
    if (ms > 0u && !g_stop_requested) {
        usleep(ms * 1000u);
    }
}

typedef struct {
    double            f0_hz;
    uint32_t          written_total;
    uint64_t          initial_hw;
    bool              hw_captured;
    int               max_vibe_state;
    int               write_err;
    int               start_err;
    a2h_sink_status_t final_st;
} dsp_test_burst_result_t;

static int prepare_dsp_test_lease(active_sink_ctx_t *ctx,
                                  const char *runtime_dir,
                                  a2h_sink_policy_t policy,
                                  int *out_vfd,
                                  int *out_own_vfd) {
    a2h_apply_rt_tuning();

    uint8_t token[16];
    if (getrandom(token, sizeof(token), 0) != (ssize_t)sizeof(token)) {
        memset(token, 0x5A, sizeof(token));
    }

    int rc = select_and_acquire_sink(ctx, runtime_dir, policy, token, 1ull);
    if (rc != 0) {
        const char *msg = ctx->last_error_msg[0] ? ctx->last_error_msg : "无法获取 DSP 硬件触感租约";
        printf("{\"ok\":false,\"code\":");
        json_print_escaped(stdout, ctx->last_error_code);
        printf(",\"message\":");
        json_print_escaped(stdout, msg);
        printf("}\n");
        fflush(stdout);
        return -1;
    }

    *out_own_vfd = -1;
    int vfd = a2h_tdm_sink_get_vibe_fd(ctx->handle);
    if (vfd < 0) {
        *out_own_vfd = a2h_open_vibe_state_fd();
        vfd = *out_own_vfd;
    }
    *out_vfd = vfd;
    return 0;
}

static void render_dsp_test_burst(active_sink_ctx_t *ctx,
                                  int duration_ms,
                                  dsp_test_vibe_ctx_t *vibe_ctx,
                                  dsp_test_burst_result_t *res) {
    memset(res, 0, sizeof(*res));
    res->f0_hz = a2h_read_lra_f0_hz();
    res->max_vibe_state = -1;

    uint32_t total_frames = (uint32_t)duration_ms * (A2H_DSP_OUTPUT_RATE_HZ / 1000u);
    int16_t chunk_buf[240 * 2];
    const double two_pi_f0_over_fs = 2.0 * 3.14159265358979323846 * res->f0_hz / (double)A2H_DSP_OUTPUT_RATE_HZ;
    const uint32_t ramp = 240u;

    /* Bounded retry loop: at most 1 retry if a transient system haptic (-ECANCELED) arrives mid-test */
    for (uint32_t attempt = 0; attempt <= A2H_DSP_TEST_MAX_RETRIES && !g_stop_requested; attempt++) {
        res->written_total = 0;
        res->initial_hw = 0;
        res->hw_captured = false;
        res->max_vibe_state = -1;
        res->write_err = 0;
        res->start_err = 0;

        int rc = ctx->ops->start(ctx->handle);
        if (rc != 0) {
            res->start_err = -rc;
            if (res->start_err == ECANCELED && attempt < A2H_DSP_TEST_MAX_RETRIES && !g_stop_requested) {
                (void)a2h_dsp_test_wait_vibe_idle(dsp_test_read_vibe_cb, dsp_test_sleep_ms_cb, vibe_ctx,
                                                  A2H_DSP_TEST_RETRY_WAIT_MS, A2H_DSP_TEST_VIBE_POLL_MS, NULL);
                continue;
            }
            break;
        }

        while (res->written_total < total_frames && !g_stop_requested) {
            uint32_t n = total_frames - res->written_total;
            if (n > 240u) n = 240u;

            for (uint32_t i = 0; i < n; i++) {
                uint32_t idx = res->written_total + i;
                double env = 1.0;
                if (idx < ramp) env = 0.5 * (1.0 - cos(3.14159265358979323846 * (double)idx / (double)ramp));
                else if (idx + ramp > total_frames) {
                    uint32_t rem = total_frames - idx;
                    env = 0.5 * (1.0 - cos(3.14159265358979323846 * (double)rem / (double)ramp));
                }
                /* Safe moderate amplitude (0.55 FS) to produce clear tactile pulse without clipping */
                int16_t s = (int16_t)(sin((double)idx * two_pi_f0_over_fs) * env * 18000.0);
                chunk_buf[i * 2u] = s;
                chunk_buf[i * 2u + 1u] = s;
            }

            uint64_t deadline = a2h_mono_ns() + 250000000ull;
            int wr = ctx->ops->write_pcm(ctx->handle, chunk_buf, n, deadline);
            if (wr < 0) {
                res->write_err = -wr;
                break;
            }
            res->written_total += (uint32_t)wr;

            a2h_sink_status_t st;
            if (ctx->ops->get_status(ctx->handle, &st) == 0) {
                if (!res->hw_captured && st.state == A2H_SINK_STATE_RUNNING) {
                    res->initial_hw = st.hw_ptr;
                    res->hw_captured = true;
                }
                if (st.vibe_state > res->max_vibe_state) res->max_vibe_state = st.vibe_state;
            }
        }

        memset(&res->final_st, 0, sizeof(res->final_st));
        (void)ctx->ops->get_status(ctx->handle, &res->final_st);

        if (res->write_err == ECANCELED && attempt < A2H_DSP_TEST_MAX_RETRIES && !g_stop_requested) {
            /* Yield PCM cleanly while transient UI click finishes (<= 350 ms), then retry once */
            (void)ctx->ops->pause_yield(ctx->handle, NULL, NULL);
            (void)a2h_dsp_test_wait_vibe_idle(dsp_test_read_vibe_cb, dsp_test_sleep_ms_cb, vibe_ctx,
                                              A2H_DSP_TEST_RETRY_WAIT_MS, A2H_DSP_TEST_VIBE_POLL_MS, NULL);
            continue;
        }
        break;
    }
}

static int emit_dsp_test_report(const active_sink_ctx_t *ctx,
                                const char *runtime_dir,
                                int duration_ms,
                                int rel_rc,
                                const dsp_test_burst_result_t *res) {
    a2h_dsp_l3_telemetry_t post_l3;
    a2h_sink_probe_info_t post_p;
    a2h_alsa_probe_readonly(runtime_dir, A2H_SINK_TDM_A2H_SLOT23, &post_p, &post_l3);
    bool restored_ok = (rel_rc == 0) &&
                       (strcmp(post_l3.haptics_source, "Off") == 0) &&
                       (strcmp(post_l3.asp_a2h_slot, "0") == 0) &&
                       !post_l3.dl3_ch3_on && !post_l3.dl3_ch4_on &&
                       post_l3.cs35l43_isolation_ok;

    bool hw_advanced = (res->final_st.played_frames > 0) ||
                       (res->hw_captured && res->final_st.hw_ptr > res->initial_hw);
    bool ok = (res->write_err == 0) && restored_ok && (res->written_total > 0) && hw_advanced;

    char msg_buf[192] = "";
    if (!ok) {
        const char *base_msg = a2h_dsp_test_failure_message(res->write_err, false, restored_ok, hw_advanced);
        if (res->write_err != 0 && strchr(base_msg, '(') == NULL) {
            snprintf(msg_buf, sizeof(msg_buf), "%s (errno=%d)", base_msg, res->write_err);
        } else if (base_msg[0] != '\0') {
            snprintf(msg_buf, sizeof(msg_buf), "%s", base_msg);
        } else if (res->written_total == 0) {
            snprintf(msg_buf, sizeof(msg_buf), "未写入任何 PCM 自测帧");
        } else {
            snprintf(msg_buf, sizeof(msg_buf), "TDM 硬件自测未通过");
        }
    }

    printf("{\"ok\":%s,\"sink\":", ok ? "true" : "false");
    json_print_escaped(stdout, a2h_sink_kind_name(ctx->kind));
    printf(",\"fallback_active\":%s,\"fallback_reason\":", ctx->fallback_active ? "true" : "false");
    json_print_escaped(stdout, ctx->fallback_reason);
    printf(",\"f0_hz\":%.2f,\"duration_ms\":%d,\"submitted_frames\":%llu,"
           "\"played_frames\":%llu,\"appl_ptr\":%llu,\"hw_ptr\":%llu,"
           "\"hw_advanced\":%s,\"xrun_count\":%u,\"max_vibe_state\":%d,"
           "\"pcm_state\":",
           res->f0_hz, duration_ms,
           (unsigned long long)res->final_st.submitted_frames,
           (unsigned long long)res->final_st.played_frames,
           (unsigned long long)res->final_st.appl_ptr,
           (unsigned long long)res->final_st.hw_ptr,
           hw_advanced ? "true" : "false",
           res->final_st.xrun_count, res->max_vibe_state);
    json_print_escaped(stdout, a2h_sink_state_name(res->final_st.state));
    printf(",\"alsa_restored\":%s,\"write_errno\":%d",
           restored_ok ? "true" : "false", res->write_err);
    if (!ok) {
        printf(",\"message\":");
        json_print_escaped(stdout, msg_buf);
    }
    printf("}\n");
    fflush(stdout);
    return ok ? 0 : 1;
}

static int run_dsp_test(const char *runtime_dir, a2h_sink_policy_t policy, int duration_ms) {
    if (duration_ms < 100) duration_ms = 100;
    if (duration_ms > 1500) duration_ms = 1500;

    active_sink_ctx_t ctx;
    int vfd = -1, own_vfd = -1;
    if (prepare_dsp_test_lease(&ctx, runtime_dir, policy, &vfd, &own_vfd) != 0) {
        return 1;
    }

    dsp_test_vibe_ctx_t vibe_ctx = { .vibe_fd = vfd };
    /* Pre-start settle: wait cleanly up to 400 ms if a brief UI touch click (vibe_state==1) is active. */
    (void)a2h_dsp_test_wait_vibe_idle(dsp_test_read_vibe_cb, dsp_test_sleep_ms_cb, &vibe_ctx,
                                      A2H_DSP_TEST_PRE_WAIT_MS, A2H_DSP_TEST_VIBE_POLL_MS, NULL);

    dsp_test_burst_result_t res;
    render_dsp_test_burst(&ctx, duration_ms, &vibe_ctx, &res);

    if (own_vfd >= 0) close(own_vfd);

    if (res.start_err != 0) {
        (void)ctx.ops->release(ctx.handle);
        char smsg[160];
        const char *base_msg = a2h_dsp_test_failure_message(res.start_err, true, false, false);
        if (strchr(base_msg, '(') != NULL) {
            snprintf(smsg, sizeof(smsg), "%s", base_msg);
        } else {
            snprintf(smsg, sizeof(smsg), "%s (errno=%d)", base_msg, res.start_err);
        }
        printf("{\"ok\":false,\"sink\":");
        json_print_escaped(stdout, a2h_sink_kind_name(ctx.kind));
        printf(",\"code\":\"START_FAILED\",\"errno\":%d,\"write_errno\":%d,\"message\":",
               res.start_err, res.start_err);
        json_print_escaped(stdout, smsg);
        printf("}\n");
        fflush(stdout);
        return 1;
    }

    int rel_rc = ctx.ops->release(ctx.handle);
    return emit_dsp_test_report(&ctx, runtime_dir, duration_ms, rel_rc, &res);
}

/* =========================================================================
 * Mode 3: Daemon Worker (stdin control + anonymous pipefs A2FP reader)
 * ========================================================================= */

static void emit_dsp_error(const char *code, const char *msg) {
    printf("{\"event\":\"dsp_error\",\"code\":");
    json_print_escaped(stdout, code);
    printf(",\"message\":");
    json_print_escaped(stdout, msg);
    printf("}\n");
    fflush(stdout);
}

static void emit_scope_parked(uint64_t scope_gen) {
    printf("{\"event\":\"scope_parked\",\"scope_gen\":%llu}\n",
           (unsigned long long)scope_gen);
    fflush(stdout);
}

static void emit_dsp_status(active_sink_ctx_t *ctx, const char *runtime_dir,
                            uint32_t delay_ms) {
    a2h_dsp_l3_telemetry_t l3;
    memset(&l3, 0, sizeof(l3));
    l3.dsp_pid = (int32_t)getpid();
    l3.cs35l43_checks_total = A2H_CS35L43_CHECK_COUNT;
    snprintf(l3.lease_owner, sizeof(l3.lease_owner), "none");
    snprintf(l3.haptics_source, sizeof(l3.haptics_source), "Off");
    snprintf(l3.asp_a2h_slot, sizeof(l3.asp_a2h_slot), "0");
    snprintf(l3.asp_pcm_slot, sizeof(l3.asp_pcm_slot), "2");

    a2h_sink_status_t st;
    memset(&st, 0, sizeof(st));
    st.state = A2H_SINK_STATE_STOPPED;
    st.delay_comp_ms = delay_ms;
    st.vibe_state = -1;
    st.status_mono_ns = a2h_mono_ns();

    const char *ep = "";
    if (ctx->handle && ctx->ops) {
        if (!a2h_tdm_sink_get_l3(ctx->handle, &l3)) {
            a2h_sink_probe_info_t tmp;
            a2h_alsa_probe_readonly(runtime_dir, A2H_SINK_TDM_A2H_SLOT23, &tmp, &l3);
        }
        (void)ctx->ops->get_status(ctx->handle, &st);
        ep = a2h_sink_get_endpoint(ctx->handle);
    }

    printf("{\"event\":\"dsp_status\",\"l3\":{\"dsp_connected\":true,\"dsp_pid\":%d,"
           "\"guardian_pid\":%d,\"lease_held\":%s,\"lease_owner\":",
           l3.dsp_pid, l3.guardian_pid, l3.lease_held ? "true" : "false");
    json_print_escaped(stdout, l3.lease_owner);
    printf(",\"lease_generation\":%llu,\"busy_foreign\":%s,\"haptics_source\":",
           (unsigned long long)l3.lease_generation, l3.busy_foreign ? "true" : "false");
    json_print_escaped(stdout, l3.haptics_source);
    printf(",\"asp_a2h_slot\":");
    json_print_escaped(stdout, l3.asp_a2h_slot);
    printf(",\"asp_pcm_slot\":");
    json_print_escaped(stdout, l3.asp_pcm_slot);
    printf(",\"dl3_ch3_on\":%s,\"dl3_ch4_on\":%s,\"cs35l43_isolation_ok\":%s,"
           "\"cs35l43_checks_passed\":%u,\"cs35l43_checks_total\":%u,\"cs35l43_failed_control\":",
           l3.dl3_ch3_on ? "true" : "false",
           l3.dl3_ch4_on ? "true" : "false",
           l3.cs35l43_isolation_ok ? "true" : "false",
           l3.cs35l43_checks_passed, l3.cs35l43_checks_total);
    json_print_escaped(stdout, l3.cs35l43_failed_control);

    printf("},\"l4\":{\"active_sink\":");
    json_print_escaped(stdout, ctx->handle ? a2h_sink_kind_name(ctx->kind) : "none");
    printf(",\"fallback_active\":%s,\"fallback_reason\":", ctx->fallback_active ? "true" : "false");
    json_print_escaped(stdout, ctx->fallback_reason);
    printf(",\"pcm_device\":");
    json_print_escaped(stdout, ep);
    printf(",\"pcm_state\":");
    json_print_escaped(stdout, a2h_sink_state_name(st.state));
    printf(",\"appl_ptr\":%llu,\"hw_ptr\":%llu,\"submitted_frames\":%llu,"
           "\"played_frames\":%llu,\"queued_frames\":%u,\"xrun_count\":%u,"
           "\"delay_comp_ms\":%u,\"vibe_state\":%d,\"observed_at_ms\":%llu}}\n",
           (unsigned long long)st.appl_ptr,
           (unsigned long long)st.hw_ptr,
           (unsigned long long)st.submitted_frames,
           (unsigned long long)st.played_frames,
           st.queued_frames, st.xrun_count,
           st.delay_comp_ms, st.vibe_state,
           (unsigned long long)(st.status_mono_ns / 1000000ull));
    fflush(stdout);
}

/* Framed pipe reader state (ZERO FIONREAD/4!) */
typedef struct {
    uint8_t  buf[A2FP_MAX_PACKET_BYTES * 2u];
    size_t   len;
} pipe_framer_t;

static int run_worker(const char *runtime_dir, int pipe_fd,
                      uint64_t pipe_dev, uint64_t pipe_ino,
                      a2h_sink_policy_t default_policy) {
    char err[128];
    if (!verify_anonymous_pipefs(pipe_fd, pipe_dev, pipe_ino, err, sizeof(err))) {
        emit_dsp_error("IO_ERROR", err);
        return 2;
    }

    int st_fl = fcntl(STDIN_FILENO, F_GETFL);
    if (st_fl >= 0) (void)fcntl(STDIN_FILENO, F_SETFL, st_fl | O_NONBLOCK);

    a2h_apply_rt_tuning();

    uint8_t owner_token[16];
    if (getrandom(owner_token, sizeof(owner_token), 0) != (ssize_t)sizeof(owner_token)) {
        memset(owner_token, 0xA2, sizeof(owner_token));
    }

    active_sink_ctx_t sink;
    memset(&sink, 0, sizeof(sink));

    a2h_polyphase_upsampler_t upsampler;
    a2h_upsampler_reset(&upsampler);

    a2h_gain_ramp_t gain_ramp;
    a2h_gain_ramp_init(&gain_ramp, true, 1.0f);

    a2h_scope_state_t scope_st;
    a2h_scope_state_init(&scope_st, 0ull);

    uint64_t lease_gen = 0;
    uint32_t delay_ms = 0;
    bool armed = false;
    bool pcm_started = false;
    bool host_yielded = false;
    bool vibe_yielded = false;
    bool boundary_yielded = false;
    a2h_vibe_watchdog_t vibe_wd;
    a2h_vibe_watchdog_reset(&vibe_wd);
    bool pipe_eof = false;
    bool cur_follow_volume = true;
    unsigned cur_gain_scale_milli = 1000u;
    uint64_t xrun_window_ms = 0;
    uint32_t xrun_recent = 0;
    uint64_t last_status_ms = 0;

    char stdin_buf[1024];
    size_t stdin_len = 0;
    pipe_framer_t framer;
    memset(&framer, 0, sizeof(framer));

    int16_t upsampled_stereo[A2FP_MAX_PCM_FRAMES * 3u * 2u];

    emit_dsp_status(&sink, runtime_dir, delay_ms);

    while (!g_stop_requested) {
        struct pollfd pfds[4];
        int nfds = 0;
        int idx_stdin = -1, idx_pipe = -1, idx_vibe = -1, idx_ctl = -1;

        idx_stdin = nfds;
        pfds[nfds].fd = STDIN_FILENO;
        pfds[nfds].events = POLLIN;
        pfds[nfds].revents = 0;
        nfds++;

        if (!pipe_eof) {
            idx_pipe = nfds;
            pfds[nfds].fd = pipe_fd;
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }

        int vfd = sink.handle ? a2h_tdm_sink_get_vibe_fd(sink.handle) : -1;
        if (vfd >= 0) {
            idx_vibe = nfds;
            pfds[nfds].fd = vfd;
            pfds[nfds].events = POLLPRI | POLLERR;
            pfds[nfds].revents = 0;
            nfds++;
        }

        int cfd = sink.handle ? a2h_tdm_sink_get_ctl_fd(sink.handle) : -1;
        if (cfd >= 0) {
            idx_ctl = nfds;
            pfds[nfds].fd = cfd;
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }

        int timeout_ms = armed ? 50 : 250;
        int pr = poll(pfds, (nfds_t)nfds, timeout_ms);
        if (pr < 0 && errno == EINTR) continue;
        if (pr < 0) break;

        /* 1. Handle stdin control lines (EOF -> immediate rollback & exit!) */
        if (idx_stdin >= 0 && (pfds[idx_stdin].revents & (POLLIN | POLLHUP | POLLERR))) {
            if (stdin_len + 1u >= sizeof(stdin_buf)) {
                stdin_len = 0;
            }
            ssize_t r = read(STDIN_FILENO, stdin_buf + stdin_len, sizeof(stdin_buf) - 1 - stdin_len);
            if (r == 0 || (r < 0 && errno != EAGAIN && errno != EINTR)) {
                /* Parent a2hd closed stdin or died -> immediate clean rollback & exit */
                break;
            }
            if (r > 0) {
                stdin_len += (size_t)r;
                stdin_buf[stdin_len] = '\0';
                char *line_start = stdin_buf;
                char *nl = NULL;
                while ((nl = strchr(line_start, '\n')) != NULL) {
                    *nl = '\0';
                    if (nl > line_start && nl[-1] == '\r') nl[-1] = '\0';

                    char cmd[32] = "";
                    if (sscanf(line_start, "%31s", cmd) == 1) {
                        if (strcmp(cmd, "shutdown") == 0) {
                            g_stop_requested = 1;
                            break;
                        } else if (strcmp(cmd, "release") == 0) {
                            if (sink.handle && sink.ops) {
                                (void)sink.ops->release(sink.handle);
                                memset(&sink, 0, sizeof(sink));
                            }
                            armed = false;
                            pcm_started = false;
                            host_yielded = false;
                            vibe_yielded = false;
                            boundary_yielded = false;
                            a2h_vibe_watchdog_reset(&vibe_wd);
                            a2h_upsampler_reset(&upsampler);
                            emit_dsp_status(&sink, runtime_dir, delay_ms);
                        } else if (strcmp(cmd, "yield") == 0) {
                            char reason[32] = "";
                            sscanf(line_start + 5, "%31s", reason);
                            if (strcmp(reason, "release") == 0) {
                                if (sink.handle && sink.ops) {
                                    (void)sink.ops->release(sink.handle);
                                    memset(&sink, 0, sizeof(sink));
                                }
                                armed = false;
                                pcm_started = false;
                                host_yielded = false;
                                vibe_yielded = false;
                                boundary_yielded = false;
                                a2h_vibe_watchdog_reset(&vibe_wd);
                            } else if (sink.handle && sink.ops) {
                                /* Host Pause Gate: strictly sticky until explicit resume/arm/release! */
                                host_yielded = true;
                                if (pcm_started) {
                                    (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                                    pcm_started = false;
                                }
                            }
                            a2h_upsampler_reset(&upsampler);
                            a2h_gain_ramp_reset_fade_in(&gain_ramp);
                            emit_dsp_status(&sink, runtime_dir, delay_ms);
                        } else if (strcmp(cmd, "resume") == 0) {
                            unsigned long long sg = 0;
                            if (sscanf(line_start + 6, "%llu", &sg) == 1 && sg > 0) {
                                scope_st.active_scope_gen = (uint64_t)sg;
                                scope_st.parked_for_scope = false;
                            }
                            host_yielded = false;
                            boundary_yielded = false;
                            a2h_vibe_watchdog_reset(&vibe_wd);
                            vibe_yielded = false;
                            if (armed && sink.handle && sink.ops && !pcm_started &&
                                !scope_st.parked_for_scope) {
                                bool is_tdm = (sink.kind == A2H_SINK_TDM_A2H_SLOT23 ||
                                               sink.kind == A2H_SINK_TDM_PCM_SLOT2);
                                int cur_vfd = a2h_tdm_sink_get_vibe_fd(sink.handle);
                                int cur_vibe = (cur_vfd >= 0) ? a2h_read_vibe_state(cur_vfd) : 0;
                                if (!is_tdm && cur_vibe == 1) {
                                    vibe_yielded = true;
                                    vibe_wd.vibe_yielded = true;
                                } else {
                                    a2h_upsampler_reset(&upsampler);
                                    a2h_gain_ramp_reset_fade_in(&gain_ramp);
                                    if (sink.ops->start(sink.handle) == 0) {
                                        pcm_started = true;
                                        vibe_yielded = false;
                                    }
                                }
                            }
                            emit_dsp_status(&sink, runtime_dir, delay_ms);
                        } else if (strcmp(cmd, "update") == 0) {
                            unsigned long long sg = 0;
                            unsigned dms = 0;
                            unsigned fv = cur_follow_volume ? 1u : 0u;
                            unsigned gsm = cur_gain_scale_milli;
                            int up = sscanf(line_start + 6, "%llu %u %u %u", &sg, &dms, &fv, &gsm);
                            if (up >= 2) {
                                if (sg > 0) scope_st.active_scope_gen = (uint64_t)sg;
                                if (dms > A2H_DSP_MAX_DELAY_MS) dms = A2H_DSP_MAX_DELAY_MS;
                                delay_ms = dms;
                                if (up >= 3) cur_follow_volume = (fv != 0u);
                                if (up >= 4) {
                                    if (gsm < 250u) gsm = 250u;
                                    if (gsm > 2000u) gsm = 2000u;
                                    cur_gain_scale_milli = gsm;
                                }
                                a2h_gain_ramp_set_params(&gain_ramp, cur_follow_volume,
                                                         (float)cur_gain_scale_milli / 1000.0f);
                                if (sink.handle && sink.ops && sink.ops->set_delay_ms) {
                                    (void)sink.ops->set_delay_ms(sink.handle, delay_ms);
                                }
                            }
                        } else if (strcmp(cmd, "arm") == 0) {
                            unsigned long long sg = 0;
                            unsigned dms = 0, fv = 1, gsm = 1000;
                            char pol_str[32] = "auto";
                            int parsed = sscanf(line_start + 3, "%llu %u %u %u %31s",
                                                &sg, &dms, &fv, &gsm, pol_str);
                            if (parsed >= 1) {
                                a2h_sink_policy_t pol = (parsed >= 5)
                                                            ? parse_sink_policy(pol_str)
                                                            : default_policy;
                                if (dms > A2H_DSP_MAX_DELAY_MS) dms = A2H_DSP_MAX_DELAY_MS;
                                delay_ms = dms;
                                if (gsm < 250u) gsm = 250u;
                                if (gsm > 2000u) gsm = 2000u;
                                cur_follow_volume = (fv != 0u);
                                cur_gain_scale_milli = gsm;
                                a2h_gain_ramp_set_params(&gain_ramp, cur_follow_volume,
                                                         (float)cur_gain_scale_milli / 1000.0f);
                                a2h_gain_ramp_reset_fade_in(&gain_ramp);
                                a2h_upsampler_reset(&upsampler);
                                a2h_scope_state_init(&scope_st, (uint64_t)sg);

                                if (sink.handle && sink.ops) {
                                    (void)sink.ops->release(sink.handle);
                                    memset(&sink, 0, sizeof(sink));
                                }

                                lease_gen++;
                                int arc = select_and_acquire_sink(&sink, runtime_dir, pol,
                                                                  owner_token, lease_gen);
                                if (arc != 0) {
                                    armed = false;
                                    pcm_started = false;
                                    host_yielded = false;
                                    vibe_yielded = false;
                                    boundary_yielded = false;
                                    emit_dsp_error(sink.last_error_code, sink.last_error_msg);
                                } else {
                                    (void)sink.ops->set_delay_ms(sink.handle, delay_ms);
                                    int src = sink.ops->start(sink.handle);
                                    if (src != 0) {
                                        (void)sink.ops->release(sink.handle);
                                        memset(&sink, 0, sizeof(sink));
                                        armed = false;
                                        pcm_started = false;
                                        host_yielded = false;
                                        vibe_yielded = false;
                                        boundary_yielded = false;
                                        emit_dsp_error("IO_ERROR", "sink start failed");
                                    } else {
                                        armed = true;
                                        pcm_started = true;
                                        host_yielded = false;
                                        vibe_yielded = false;
                                        boundary_yielded = false;
                                        a2h_vibe_watchdog_reset(&vibe_wd);
                                    }
                                }
                                emit_dsp_status(&sink, runtime_dir, delay_ms);
                            }
                        }
                    }
                    line_start = nl + 1;
                }
                size_t rem = strlen(line_start);
                if (rem > 0 && line_start != stdin_buf) memmove(stdin_buf, line_start, rem);
                stdin_len = rem;
                stdin_buf[stdin_len] = '\0';
            }
        }
        if (g_stop_requested) break;

        /* 2. Seamless TDM continuity watchdog + zero-poll vibe_state POLLPRI check
         *    TDM sinks stay RUNNING across brief EV_FF UI clicks (kernel auto-resumes ASP in ~1.9 ms);
         *    only yield on >=1500 ms sustained vibe_state==1, or self-heal on >=500 ms vibe_state==0 stall. */
        if (armed && sink.handle && sink.ops && vfd >= 0) {
            bool vibe_evt = (idx_vibe >= 0 && (pfds[idx_vibe].revents & (POLLPRI | POLLERR)));
            bool is_tdm = (sink.kind == A2H_SINK_TDM_A2H_SLOT23 ||
                           sink.kind == A2H_SINK_TDM_PCM_SLOT2);
            if (vibe_evt || is_tdm || vibe_wd.vibe_yielded || vibe_wd.vibe1_since_ms != 0) {
                int vibe = a2h_read_vibe_state(vfd);
                bool sink_running = false;
                if (pcm_started && sink.ops->get_status) {
                    a2h_sink_status_t wd_st;
                    memset(&wd_st, 0, sizeof(wd_st));
                    (void)sink.ops->get_status(sink.handle, &wd_st);
                    sink_running = (wd_st.state == A2H_SINK_STATE_RUNNING);
                }
                a2h_vibe_watchdog_action_t act = a2h_vibe_watchdog_step(
                    &vibe_wd, vibe, is_tdm, armed, pcm_started, sink_running,
                    host_yielded, boundary_yielded, scope_st.parked_for_scope,
                    a2h_mono_ms());
                vibe_yielded = vibe_wd.vibe_yielded;
                if (act == A2H_VIBE_ACTION_YIELD) {
                    if (pcm_started) {
                        (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                        pcm_started = false;
                        a2h_upsampler_reset(&upsampler);
                        a2h_gain_ramp_reset_fade_in(&gain_ramp);
                        emit_dsp_status(&sink, runtime_dir, delay_ms);
                    }
                } else if (act == A2H_VIBE_ACTION_RESUME) {
                    /* NEVER auto-resume while host_yielded (Pause Gate) or boundary_yielded! */
                    if (armed && !pcm_started && !host_yielded && !boundary_yielded &&
                        !scope_st.parked_for_scope) {
                        a2h_gain_ramp_reset_fade_in(&gain_ramp);
                        if (sink.ops->start(sink.handle) == 0) {
                            pcm_started = true;
                            emit_dsp_status(&sink, runtime_dir, delay_ms);
                        }
                    }
                } else if (act == A2H_VIBE_ACTION_SELF_HEAL) {
                    if (pcm_started && !host_yielded && !boundary_yielded &&
                        !scope_st.parked_for_scope) {
                        (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                        pcm_started = false;
                        a2h_gain_ramp_reset_fade_in(&gain_ramp);
                        if (sink.ops->start(sink.handle) == 0) {
                            pcm_started = true;
                        }
                        emit_dsp_status(&sink, runtime_dir, delay_ms);
                    }
                }
            }
        }

        /* 3. Event-driven CS35L43 isolation check via SUBSCRIBE_EVENTS (drain ctl_fd!) */
        if (idx_ctl >= 0 && (pfds[idx_ctl].revents & POLLIN) && armed && sink.handle && sink.ops) {
            int ev_rc = a2h_tdm_sink_check_events(sink.handle);
            a2h_dsp_l3_telemetry_t l3;
            bool have_l3 = a2h_tdm_sink_get_l3(sink.handle, &l3);
            if (ev_rc == -EACCES || ev_rc == -EPERM || (have_l3 && !l3.cs35l43_isolation_ok)) {
                (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                (void)sink.ops->release(sink.handle);
                memset(&sink, 0, sizeof(sink));
                armed = false;
                pcm_started = false;
                host_yielded = false;
                vibe_yielded = false;
                boundary_yielded = false;
                emit_dsp_error("ISOLATION_FAIL",
                               (have_l3 && l3.cs35l43_failed_control[0] != '\0')
                                   ? l3.cs35l43_failed_control
                                   : "CS35L43 or OWNER lost");
                emit_dsp_status(&sink, runtime_dir, delay_ms);
            }
        }

        /* 4. Read and process A2FP packets from anonymous pipefs fd */
        if (idx_pipe >= 0 && (pfds[idx_pipe].revents & (POLLHUP | POLLERR)) &&
            !(pfds[idx_pipe].revents & POLLIN)) {
            /* Write-end closed: disarm pipe_fd from poll() so SCHED_FIFO worker never busy-spins */
            pipe_eof = true;
        }
        if (idx_pipe >= 0 && (pfds[idx_pipe].revents & POLLIN)) {
            for (int burst = 0; burst < 16; burst++) {
                if (framer.len < sizeof(framer.buf)) {
                    ssize_t r = read(pipe_fd, framer.buf + framer.len, sizeof(framer.buf) - framer.len);
                    if (r > 0) framer.len += (size_t)r;
                    else if (r == 0) { pipe_eof = true; break; }
                    else break;
                }
                while (framer.len >= A2FP_HEADER_BYTES) {
                    a2fp_header_t hdr;
                    memcpy(&hdr, framer.buf, sizeof(hdr));
                    if (!a2fp_header_is_valid(&hdr)) {
                        /* Resync by scanning for A2FP magic */
                        size_t shift = 1;
                        while (shift + 4u <= framer.len) {
                            uint32_t m;
                            memcpy(&m, framer.buf + shift, 4);
                            if (m == A2FP_MAGIC) break;
                            shift++;
                        }
                        memmove(framer.buf, framer.buf + shift, framer.len - shift);
                        framer.len -= shift;
                        continue;
                    }
                    size_t payload = a2fp_header_payload_bytes(&hdr);
                    size_t total_pkt = A2FP_HEADER_BYTES + payload;
                    if (framer.len < total_pkt) break;

                    bool need_park = false, need_flush = false;
                    bool render = a2h_scope_state_handle_header(&scope_st, &hdr,
                                                                &need_park, &need_flush);

                    if (need_park) {
                        if (sink.handle && sink.ops && pcm_started) {
                            (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                            pcm_started = false;
                        }
                        a2h_upsampler_reset(&upsampler);
                        a2h_gain_ramp_reset_fade_in(&gain_ramp);
                        emit_scope_parked(hdr.scope_gen);
                        emit_dsp_status(&sink, runtime_dir, delay_ms);
                    } else if (need_flush) {
                        if (hdr.kind == A2FP_KIND_BOUNDARY || hdr.kind == A2FP_KIND_EOF) {
                            boundary_yielded = true;
                            if (sink.handle && sink.ops && pcm_started) {
                                (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                                pcm_started = false;
                                emit_dsp_status(&sink, runtime_dir, delay_ms);
                            }
                        } else if (hdr.kind == A2FP_KIND_SCOPE_DONE) {
                            boundary_yielded = false;
                            if (sink.handle && sink.ops && armed && !pcm_started &&
                                !host_yielded && !vibe_yielded && !scope_st.parked_for_scope) {
                                if (sink.ops->start(sink.handle) == 0) {
                                    pcm_started = true;
                                    emit_dsp_status(&sink, runtime_dir, delay_ms);
                                }
                            }
                        }
                        if (sink.handle) a2h_sink_flush_delay(sink.handle);
                        a2h_upsampler_reset(&upsampler);
                        a2h_gain_ramp_reset_fade_in(&gain_ramp);
                    } else if (render && armed && sink.handle && sink.ops &&
                               !host_yielded && !scope_st.parked_for_scope) {
                        if (!pcm_started) {
                            /* Auto-resume ONLY from vibe_yielded / boundary_yielded (NEVER host_yielded!) */
                            int vibe = (vfd >= 0) ? a2h_read_vibe_state(vfd) : 0;
                            if (vibe != 1 && sink.ops->start(sink.handle) == 0) {
                                pcm_started = true;
                                vibe_yielded = false;
                                boundary_yielded = false;
                                a2h_gain_ramp_reset_fade_in(&gain_ramp);
                            }
                        }
                        if (pcm_started) {
                            /* G4: Separate PREPARED (120 ms) vs RUNNING dynamic age budget */
                            a2h_sink_status_t cur_st;
                            memset(&cur_st, 0, sizeof(cur_st));
                            (void)sink.ops->get_status(sink.handle, &cur_st);
                            uint64_t now_ns = a2h_mono_ns();
                            uint64_t age_limit_ns = (cur_st.state == A2H_SINK_STATE_RUNNING)
                                                        ? 250000000ull
                                                        : 120000000ull;
                            bool pkt_fresh = (hdr.conv_ns == 0 || now_ns <= hdr.conv_ns + age_limit_ns);

                            if (pkt_fresh) {
                                a2h_gain_ramp_set_target_q16(&gain_ramp, hdr.gain_q16);
                                const int16_t *in_pcm = (const int16_t *)(framer.buf + A2FP_HEADER_BYTES);
                                size_t out_frames = 0;
                                if (hdr.sample_rate == A2H_DSP_CAPTURE_RATE_HZ && hdr.channels == 1u) {
                                    out_frames = a2h_upsampler_process_mono16_to_stereo48(
                                        &upsampler, in_pcm, hdr.frames,
                                        upsampled_stereo, A2FP_MAX_PCM_FRAMES * 3u);
                                } else if (hdr.sample_rate == A2H_DSP_OUTPUT_RATE_HZ && hdr.channels == 2u) {
                                    out_frames = hdr.frames;
                                    memcpy(upsampled_stereo, in_pcm, out_frames * 2u * sizeof(int16_t));
                                } else if (hdr.sample_rate == A2H_DSP_OUTPUT_RATE_HZ && hdr.channels == 1u) {
                                    out_frames = hdr.frames;
                                    for (size_t i = 0; i < out_frames; i++) {
                                        upsampled_stereo[i * 2u] = in_pcm[i];
                                        upsampled_stereo[i * 2u + 1u] = in_pcm[i];
                                    }
                                }

                                if (out_frames > 0) {
                                    a2h_gain_ramp_process_stereo(&gain_ramp, upsampled_stereo, out_frames);
                                    uint64_t reserve_ms = (cur_st.state == A2H_SINK_STATE_RUNNING &&
                                                           cur_st.queued_frames > 96u)
                                                              ? ((uint64_t)cur_st.queued_frames / 48u - 2u)
                                                              : 120u;
                                    if (reserve_ms < 20u) reserve_ms = 20u;
                                    uint64_t deadline = a2h_mono_ns() + reserve_ms * 1000000ull;

                                    int wr = sink.ops->write_pcm(sink.handle, upsampled_stereo,
                                                                 (uint32_t)out_frames, deadline);
                                    if (wr == -ECANCELED) {
                                        /* Non-TDM fallback vibrator preemption yield: zero fault budget consumed! */
                                        (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                                        pcm_started = false;
                                        vibe_yielded = true;
                                        vibe_wd.vibe_yielded = true;
                                        a2h_upsampler_reset(&upsampler);
                                        a2h_gain_ramp_reset_fade_in(&gain_ramp);
                                        emit_dsp_status(&sink, runtime_dir, delay_ms);
                                    } else if (wr == -EPIPE) {
                                        /* Bounded XRUN recovery: max 3 in 10 s */
                                        uint64_t now_ms = a2h_mono_ms();
                                        if (now_ms - xrun_window_ms > 10000ull) {
                                            xrun_window_ms = now_ms;
                                            xrun_recent = 0;
                                        }
                                        xrun_recent++;
                                        (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                                        pcm_started = false;
                                        if (xrun_recent <= 3u && sink.ops->start(sink.handle) == 0) {
                                            pcm_started = true;
                                            a2h_gain_ramp_reset_fade_in(&gain_ramp);
                                        } else {
                                            (void)sink.ops->release(sink.handle);
                                            memset(&sink, 0, sizeof(sink));
                                            armed = false;
                                            pcm_started = false;
                                            host_yielded = false;
                                            vibe_yielded = false;
                                            boundary_yielded = false;
                                            emit_dsp_error("XRUN_LIMIT", "exceeded 3 XRUNs in 10s");
                                            emit_dsp_status(&sink, runtime_dir, delay_ms);
                                        }
                                    } else if (wr == -EACCES || wr == -EPERM) {
                                        (void)sink.ops->pause_yield(sink.handle, NULL, NULL);
                                        (void)sink.ops->release(sink.handle);
                                        memset(&sink, 0, sizeof(sink));
                                        armed = false;
                                        pcm_started = false;
                                        host_yielded = false;
                                        vibe_yielded = false;
                                        boundary_yielded = false;
                                        emit_dsp_error("ISOLATION_FAIL", "CS35L43 or OWNER lost");
                                        emit_dsp_status(&sink, runtime_dir, delay_ms);
                                    }
                                }
                            }
                        }
                    }

                    memmove(framer.buf, framer.buf + total_pkt, framer.len - total_pkt);
                    framer.len -= total_pkt;
                }
            }
        }

        /* 5. Guardian heartbeat (MUST run even while yielded/idle/paused!) & 250 ms telemetry */
        if (armed && sink.handle) {
            if (a2h_tdm_sink_heartbeat(sink.handle) != 0) {
                if (sink.ops) (void)sink.ops->release(sink.handle);
                memset(&sink, 0, sizeof(sink));
                armed = false;
                pcm_started = false;
                host_yielded = false;
                vibe_yielded = false;
                boundary_yielded = false;
                emit_dsp_error("GUARDIAN_PIPE", "guardian heartbeat pipe closed");
                emit_dsp_status(&sink, runtime_dir, delay_ms);
            }
        }
        uint64_t now_ms = a2h_mono_ms();
        if (armed && now_ms - last_status_ms >= 250ull) {
            emit_dsp_status(&sink, runtime_dir, delay_ms);
            last_status_ms = now_ms;
        }
    }

    /* Clean shutdown: unconditional full ALSA rollback + Guardian join + lock cleanup */
    if (sink.handle && sink.ops) {
        (void)sink.ops->release(sink.handle);
        memset(&sink, 0, sizeof(sink));
    }
    return 0;
}

/* =========================================================================
 * Entry Point
 * ========================================================================= */

int main(int argc, char **argv) {
    signal(SIGTERM, on_term_signal);
    signal(SIGINT, on_term_signal);
    signal(SIGPIPE, SIG_IGN);

    const char *runtime_dir = "/data/local/tmp/a2h_v2";
    const char *sink_str = "auto";
    bool probe_only = false;
    bool dsp_test = false;
    int test_duration_ms = 300;
    int pipe_fd = -1;
    uint64_t pipe_dev = 0;
    uint64_t pipe_ino = 0;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--version") == 0) {
            printf("%s\n", A2H_DSP_VERSION_STR);
            return 0;
        } else if (strcmp(argv[i], "--probe-only") == 0) {
            probe_only = true;
        } else if (strcmp(argv[i], "--dsp-test") == 0) {
            dsp_test = true;
        } else if (strcmp(argv[i], "--runtime-dir") == 0 && i + 1 < argc) {
            runtime_dir = argv[++i];
        } else if ((strcmp(argv[i], "--sink-policy") == 0 || strcmp(argv[i], "--sink") == 0) &&
                   i + 1 < argc) {
            sink_str = argv[++i];
        } else if (strcmp(argv[i], "--duration-ms") == 0 && i + 1 < argc) {
            test_duration_ms = atoi(argv[++i]);
        } else if (strcmp(argv[i], "--pipe-fd") == 0 && i + 1 < argc) {
            pipe_fd = atoi(argv[++i]);
        } else if (strcmp(argv[i], "--pipe-dev") == 0 && i + 1 < argc) {
            pipe_dev = strtoull(argv[++i], NULL, 0);
        } else if (strcmp(argv[i], "--pipe-ino") == 0 && i + 1 < argc) {
            pipe_ino = strtoull(argv[++i], NULL, 0);
        }
    }

    if (probe_only) {
        return run_probe_only(runtime_dir);
    }
    if (dsp_test) {
        return run_dsp_test(runtime_dir, parse_sink_policy(sink_str), test_duration_ms);
    }
    if (pipe_fd < 0) {
        fprintf(stderr, "Usage: a2h_dsp --probe-only | --dsp-test | --pipe-fd <fd> --pipe-dev <dev> --pipe-ino <ino>\n");
        return 2;
    }

    return run_worker(runtime_dir, pipe_fd, pipe_dev, pipe_ino, parse_sink_policy(sink_str));
}
