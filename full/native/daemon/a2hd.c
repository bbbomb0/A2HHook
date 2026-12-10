/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/backend.h"
#include "a2h/config.h"
#include "a2h/hal_ctx.h"
#include "a2h/ipc.h"
#include "a2h/json.h"
#include "a2h/policy.h"
#include "a2h/state.h"
#include "a2h/util.h"

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/file.h>
#include <sys/inotify.h>
#include <sys/signalfd.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/timerfd.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#ifndef __NR_pidfd_open
#define __NR_pidfd_open 434
#endif

#define MAX_CLIENTS          16
#define MAX_LOG_BYTES        (256u * 1024u)
#define MAX_TRANSIENT        10
#define MAX_HELPER_FAILS     8
#define MAX_DSP_FAILS        6
#define MAX_PATH2_ARM_RETRY  8
#define MAX_BOOT_WAIT_TICKS     90
#define HELPER_BOOT_WAIT_MAX_MS 30000LL
#define HELPER_BOOT_REATTACH_MS 2000LL
#define CLIENT_INIT_INCAP    4096u
#define STATE_SCRATCH_CAP    65536u
#define WIRE_SCRATCH_CAP     73728u

typedef struct {
    int    fd;
    bool   is_watch;
    char  *inbuf;
    size_t incap;
    size_t inlen;
} client_t;

typedef struct {
    char module_dir[256];
    char config_dir[300];
    char runtime_dir[256];
    char log_path[300];
    char sock_path[300];
    char lock_path[300];
    char rollback_path[300];
    char helper_dex_path[300];
    char dsp_bin_path[300];

    int ep_fd;
    int listen_fd;
    int inotify_fd;
    int inotify_wd;
    int timer_fd;
    int sig_fd;
    int hal_pidfd;
    int32_t hal_pidfd_pid;
    uint64_t hal_pidfd_start;

    /* Anonymous kernel pipefs audio channel (fd 3 in both helper.dex & a2h_dsp) */
    int      pcm_pipe[2];
    uint64_t pcm_pipe_dev;
    uint64_t pcm_pipe_ino;

    /* helper.dex AudioWatchEvents supervision */
    int     helper_fd;
    int     helper_in_fd;
    pid_t   helper_pid;
    int64_t helper_next_spawn_ms;
    int     helper_fail_streak;
    bool    helper_waiting_boot;
    bool    helper_ever_connected;
    bool    helper_boot_reattach_used;
    bool    deferred_boot_trigger;
    int64_t helper_boot_wait_start_ms;

    /* a2h_dsp hardware sink supervision */
    int     dsp_fd;
    int     dsp_in_fd;
    pid_t   dsp_pid;
    int64_t dsp_next_spawn_ms;
    int     dsp_fail_streak;
    char    dsp_line[4096];
    size_t  dsp_line_len;

    /* Active Path 2 tracking */
    bool     path2_armed;
    bool     path2_yielded;
    bool     capture_started;
    bool     capture_stopping;
    int64_t  capture_stop_deadline_ms;
    bool     stock_pool_suppressed;
    bool     pending_path1_reeval;
    uint64_t scope_gen;
    uint32_t active_uid_count;
    int32_t  active_uids[A2H_MAX_POLICY_UIDS];
    int32_t  applied_delay_ms;
    bool     applied_follow_vol;
    int32_t  applied_gain_milli;
    uint8_t  applied_sink_policy;
    int64_t  path2_arm_retry_ms;
    int      path2_arm_retry_count;

    /* Transient BT/USB seek route-pending grace window (750 ms) */
    char                   effective_route[32];
    a2h_route_hysteresis_t route_hyst;
    int64_t                route_pending_deadline_ms;
    int64_t                track_grace_deadline_ms;

    /* Solo speaker Path 1 -> Path 2 auto-promotion state (450 ms grace when stock HAL stays Off) */
    a2h_solo_promo_t       solo_promo;
    int64_t                solo_promo_deadline_ms;

    pid_t trigger_pid;
    bool  trigger_pending;

    int lock_fd;

    bool pidfd_unsupported;
    bool running;
    bool boot_notified;
    int  boot_wait_ticks;
    bool pending_restart_recovery;

    /* Smart error classification state (prevents rc=78 retry loops) */
    bool     det_failed;
    int32_t  det_hal_pid;
    char     det_build_id[65];
    uint64_t det_revision;
    int      transient_retries;

    char   helper_line[16384];
    size_t helper_line_len;

    client_t    clients[MAX_CLIENTS];
    a2h_state_t state;

    char state_scratch[STATE_SCRATCH_CAP];
    char wire_scratch[WIRE_SCRATCH_CAP];
} daemon_t;

static void close_client(daemon_t *d, client_t *c) {
    if (!c || c->fd < 0) return;
    epoll_ctl(d->ep_fd, EPOLL_CTL_DEL, c->fd, NULL);
    close(c->fd);
    c->fd = -1;
    c->is_watch = false;
    free(c->inbuf);
    c->inbuf = NULL;
    c->incap = 0;
    c->inlen = 0;
}

/* ---- Bounded Rotating Daemon Log (max 256 KB, atomic single-write, O_NOFOLLOW) ---- */
static void daemon_log(daemon_t *d, const char *level, const char *fmt, ...) {
    if (!d->state.config.logging && strcmp(level, "ERR") != 0 && strcmp(level, "WARN") != 0) {
        return;
    }

    struct stat st;
    if (lstat(d->log_path, &st) == 0 && S_ISREG(st.st_mode) && (size_t)st.st_size >= MAX_LOG_BYTES) {
        int rfd = open(d->log_path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
        if (rfd >= 0) {
            size_t keep = MAX_LOG_BYTES / 2u;
            char *tmp = (char *)malloc(keep);
            if (tmp) {
                off_t off = st.st_size - (off_t)keep;
                if (off < 0) off = 0;
                size_t got = 0;
                while (got < keep) {
                    ssize_t r = pread(rfd, tmp + got, keep - got, off + (off_t)got);
                    if (r < 0 && errno == EINTR) continue;
                    if (r <= 0) break;
                    got += (size_t)r;
                }
                close(rfd);
                if (got > 0) {
                    char *nl = (char *)memchr(tmp, '\n', got);
                    const char *start = (nl && (size_t)(nl + 1 - tmp) < got) ? (nl + 1) : tmp;
                    size_t wlen = (size_t)((tmp + got) - start);
                    (void)a2h_write_file_atomic(d->module_dir, "a2h_v2.log", start, wlen, 0644);
                }
                free(tmp);
            } else {
                close(rfd);
            }
        }
    }

    int fd = open(d->log_path, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC | O_NOFOLLOW, 0644);
    if (fd < 0) return;

    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    struct tm tm;
    localtime_r(&ts.tv_sec, &tm);

    char line[640];
    int hlen = snprintf(line, sizeof(line) - 2u,
                        "%04d-%02d-%02d %02d:%02d:%02d.%03ld [%s] ",
                        tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday,
                        tm.tm_hour, tm.tm_min, tm.tm_sec, ts.tv_nsec / 1000000L, level);
    if (hlen < 0) {
        close(fd);
        return;
    }
    size_t pos = ((size_t)hlen < sizeof(line) - 2u) ? (size_t)hlen : (sizeof(line) - 2u);

    va_list ap;
    va_start(ap, fmt);
    int mlen = vsnprintf(line + pos, sizeof(line) - pos - 1u, fmt, ap);
    va_end(ap);
    if (mlen > 0) {
        size_t avail = sizeof(line) - pos - 2u;
        pos += ((size_t)mlen < avail) ? (size_t)mlen : avail;
    }
    line[pos++] = '\n';

    ssize_t w;
    do {
        w = write(fd, line, pos);
    } while (w < 0 && errno == EINTR);
    close(fd);
}

static bool is_boot_completed(void) {
#ifdef __ANDROID__
    char val[PROP_VALUE_MAX] = {0};
    if (__system_property_get("sys.boot_completed", val) > 0 && strcmp(val, "1") == 0) {
        return true;
    }
    return false;
#else
    return true;
#endif
}

static void reset_child_signals(void) {
    sigset_t empty;
    sigemptyset(&empty);
    sigprocmask(SIG_SETMASK, &empty, NULL);
    signal(SIGPIPE, SIG_DFL);
    signal(SIGTERM, SIG_DFL);
    signal(SIGINT, SIG_DFL);
    signal(SIGCHLD, SIG_DFL);
}

static bool write_pipe_line(int fd, const char *line) {
    if (fd < 0 || !line) return false;
    size_t len = strlen(line);
    size_t off = 0;
    while (off < len) {
        ssize_t w = write(fd, line + off, len - off);
        if (w > 0) {
            off += (size_t)w;
            continue;
        }
        if (w < 0 && errno == EINTR) continue;
        return false;
    }
    return true;
}

static pid_t spawn_detached_exec(char *const argv[], const char *classpath) {
    pid_t pid = fork();
    if (pid == 0) {
        reset_child_signals();
        int devnull = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (devnull >= 0) {
            dup2(devnull, 0);
            dup2(devnull, 1);
            dup2(devnull, 2);
            if (devnull > 2) close(devnull);
        }
        if (classpath) setenv("CLASSPATH", classpath, 1);
        execv(argv[0], argv);
        _exit(127);
    }
    return pid;
}

/* Run a short bounded child command and capture its first stdout line (for --probe-only / --dsp-test) */
static int run_bounded_capture(char *const argv[], char *out, size_t cap, int timeout_ms, int *exit_code) {
    if (!out || cap < 2u) return A2H_RC_INVALID;
    out[0] = '\0';
    if (exit_code) *exit_code = -1;

    int pfd[2] = { -1, -1 };
    if (pipe2(pfd, O_NONBLOCK | O_CLOEXEC) != 0) return A2H_RC_IO;

    pid_t pid = fork();
    if (pid < 0) {
        close(pfd[0]);
        close(pfd[1]);
        return A2H_RC_IO;
    }
    if (pid == 0) {
        reset_child_signals();
        close(pfd[0]);
        int devnull = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (devnull >= 0) {
            dup2(devnull, 0);
            dup2(devnull, 2);
            if (devnull > 2) close(devnull);
        }
        dup2(pfd[1], 1);
        close(pfd[1]);
        execv(argv[0], argv);
        _exit(127);
    }
    close(pfd[1]);

    size_t len = 0;
    int64_t deadline = a2h_now_mono_ms() + timeout_ms;
    bool eof = false;
    while (!eof) {
        int rem = (int)(deadline - a2h_now_mono_ms());
        if (rem <= 0) break;
        struct pollfd p = { .fd = pfd[0], .events = POLLIN };
        int pr = poll(&p, 1, rem);
        if (pr < 0 && errno == EINTR) continue;
        if (pr <= 0) break;
        char buf[512];
        ssize_t r = read(pfd[0], buf, sizeof(buf));
        if (r > 0) {
            size_t copy = (size_t)r;
            if (len + copy >= cap) copy = (cap - 1u) - len;
            if (copy > 0) {
                memcpy(out + len, buf, copy);
                len += copy;
            }
        } else if (r == 0 || (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
            eof = true;
        }
    }
    close(pfd[0]);
    out[len] = '\0';
    /* Keep first non-empty line trimmed */
    char *nl = strchr(out, '\n');
    if (nl) *nl = '\0';
    size_t sl = strlen(out);
    while (sl > 0 && (out[sl - 1u] == '\r' || out[sl - 1u] == ' ')) out[--sl] = '\0';

    int st = 0;
    bool reaped = false;
    for (int i = 0; i < 30; i++) {
        pid_t w = waitpid(pid, &st, WNOHANG);
        if (w == pid) { reaped = true; break; }
        struct timespec ts = { .tv_sec = 0, .tv_nsec = 10000000L };
        nanosleep(&ts, NULL);
    }
    if (!reaped) {
        kill(pid, SIGKILL);
        (void)waitpid(pid, &st, 0);
        return A2H_RC_UNAVAILABLE;
    }
    if (exit_code) {
        *exit_code = WIFEXITED(st) ? WEXITSTATUS(st) : A2H_RC_IO;
    }
    return A2H_RC_OK;
}

static void spawn_fallback_trigger(daemon_t *d) {
    if (access(d->helper_dex_path, R_OK) != 0) return;
    if (d->trigger_pid > 0) {
        d->trigger_pending = true;
        return;
    }
    char *argv[] = {
        "/system/bin/app_process", "/system/bin", "AudioWatchEvents", "trigger", NULL
    };
    pid_t pid = spawn_detached_exec(argv, d->helper_dex_path);
    if (pid > 0) {
        d->trigger_pid = pid;
        d->trigger_pending = false;
    }
}

static void sync_helper_bg_mode(daemon_t *d) {
    if (d->helper_in_fd >= 0 && d->state.playback.helper_connected) {
        char bg_cmd[24];
        snprintf(bg_cmd, sizeof(bg_cmd), "bg_mode %d\n", d->state.config.routes.bg_enabled ? 1 : 0);
        (void)write_pipe_line(d->helper_in_fd, bg_cmd);
    }
}

static void reset_l2_capture_idle(a2h_diag_l2_t *l2) {
    if (!l2) return;
    a2h_strlcpy(l2->capture_state, "idle", sizeof(l2->capture_state));
    l2->capture_clock_stable = false;
    l2->raw_zero_windows     = 0u;
}

static void trigger_hal_reeval(daemon_t *d) {
    if (d->helper_in_fd >= 0 && d->state.playback.helper_connected) {
        d->deferred_boot_trigger = false;
        sync_helper_bg_mode(d);
        if (write_pipe_line(d->helper_in_fd, "trigger\n")) {
            return;
        }
    }
    if (!is_boot_completed() && d->helper_waiting_boot) {
        d->deferred_boot_trigger = true;
        return;
    }
    spawn_fallback_trigger(d);
}

static void maybe_post_boot_notification(daemon_t *d) {
    if (d->boot_notified || !is_boot_completed()) return;
    if (d->state.sync_state == A2H_SYNC_BOOTSTRAPPING || d->state.sync_state == A2H_SYNC_APPLYING) {
        return;
    }
    d->boot_notified = true;

    char summary[256];
    if (d->state.sync_state == A2H_SYNC_VERIFIED_ACTIVE) {
        snprintf(summary, sizeof(summary), "v3 已生效 · %s模式 · 混合双路径 (HAL PID %d)",
                 d->state.config.mode == A2H_MODE_GLOBAL ? "全局" : "白名单",
                 d->state.hal.pid);
    } else if (d->state.sync_state == A2H_SYNC_READY_IDLE) {
        snprintf(summary, sizeof(summary), "v3 已就绪 · 当前处于暂停状态 (HAL PID %d)",
                 d->state.hal.pid);
    } else if (d->state.sync_state == A2H_SYNC_UNSUPPORTED) {
        snprintf(summary, sizeof(summary), "安全停用 · 当前 HAL 暂不支持 (%s)",
                 d->state.last_error.code[0] ? d->state.last_error.code : "UNSUPPORTED");
    } else {
        snprintf(summary, sizeof(summary), "状态异常 · %s",
                 d->state.last_error.message[0] ? d->state.last_error.message : "请打开诊断查看");
    }

    char *argv[] = {
        "/system/bin/cmd", "notification", "post",
        "-S", "bigtext", "-t", "A2H 音乐触感",
        "a2h_hook", summary, NULL
    };
    (void)spawn_detached_exec(argv, NULL);
    daemon_log(d, "INFO", "posted boot notification: %s", summary);
}

static void set_timer_ms(daemon_t *d, int64_t delay_ms) {
    struct itimerspec its;
    a2h_memset(&its, 0, sizeof(its));
    if (delay_ms > 0) {
        its.it_value.tv_sec  = (time_t)(delay_ms / 1000LL);
        its.it_value.tv_nsec = (long)((delay_ms % 1000LL) * 1000000L);
    }
    (void)timerfd_settime(d->timer_fd, 0, &its, NULL);
}

static void close_hal_pidfd(daemon_t *d) {
    if (d->hal_pidfd >= 0) {
        epoll_ctl(d->ep_fd, EPOLL_CTL_DEL, d->hal_pidfd, NULL);
        close(d->hal_pidfd);
        d->hal_pidfd = -1;
        d->hal_pidfd_pid = 0;
        d->hal_pidfd_start = 0;
    }
}

static void attach_hal_pidfd(daemon_t *d, int32_t pid, uint64_t starttime_ticks) {
    if (pid <= 1 || d->pidfd_unsupported) {
        close_hal_pidfd(d);
        return;
    }
    if (d->hal_pidfd >= 0 && d->hal_pidfd_pid == pid && d->hal_pidfd_start == starttime_ticks) {
        return;
    }
    close_hal_pidfd(d);
    int pfd = (int)syscall(__NR_pidfd_open, pid, 0);
    if (pfd < 0) {
        if (errno == ENOSYS) {
            d->pidfd_unsupported = true;
            daemon_log(d, "WARN", "pidfd_open returned ENOSYS; falling back to 2s HAL liveness timer");
        }
        return;
    }
    fcntl(pfd, F_SETFD, FD_CLOEXEC);
    struct epoll_event ev = { .events = EPOLLIN, .data.fd = pfd };
    if (epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, pfd, &ev) != 0) {
        close(pfd);
        return;
    }
    d->hal_pidfd = pfd;
    d->hal_pidfd_pid = pid;
    d->hal_pidfd_start = starttime_ticks;
}

static void update_pool_metrics(daemon_t *d) {
    size_t bytes_used = 0, active_cnt = 0;
    uint32_t max_b = d->state.hal.tier0.buf_stride ? d->state.hal.tier0.buf_stride : A2H_DEFAULT_POOL_MAX;
    (void)a2h_config_validate(&d->state.config, max_b, &bytes_used, &active_cnt);
    d->state.pool_active_count    = (uint32_t)active_cnt;
    d->state.pool_total_count     = d->state.config.whitelist_count;
    d->state.pool_bytes_used      = (uint32_t)bytes_used;
    d->state.pool_bytes_max       = max_b;
    d->state.pool_double_buffered = true;
    d->state.diag.l1.pool_bytes_used = (uint32_t)bytes_used;
    d->state.diag.l1.pool_bytes_max  = max_b;
    a2h_strlcpy(d->state.diag.l1.pool_magic, "A2H2", sizeof(d->state.diag.l1.pool_magic));
}

/* Populate honest read-only L3 hardware & CS35L43 tri-state when a2h_dsp does NOT hold a lease */
static void sync_l3_from_alsa_readonly(daemon_t *d) {
    a2h_diag_l3_t *l3 = &d->state.diag.l3;
    if (l3->lease_held) return;

    const a2h_alsa_telemetry_t *alsa = &d->state.hal.alsa;
    if (alsa->available) {
        a2h_strlcpy(l3->haptics_source, alsa->haptics_source, sizeof(l3->haptics_source));
        a2h_strlcpy(l3->asp_a2h_slot, alsa->asp_a2h_slot, sizeof(l3->asp_a2h_slot));
        a2h_strlcpy(l3->asp_pcm_slot, alsa->asp_pcm_slot, sizeof(l3->asp_pcm_slot));
        l3->dl3_ch3_on = alsa->dl3_ch3_on;
        l3->dl3_ch4_on = alsa->dl3_ch4_on;
    }

    if (alsa->cs35l43_checked) {
        l3->cs35l43_checked       = true;
        l3->cs35l43_isolation_ok  = alsa->cs35l43_isolation_ok;
        l3->cs35l43_checks_passed = alsa->cs35l43_checks_passed;
        l3->cs35l43_checks_total  = alsa->cs35l43_checks_total ? alsa->cs35l43_checks_total : A2H_CS35L43_CHECK_COUNT;
        a2h_strlcpy(l3->cs35l43_failed_control, alsa->cs35l43_failed_control,
                    sizeof(l3->cs35l43_failed_control));
        a2h_strlcpy(l3->cs35l43_state, l3->cs35l43_isolation_ok ? "pass" : "fail",
                    sizeof(l3->cs35l43_state));
    } else {
        l3->cs35l43_checked           = false;
        l3->cs35l43_isolation_ok      = false;
        l3->cs35l43_checks_passed     = 0u;
        l3->cs35l43_checks_total      = A2H_CS35L43_CHECK_COUNT;
        l3->cs35l43_failed_control[0] = '\0';
        a2h_strlcpy(l3->cs35l43_state, "standby", sizeof(l3->cs35l43_state));
    }
}

static void refresh_alsa_and_l3(daemon_t *d) {
    a2h_alsa_read_telemetry(&d->state.hal.alsa);
    sync_l3_from_alsa_readonly(d);
}

/* Pure read-only TBI-masked inspection of Tier-1 AudioALSAStreamManager::mA2HAppMap.size (-1 if unavail) */
static int32_t read_hal_app_map_size_readonly(const daemon_t *d) {
    const a2h_hal_ctx_t *hal = &d->state.hal;
    if (!hal->valid || hal->pid <= 1 || !hal->tier1.valid ||
        hal->tier1.mgr_singleton_va == 0u || hal->tier1.app_map_size == 0u) {
        return -1;
    }
    uint64_t mgr_raw = 0u;
    if (!a2h_proc_read_mem(hal->pid, hal->elf_base + hal->tier1.mgr_singleton_va,
                           &mgr_raw, sizeof(mgr_raw))) {
        return -1;
    }
    uint64_t mgr_ptr = mgr_raw & 0x00ffffffffffffffULL; /* Strip ARM64 TBI top byte */
    if (mgr_ptr < 0x10000ULL) return -1;
    uint64_t map_size = 0u;
    if (!a2h_proc_read_mem(hal->pid, mgr_ptr + hal->tier1.app_map_size,
                           &map_size, sizeof(map_size)) || map_size > 1024u) {
        return -1;
    }
    return (int32_t)map_size;
}

/* Honest L4 active_sink when Path 2 is NOT armed: report "stock_speaker_a2h" ONLY when live ALSA is "A2H"! */
static void refresh_honest_l4_stock_sink(daemon_t *d) {
    if (d->path2_armed) return;
    const char *src = d->state.diag.l3.haptics_source[0]
                    ? d->state.diag.l3.haptics_source
                    : d->state.hal.alsa.haptics_source;
    bool stock_live = !d->state.diag.l3.lease_held &&
                      a2h_policy_stock_sink_is_active(&d->state.config,
                                                      d->state.diag.l2.active_path,
                                                      d->state.diag.l2.authorized_uid_count,
                                                      d->effective_route,
                                                      d->state.playback.playing,
                                                      d->stock_pool_suppressed,
                                                      src);
    a2h_strlcpy(d->state.diag.l4.active_sink,
                stock_live ? "stock_speaker_a2h" : "none",
                sizeof(d->state.diag.l4.active_sink));
    d->state.diag.l4.fallback_active    = false;
    d->state.diag.l4.fallback_reason[0] = '\0';
}

static bool extract_json_str_field(const char *json, const char *target_key, char *out, size_t cap) {
    if (!json || !target_key || !out || cap == 0u) return false;
    out[0] = '\0';
    a2h_jscan_t js;
    a2h_jscan_init(&js, json, strlen(json));
    if (!a2h_jscan_expect(&js, '{') || a2h_jscan_expect(&js, '}')) return false;
    for (;;) {
        char k[40];
        if (!a2h_jscan_string(&js, k, sizeof(k), NULL) || !a2h_jscan_expect(&js, ':')) return false;
        if (strcmp(k, target_key) == 0) {
            return a2h_jscan_string(&js, out, cap, NULL) && out[0] != '\0';
        }
        if (!a2h_jscan_skip_value(&js, 1)) return false;
        if (a2h_jscan_expect(&js, ',')) continue;
        return false;
    }
}

static void sync_dsp_backend_view_and_routes(daemon_t *d) {
    const char *eff_route = d->effective_route[0] ? d->effective_route : d->state.playback.active_route;
    bool on_bt = (strcmp(eff_route, "bluetooth_a2dp") == 0 ||
                  strcmp(eff_route, "bluetooth_ble") == 0);
    bool on_usb = (strcmp(eff_route, "usb") == 0);
    bool on_other_ext = (strcmp(eff_route, "bluetooth_sco") == 0 ||
                         strcmp(eff_route, "earpiece") == 0 ||
                         strcmp(eff_route, "wired") == 0);

    /* Keep routes.speaker honestly synced with suppression & active audio route */
    a2h_route_status_t *spk_rs = &d->state.routes[A2H_ROUTE_SPEAKER];
    if (d->state.sync_state == A2H_SYNC_VERIFIED_ACTIVE && spk_rs->verified) {
        if (!d->state.config.routes.speaker_enabled || d->state.config.mode == A2H_MODE_OFF) {
            spk_rs->active = false;
            spk_rs->cap    = A2H_CAP_SUPPORTED;
            a2h_strlcpy(spk_rs->code, "IDLE", sizeof(spk_rs->code));
            a2h_strlcpy(spk_rs->detail, "Speaker Path 1 disabled", sizeof(spk_rs->detail));
        } else if (d->stock_pool_suppressed) {
            spk_rs->active = false;
            spk_rs->cap    = A2H_CAP_SUPPORTED;
            if (on_bt || on_usb) {
                a2h_strlcpy(spk_rs->code, "STANDBY", sizeof(spk_rs->code));
                a2h_strlcpy(spk_rs->detail, "External route active/standby (stock pool suppressed)",
                            sizeof(spk_rs->detail));
            } else if (d->state.diag.l2.active_path == A2H_PATH_PAUSE_GATE &&
                       strcmp(d->state.diag.l2.block_reason, "MULTI_SOURCE_BG_OFF") == 0) {
                a2h_strlcpy(spk_rs->code, "PAUSED", sizeof(spk_rs->code));
                a2h_strlcpy(spk_rs->detail, "Pause Gate active (2+ sources, bg=off)",
                            sizeof(spk_rs->detail));
            } else if (d->solo_promo.promoted &&
                       d->state.diag.l2.active_path == A2H_PATH_ISOLATED_DSP) {
                a2h_strlcpy(spk_rs->code, "SUPPRESSED", sizeof(spk_rs->code));
                a2h_strlcpy(spk_rs->detail, "Solo speaker stream auto-promoted to Path 2 TDM Slot 2-3 (stock HAL idle)",
                            sizeof(spk_rs->detail));
            } else {
                a2h_strlcpy(spk_rs->code, "SUPPRESSED", sizeof(spk_rs->code));
                a2h_strlcpy(spk_rs->detail, "Stock Path 1 suppressed wait-free for Path 2 DSP",
                            sizeof(spk_rs->detail));
            }
        } else if (on_bt || on_usb || on_other_ext) {
            spk_rs->active = false;
            spk_rs->cap    = A2H_CAP_SUPPORTED;
            a2h_strlcpy(spk_rs->code, "STANDBY", sizeof(spk_rs->code));
            a2h_strlcpy(spk_rs->detail, "Speaker Path 1 standby (non-speaker route)",
                        sizeof(spk_rs->detail));
        } else {
            spk_rs->active = true;
            spk_rs->cap    = A2H_CAP_ACTIVE;
            a2h_strlcpy(spk_rs->code, "OK", sizeof(spk_rs->code));
            a2h_strlcpy(spk_rs->detail, "Path 1 Tier-0 in-place matcher verified (RW .bss A2H2 pool)",
                        sizeof(spk_rs->detail));
        }
    }

    a2h_dsp_backend_view_t v;
    a2h_memset(&v, 0, sizeof(v));
    v.dsp_binary_present   = (access(d->dsp_bin_path, X_OK) == 0);
    v.dsp_connected        = d->state.diag.l3.dsp_connected;
    v.lease_held           = d->state.diag.l3.lease_held;
    v.busy_foreign         = d->state.diag.l3.busy_foreign;
    v.cs35l43_isolation_ok = d->state.diag.l3.cs35l43_isolation_ok;
    v.fallback_active      = d->state.diag.l4.fallback_active;
    v.hw_ptr               = d->state.diag.l4.hw_ptr;
    v.appl_ptr             = d->state.diag.l4.appl_ptr;
    v.delay_comp_ms        = (int32_t)d->state.diag.l4.delay_comp_ms;
    v.active_path          = d->state.diag.l2.active_path;
    a2h_strlcpy(v.fallback_reason, d->state.diag.l4.fallback_reason, sizeof(v.fallback_reason));
    a2h_strlcpy(v.active_sink, d->state.diag.l4.active_sink, sizeof(v.active_sink));
    a2h_strlcpy(v.pcm_state, d->state.diag.l4.pcm_state, sizeof(v.pcm_state));
    a2h_strlcpy(v.active_route, eff_route, sizeof(v.active_route));
    const char *eff_bt_codec = d->state.playback.bt_codec[0]
                             ? d->state.playback.bt_codec
                             : (on_bt ? d->route_hyst.last_bt_codec : "");
    const char *eff_bt_dev   = d->state.playback.bt_device[0]
                             ? d->state.playback.bt_device
                             : (on_bt ? d->route_hyst.last_bt_device : "");
    const char *eff_usb_dev  = d->state.playback.usb_device[0]
                             ? d->state.playback.usb_device
                             : (on_usb ? d->route_hyst.last_usb_device : "");
    a2h_strlcpy(v.bt_codec, eff_bt_codec, sizeof(v.bt_codec));
    a2h_strlcpy(v.bt_device, eff_bt_dev, sizeof(v.bt_device));
    a2h_strlcpy(v.usb_device, eff_usb_dev, sizeof(v.usb_device));
    a2h_dsp_backend_set_view(&v);

    for (int id = A2H_ROUTE_BACKGROUND; id < A2H_ROUTE_COUNT; id++) {
        const a2h_route_backend_t *be = a2h_backend_get((a2h_route_id_t)id);
        if (!be) continue;
        a2h_route_result_t res;
        (void)be->verify(&d->state.hal, &d->state.config, &res);
        a2h_route_status_t *rs = &d->state.routes[id];
        rs->cap        = res.cap;
        rs->active     = res.active;
        rs->verified   = res.verified;
        rs->latency_ms = res.latency_ms;
        a2h_strlcpy(rs->backend, be->impl_name, sizeof(rs->backend));
        a2h_strlcpy(rs->code, res.code, sizeof(rs->code));
        a2h_strlcpy(rs->detail, res.detail, sizeof(rs->detail));
        /* G3: Honor USB_HIRES_DIRECT_PRESERVED code directly */
        if (id == A2H_ROUTE_USB &&
            strcmp(d->state.diag.l2.block_reason, "USB_HIRES_DIRECT_PRESERVED") == 0) {
            a2h_strlcpy(rs->code, "USB_HIRES_DIRECT_PRESERVED", sizeof(rs->code));
            a2h_strlcpy(rs->detail, "USB Hi-Res/BitPerfect Direct stream preserved (loopback bypassed)",
                        sizeof(rs->detail));
        }
    }
}

static void persist_and_broadcast_state(daemon_t *d) {
    d->state.updated_at_ms = a2h_now_epoch_ms();
    update_pool_metrics(d);
    sync_dsp_backend_view_and_routes(d);

    size_t st_len = 0;
    if (a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch) - 1u, &st_len) != A2H_RC_OK) {
        return;
    }
    d->state_scratch[st_len] = '\n';
    (void)a2h_write_file_atomic(d->runtime_dir, "state.json", d->state_scratch, st_len + 1u, 0644);
    d->state_scratch[st_len] = '\0';

    int ev_len = snprintf(d->wire_scratch, sizeof(d->wire_scratch),
                          "{\"ok\":true,\"code\":0,\"event\":\"state\",\"data\":%s}\n",
                          d->state_scratch);
    if (ev_len <= 0 || (size_t)ev_len >= sizeof(d->wire_scratch)) return;

    for (int i = 0; i < MAX_CLIENTS; i++) {
        if (d->clients[i].fd >= 0 && d->clients[i].is_watch) {
            ssize_t w;
            do {
                w = send(d->clients[i].fd, d->wire_scratch, (size_t)ev_len,
                         MSG_NOSIGNAL | MSG_DONTWAIT);
            } while (w < 0 && errno == EINTR);
            if (w != (ssize_t)ev_len) {
                close_client(d, &d->clients[i]);
            }
        }
    }
}

static void schedule_steady_or_backoff_timer(daemon_t *d) {
    int64_t next_ms = 0;
    if (!d->boot_notified && d->boot_wait_ticks < MAX_BOOT_WAIT_TICKS) {
        next_ms = 2000;
    }
    if (d->pidfd_unsupported && d->state.hal.pid > 1) {
        if (next_ms == 0 || 2000 < next_ms) next_ms = 2000;
    }
    int64_t now = a2h_now_mono_ms();
    if (d->helper_fd < 0 && d->helper_waiting_boot) {
        if (next_ms == 0 || 1000 < next_ms) next_ms = 1000;
    }
    if (d->helper_fd < 0 && d->helper_next_spawn_ms > 0) {
        int64_t wait = d->helper_next_spawn_ms - now;
        if (wait < 100) wait = 100;
        if (next_ms == 0 || wait < next_ms) next_ms = wait;
    }
    if (d->dsp_fd < 0 && d->dsp_next_spawn_ms > 0) {
        int64_t wait = d->dsp_next_spawn_ms - now;
        if (wait < 100) wait = 100;
        if (next_ms == 0 || wait < next_ms) next_ms = wait;
    }
    if (!d->path2_armed && d->path2_arm_retry_ms > 0) {
        int64_t wait = d->path2_arm_retry_ms - now;
        if (wait < 100) wait = 100;
        if (next_ms == 0 || wait < next_ms) next_ms = wait;
    }
    if (d->route_pending_deadline_ms > 0) {
        int64_t wait = d->route_pending_deadline_ms - now;
        if (wait < 25) wait = 25;
        if (next_ms == 0 || wait < next_ms) next_ms = wait;
    }
    if (d->track_grace_deadline_ms > 0) {
        int64_t wait = d->track_grace_deadline_ms - now;
        if (wait < 25) wait = 25;
        if (next_ms == 0 || wait < next_ms) next_ms = wait;
    }
    if (d->solo_promo_deadline_ms > 0) {
        int64_t wait = d->solo_promo_deadline_ms - now;
        if (wait < 25) wait = 25;
        if (next_ms == 0 || wait < next_ms) next_ms = wait;
    }
    if (d->capture_stop_deadline_ms > 0) {
        int64_t wait = d->capture_stop_deadline_ms - now;
        if (wait < 25) wait = 25;
        if (next_ms == 0 || wait < next_ms) next_ms = wait;
    }
    set_timer_ms(d, next_ms);
}

/* ---- Anonymous kernel pipefs audio channel creation ---- */
static void ensure_pcm_pipe(daemon_t *d) {
    if (d->pcm_pipe[0] >= 0 && d->pcm_pipe[1] >= 0) return;
    if (pipe2(d->pcm_pipe, O_CLOEXEC) != 0) {
        d->pcm_pipe[0] = d->pcm_pipe[1] = -1;
        return;
    }
    struct stat st;
    if (fstat(d->pcm_pipe[0], &st) == 0) {
        d->pcm_pipe_dev = (uint64_t)st.st_dev;
        d->pcm_pipe_ino = (uint64_t)st.st_ino;
    }
}

/* ---- a2h_dsp child process management ---- */
static void stop_dsp_child(daemon_t *d, bool wait_exit) {
    if (d->dsp_in_fd >= 0) {
        (void)write_pipe_line(d->dsp_in_fd, "shutdown\n");
        close(d->dsp_in_fd);
        d->dsp_in_fd = -1;
    }
    if (d->dsp_fd >= 0) {
        epoll_ctl(d->ep_fd, EPOLL_CTL_DEL, d->dsp_fd, NULL);
        close(d->dsp_fd);
        d->dsp_fd = -1;
    }
    if (d->dsp_pid > 0) {
        pid_t pid = d->dsp_pid;
        if (wait_exit) {
            int st = 0;
            bool exited = false;
            for (int i = 0; i < 40; i++) {
                pid_t r = waitpid(pid, &st, WNOHANG);
                if (r == pid || (r < 0 && errno == ECHILD)) { exited = true; break; }
                if (i == 15) kill(pid, SIGTERM);
                struct timespec ts = { .tv_sec = 0, .tv_nsec = 25000000L }; /* 25 ms */
                nanosleep(&ts, NULL);
            }
            if (!exited) {
                kill(pid, SIGKILL);
                (void)waitpid(pid, &st, 0);
            }
            d->dsp_pid = -1;
        } else {
            kill(pid, SIGTERM);
        }
    }
    d->path2_armed = false;
    d->path2_yielded = false;
    d->path2_arm_retry_ms = 0;
    d->path2_arm_retry_count = 0;
    d->pending_path1_reeval = false;
    d->state.diag.l3.dsp_connected = false;
    d->state.diag.l3.dsp_pid = 0;
    d->state.diag.l3.guardian_pid = 0;
    d->state.diag.l3.lease_held = false;
    a2h_strlcpy(d->state.diag.l3.lease_owner, "none", sizeof(d->state.diag.l3.lease_owner));
    a2h_strlcpy(d->state.diag.l4.pcm_state, "STOPPED", sizeof(d->state.diag.l4.pcm_state));
    refresh_alsa_and_l3(d);
}

static bool start_dsp_child(daemon_t *d) {
    if (d->dsp_fd >= 0) return true;
    if (access(d->dsp_bin_path, X_OK) != 0) return false;
    ensure_pcm_pipe(d);
    if (d->pcm_pipe[0] < 0) return false;

    int out_pfd[2] = { -1, -1 };
    int in_pfd[2]  = { -1, -1 };
    if (pipe2(out_pfd, O_NONBLOCK | O_CLOEXEC) != 0) return false;
    if (pipe2(in_pfd, O_CLOEXEC) != 0) {
        close(out_pfd[0]); close(out_pfd[1]);
        return false;
    }

    char dev_str[32], ino_str[32];
    snprintf(dev_str, sizeof(dev_str), "%llu", (unsigned long long)d->pcm_pipe_dev);
    snprintf(ino_str, sizeof(ino_str), "%llu", (unsigned long long)d->pcm_pipe_ino);
    const char *policy_str = a2h_sink_policy_str(d->state.config.dsp.sink_policy);

    pid_t pid = fork();
    if (pid < 0) {
        close(out_pfd[0]); close(out_pfd[1]);
        close(in_pfd[0]);  close(in_pfd[1]);
        return false;
    }
    if (pid == 0) {
        reset_child_signals();
        close(out_pfd[0]);
        close(in_pfd[1]);
        dup2(in_pfd[0], 0);
        dup2(out_pfd[1], 1);
        int devnull = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (devnull >= 0) {
            dup2(devnull, 2);
            if (devnull > 2) close(devnull);
        }
        /* Duplicate anonymous pipefs read-end onto fd 3 (clearing FD_CLOEXEC!) */
        if (dup2(d->pcm_pipe[0], 3) < 0) _exit(126);
        fcntl(3, F_SETFD, 0);
        if (in_pfd[0] > 3)  close(in_pfd[0]);
        if (out_pfd[1] > 3) close(out_pfd[1]);

        execl(d->dsp_bin_path, "a2h_dsp",
              "--runtime-dir", d->runtime_dir,
              "--pipe-fd", "3",
              "--pipe-dev", dev_str,
              "--pipe-ino", ino_str,
              "--sink-policy", policy_str,
              (char *)NULL);
        _exit(127);
    }

    close(out_pfd[1]);
    close(in_pfd[0]);
    int fl = fcntl(in_pfd[1], F_GETFL, 0);
    if (fl >= 0) fcntl(in_pfd[1], F_SETFL, fl | O_NONBLOCK);

    d->dsp_fd       = out_pfd[0];
    d->dsp_in_fd    = in_pfd[1];
    d->dsp_pid      = pid;
    d->dsp_line_len = 0;
    d->dsp_next_spawn_ms = 0;
    d->state.diag.l3.dsp_connected = true;
    d->state.diag.l3.dsp_pid       = (int32_t)pid;

    struct epoll_event ev = { .events = EPOLLIN | EPOLLHUP | EPOLLERR, .data.fd = d->dsp_fd };
    if (epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, d->dsp_fd, &ev) != 0) {
        stop_dsp_child(d, false);
        return false;
    }
    daemon_log(d, "INFO", "started a2h_dsp pid=%d pipe=(%s:%s)", (int)pid, dev_str, ino_str);
    return true;
}

static bool uid_lists_equal(const int32_t *a, uint32_t ac, const int32_t *b, uint32_t bc) {
    if (ac != bc) return false;
    for (uint32_t i = 0; i < ac; i++) {
        if (a[i] != b[i]) return false;
    }
    return true;
}

static void format_uid_csv(const int32_t *uids, uint32_t count, char *out, size_t cap) {
    size_t pos = 0;
    out[0] = '\0';
    for (uint32_t i = 0; i < count && i < A2H_MAX_POLICY_UIDS; i++) {
        int n = snprintf(out + pos, cap - pos, "%s%d", (i > 0) ? "," : "", uids[i]);
        if (n <= 0 || (size_t)n >= cap - pos) break;
        pos += (size_t)n;
    }
}

static void apply_stock_pool_suppress(daemon_t *d, bool want_suppress, bool *out_triggered) {
    if (want_suppress == d->stock_pool_suppressed) return;
    uint8_t eff_mode = A2H_MODE_OFF;
    if (a2h_speaker_set_pool_suppressed(&d->state.hal, &d->state.config,
                                        want_suppress, &eff_mode) == A2H_RC_OK) {
        d->stock_pool_suppressed = want_suppress;
        d->state.diag.l1.stock_suppressed_for_path2 = want_suppress;
        d->state.diag.l1.pool_mode_effective        = eff_mode;
        trigger_hal_reeval(d);
        if (out_triggered) *out_triggered = true;
        daemon_log(d, "INFO", "wait-free stock pool suppress=%d eff_mode=%s",
                   want_suppress ? 1 : 0, a2h_mode_str(eff_mode));
    }
}

/* ---- Hybrid 2-Path Policy Evaluation & Live Orchestration ---- */
static void drive_path2_isolated_dsp(daemon_t *d, const a2h_policy_decision_t *dec) {
    a2h_diag_l2_t *l2 = &d->state.diag.l2;
    d->pending_path1_reeval     = false;
    d->capture_stopping         = false;
    d->capture_stop_deadline_ms = 0;
    d->track_grace_deadline_ms  = 0;

    if (!start_dsp_child(d) || d->dsp_in_fd < 0) return;

    int32_t delay_ms   = dec->target_delay_ms;
    bool    follow_vol = d->state.config.dsp.follow_media_volume;
    int32_t gain_milli = d->state.config.dsp.gain_scale_milli;
    uint8_t sink_pol   = d->state.config.dsp.sink_policy;

    char cmd[384];
    char csv[256];
    format_uid_csv(dec->authorized_uids, dec->auth_uid_count, csv, sizeof(csv));

    if (!d->path2_armed) {
        bool reuse_capture = d->capture_started &&
                             d->scope_gen > 0 &&
                             uid_lists_equal(d->active_uids, d->active_uid_count,
                                             dec->authorized_uids, dec->auth_uid_count);
        if (!reuse_capture) {
            d->scope_gen++;
        }
        l2->scope_generation = d->scope_gen;
        snprintf(cmd, sizeof(cmd), "arm %llu %d %d %d %s\n",
                 (unsigned long long)d->scope_gen, delay_ms,
                 follow_vol ? 1 : 0, gain_milli, a2h_sink_policy_str(sink_pol));
        (void)write_pipe_line(d->dsp_in_fd, cmd);

        if (!reuse_capture && d->helper_in_fd >= 0) {
            snprintf(cmd, sizeof(cmd), "%s %llu %s\n",
                     d->capture_started ? "capture_scope" : "capture_start",
                     (unsigned long long)d->scope_gen, csv);
            (void)write_pipe_line(d->helper_in_fd, cmd);
            d->capture_started = true;
        }
        d->path2_armed         = true;
        d->path2_yielded       = false;
        d->path2_arm_retry_ms  = 0;
        d->active_uid_count    = dec->auth_uid_count;
        a2h_memcpy(d->active_uids, dec->authorized_uids, sizeof(d->active_uids));
        d->applied_delay_ms    = delay_ms;
        d->applied_follow_vol  = follow_vol;
        d->applied_gain_milli  = gain_milli;
        d->applied_sink_policy = sink_pol;
        daemon_log(d, "INFO", "Path2 ARMED scope=%llu uids=[%s] delay=%dms policy=%s%s",
                   (unsigned long long)d->scope_gen, csv, delay_ms,
                   a2h_sink_policy_str(sink_pol), reuse_capture ? " (retry)" : "");
        return;
    }

    bool uids_changed   = !uid_lists_equal(d->active_uids, d->active_uid_count,
                                           dec->authorized_uids, dec->auth_uid_count);
    bool policy_changed = (d->applied_sink_policy != sink_pol);
    bool params_changed = (d->applied_delay_ms != delay_ms ||
                           d->applied_follow_vol != follow_vol ||
                           d->applied_gain_milli != gain_milli);

    if (policy_changed) {
        if (uids_changed) d->scope_gen++;
        l2->scope_generation = d->scope_gen;
        snprintf(cmd, sizeof(cmd), "arm %llu %d %d %d %s\n",
                 (unsigned long long)d->scope_gen, delay_ms,
                 follow_vol ? 1 : 0, gain_milli, a2h_sink_policy_str(sink_pol));
        (void)write_pipe_line(d->dsp_in_fd, cmd);
        if (uids_changed && d->helper_in_fd >= 0) {
            snprintf(cmd, sizeof(cmd), "%s %llu %s\n",
                     d->capture_started ? "capture_scope" : "capture_start",
                     (unsigned long long)d->scope_gen, csv);
            (void)write_pipe_line(d->helper_in_fd, cmd);
            d->capture_started = true;
        }
        d->path2_yielded       = false;
        d->active_uid_count    = dec->auth_uid_count;
        a2h_memcpy(d->active_uids, dec->authorized_uids, sizeof(d->active_uids));
        d->applied_delay_ms    = delay_ms;
        d->applied_follow_vol  = follow_vol;
        d->applied_gain_milli  = gain_milli;
        d->applied_sink_policy = sink_pol;
        daemon_log(d, "INFO", "Path2 REARM policy=%s scope=%llu delay=%dms",
                   a2h_sink_policy_str(sink_pol),
                   (unsigned long long)d->scope_gen, delay_ms);
    } else if (uids_changed) {
        d->scope_gen++;
        l2->scope_generation = d->scope_gen;
        snprintf(cmd, sizeof(cmd), "update %llu %d %d %d\n",
                 (unsigned long long)d->scope_gen, delay_ms,
                 follow_vol ? 1 : 0, gain_milli);
        (void)write_pipe_line(d->dsp_in_fd, cmd);
        if (d->helper_in_fd >= 0) {
            snprintf(cmd, sizeof(cmd), "%s %llu %s\n",
                     d->capture_started ? "capture_scope" : "capture_start",
                     (unsigned long long)d->scope_gen, csv);
            (void)write_pipe_line(d->helper_in_fd, cmd);
            d->capture_started = true;
        }
        d->active_uid_count   = dec->auth_uid_count;
        a2h_memcpy(d->active_uids, dec->authorized_uids, sizeof(d->active_uids));
        d->applied_delay_ms   = delay_ms;
        d->applied_follow_vol = follow_vol;
        d->applied_gain_milli = gain_milli;
        daemon_log(d, "INFO", "Path2 SCOPE update=%llu uids=[%s] delay=%dms",
                   (unsigned long long)d->scope_gen, csv, delay_ms);
    } else if (params_changed) {
        snprintf(cmd, sizeof(cmd), "update %llu %d %d %d\n",
                 (unsigned long long)d->scope_gen, delay_ms,
                 follow_vol ? 1 : 0, gain_milli);
        (void)write_pipe_line(d->dsp_in_fd, cmd);
        d->applied_delay_ms   = delay_ms;
        d->applied_follow_vol = follow_vol;
        d->applied_gain_milli = gain_milli;
    }

    /* Seamless TDM continuity: do NOT send immediate "yield vibrator" on brief UI clicks!
     * cs40l26-core.ko natively preempts & auto-resumes ASP in ~1.9 ms; sustained >=1500 ms
     * vibrations are handled by a2h_dsp's hardware vibe_state watchdog with zero Binder race.
     * Unconditionally resume if Path 2 was previously yielded (Pause Gate / track_grace). */
    if (d->path2_yielded) {
        snprintf(cmd, sizeof(cmd), "resume %llu\n", (unsigned long long)d->scope_gen);
        (void)write_pipe_line(d->dsp_in_fd, cmd);
        d->path2_yielded = false;
        daemon_log(d, "INFO", "Path2 RESUME scope=%llu",
                   (unsigned long long)d->scope_gen);
    }
}

static void dispatch_policy_transition(daemon_t *d, const a2h_policy_decision_t *dec, int64_t now_ms) {
    a2h_diag_l2_t *l2 = &d->state.diag.l2;
    if (dec->path == A2H_PATH_ISOLATED_DSP && dec->auth_uid_count > 0) {
        drive_path2_isolated_dsp(d, dec);
    } else if (dec->path == A2H_PATH_PAUSE_GATE) {
        d->path2_arm_retry_ms      = 0;
        d->path2_arm_retry_count   = 0;
        d->pending_path1_reeval    = false;
        d->track_grace_deadline_ms = 0;
        /* Lightweight Pause Gate / ROUTE_DISCOVERY_PENDING: park PCM & flush delay ring, keep AudioPolicy warm */
        if (d->path2_armed && !d->path2_yielded && d->dsp_in_fd >= 0) {
            char cmd[128];
            snprintf(cmd, sizeof(cmd), "yield %s\n",
                     dec->block_reason[0] ? dec->block_reason : "pause_gate");
            (void)write_pipe_line(d->dsp_in_fd, cmd);
            d->path2_yielded = true;
            daemon_log(d, "INFO", "Path2 YIELD (%s)", dec->block_reason);
        }
    } else {
        /* 400 ms track-change grace on BLUETOOTH_IDLE / USB_IDLE: prevents RELEASED->ARMED double-flap
         * during 100-250 ms inter-track AudioPlaybackConfiguration gaps, while still releasing
         * immediately on calls, mode off, route switch, or genuine pause (>400 ms). */
        bool is_ext_idle = (dec->path == A2H_PATH_NONE &&
                            (strcmp(dec->block_reason, "BLUETOOTH_IDLE") == 0 ||
                             strcmp(dec->block_reason, "USB_IDLE") == 0));
        if (d->path2_armed && is_ext_idle) {
            if (d->track_grace_deadline_ms == 0) {
                d->track_grace_deadline_ms = now_ms + 400LL;
                if (!d->path2_yielded && d->dsp_in_fd >= 0) {
                    (void)write_pipe_line(d->dsp_in_fd, "yield track_grace\n");
                    d->path2_yielded = true;
                    daemon_log(d, "INFO", "Path2 YIELD (track_grace:%s)", dec->block_reason);
                }
                return;
            }
            if (now_ms < d->track_grace_deadline_ms) {
                return;
            }
        }
        d->track_grace_deadline_ms = 0;
        d->path2_arm_retry_ms      = 0;
        d->path2_arm_retry_count   = 0;
        /* Path 1 fast-path, idle, off, call-blocked, setting-blocked, or unsupported -> full release of Path 2 */
        if (d->path2_armed || d->capture_started) {
            if (d->helper_in_fd >= 0 && d->capture_started) {
                if (write_pipe_line(d->helper_in_fd, "capture_stop\n")) {
                    d->capture_stopping         = true;
                    d->capture_stop_deadline_ms = now_ms + 1000LL;
                }
            }
            if (d->dsp_in_fd >= 0 && d->path2_armed) {
                if (write_pipe_line(d->dsp_in_fd, "release\n")) {
                    d->pending_path1_reeval = true;
                }
            }
            d->path2_armed      = false;
            d->path2_yielded    = false;
            d->capture_started  = false;
            d->active_uid_count = 0;
            reset_l2_capture_idle(l2);
            a2h_strlcpy(d->state.diag.l4.pcm_state, "STOPPED", sizeof(d->state.diag.l4.pcm_state));
            daemon_log(d, "INFO", "Path2 RELEASED (next_path=%s reason=%s)",
                       a2h_active_path_str(dec->path), dec->block_reason);
        }
    }
}

static void evaluate_and_drive_policy_ex(daemon_t *d, bool *out_triggered) {
    if (out_triggered) *out_triggered = false;

    int64_t now_ms = a2h_now_mono_ms();
    a2h_playback_state_t eval_pb;
    bool keep_suppress = false;
    int64_t grace_rem_ms = a2h_policy_apply_route_hysteresis(&d->route_hyst,
                                                             &d->state.playback,
                                                             d->path2_armed,
                                                             now_ms,
                                                             &eval_pb,
                                                             &keep_suppress);
    a2h_strlcpy(d->effective_route,
                eval_pb.active_route[0] ? eval_pb.active_route : "idle",
                sizeof(d->effective_route));
    d->route_pending_deadline_ms = (grace_rem_ms > 0) ? (now_ms + grace_rem_ms) : 0;

    a2h_active_path_t prev_path = d->state.diag.l2.active_path;
    bool was_solo_promoted = d->solo_promo.promoted;

    a2h_policy_decision_t dec;
    a2h_policy_evaluate(&d->state.config, &eval_pb, &dec);
    if (keep_suppress && !dec.call_blocked && d->state.config.mode != A2H_MODE_OFF) {
        dec.suppress_stock_pool = true;
    }

    /* Solo speaker auto-promotion: if stock MTK HAL declines a single authorized stream
     * (e.g. FAST 0x4 unregistered game dropped by setAppNameParameter, or fade_app ghost
     * mA2HAppMap.size==2) and Haptics Source stays "Off" past 450 ms, promote to Path 2 TDM. */
    bool dsp_bin_ok = (access(d->dsp_bin_path, X_OK) == 0);
    const char *cur_haptics_src = d->state.diag.l3.lease_held
                                ? d->state.diag.l3.haptics_source
                                : d->state.hal.alsa.haptics_source;
    bool path2_release_busy = d->state.diag.l3.lease_held || d->path2_armed ||
                              d->pending_path1_reeval || d->capture_stopping;
    int64_t promo_rem_ms = a2h_policy_apply_solo_speaker_promo(&d->solo_promo,
                                                               &d->state.config,
                                                               d->effective_route,
                                                               d->state.hal.alsa.available,
                                                               dsp_bin_ok,
                                                               cur_haptics_src,
                                                               path2_release_busy,
                                                               now_ms,
                                                               &dec);
    d->solo_promo_deadline_ms = (promo_rem_ms > 0) ? (now_ms + promo_rem_ms) : 0;
    if (d->solo_promo.promoted && !was_solo_promoted) {
        int32_t app_map_sz = read_hal_app_map_size_readonly(d);
        daemon_log(d, "INFO",
                   "solo speaker auto-promoted uid=%d to Path 2 TDM (haptics_source=%s app_map_size=%d reason=%s)",
                   d->solo_promo.promoted_uid,
                   cur_haptics_src[0] ? cur_haptics_src : "Unknown",
                   app_map_sz,
                   dec.block_reason);
    }

    /* Tag each playback stream's authorized flag for Companion/WebUI stream matrix */
    uint32_t sc = d->state.playback.stream_count;
    if (sc > A2H_MAX_STREAMS) sc = A2H_MAX_STREAMS;
    for (uint32_t i = 0; i < sc; i++) {
        a2h_stream_info_t *s = &d->state.playback.streams[i];
        bool auth = false;
        if (!dec.call_blocked && d->state.config.mode != A2H_MODE_OFF) {
            for (uint32_t j = 0; j < dec.auth_uid_count; j++) {
                if (dec.authorized_uids[j] == s->uid) { auth = true; break; }
            }
        }
        s->authorized = auth;
    }

    /* Update L2 diagnostics */
    a2h_diag_l2_t *l2 = &d->state.diag.l2;
    l2->active_path               = dec.path;
    l2->call_blocked              = dec.call_blocked;
    l2->mute_haptic_ignored_count = dec.mute_haptic_ignored_count;
    l2->authorized_uid_count      = dec.auth_uid_count;
    l2->blocked_uid_count         = dec.blocked_uid_count;
    a2h_strlcpy(l2->block_reason, dec.block_reason, sizeof(l2->block_reason));
    a2h_memcpy(l2->authorized_uids, dec.authorized_uids, sizeof(l2->authorized_uids));
    a2h_memcpy(l2->blocked_uids, dec.blocked_uids, sizeof(l2->blocked_uids));

    /* 1a. When ENTERING suppression, suppress stock HAL RW pool FIRST before arming Path 2 */
    bool triggered_here = false;
    if (dec.suppress_stock_pool && !d->stock_pool_suppressed) {
        apply_stock_pool_suppress(d, true, &triggered_here);
    }

    /* 2. Drive Path 2 / Pause Gate / Release transitions */
    dispatch_policy_transition(d, &dec, now_ms);

    /* 1b. When EXITING suppression, restore stock HAL RW pool ONLY AFTER a2h_dsp confirms !lease_held
     *     (prevents MTK updateA2HMode() racing against a2h_dsp's ALSA ELEM_LOCK teardown!) */
    bool path2_release_pending = d->state.diag.l3.lease_held || d->pending_path1_reeval;
    if (a2h_policy_can_unsuppress_stock_pool(dec.suppress_stock_pool,
                                             d->stock_pool_suppressed,
                                             path2_release_pending)) {
        apply_stock_pool_suppress(d, false, &triggered_here);
    } else if (prev_path == A2H_PATH_PAUSE_GATE &&
               dec.path == A2H_PATH_SPEAKER_FAST &&
               !d->stock_pool_suppressed &&
               !path2_release_pending &&
               !triggered_here) {
        /* Xiaomi fade_app guard: explicitly nudge MTK updateA2HMode() whenever Pause Gate lifts */
        trigger_hal_reeval(d);
        triggered_here = true;
    }
    if (triggered_here && out_triggered) *out_triggered = true;

    /* Update honest L4 active_sink when Path 2 is not armed (NEVER claim stock_speaker_a2h if Off!) */
    refresh_honest_l4_stock_sink(d);
}

static void evaluate_and_drive_policy(daemon_t *d) {
    evaluate_and_drive_policy_ex(d, NULL);
}

static int reconcile_apply(daemon_t *d, bool rediscover_hal, bool bypass_caches) {
    if (bypass_caches) {
        a2h_elf_cache_invalidate();
        a2h_alsa_cache_invalidate();
    }

    a2h_strlcpy(d->state.hal.module_dir, d->module_dir, sizeof(d->state.hal.module_dir));
    if (rediscover_hal || !d->state.hal.valid ||
        !a2h_hal_pid_alive_same(d->state.hal.pid, d->state.hal.starttime_ticks)) {
        d->det_failed = false;
        a2h_hal_discover_live_ex(&d->state.hal, d->runtime_dir, bypass_caches);
        sync_l3_from_alsa_readonly(d);
        attach_hal_pidfd(d, d->state.hal.pid, d->state.hal.starttime_ticks);
    } else {
        refresh_alsa_and_l3(d);
        d->state.hal.a2h_prop = a2h_get_a2h_prop();
    }

    a2h_probe_all_routes(&d->state.hal, d->state.routes);
    d->state.desired_revision = d->state.config.revision;

    if (!bypass_caches && d->det_failed &&
        d->det_hal_pid == d->state.hal.pid &&
        d->det_revision == d->state.config.revision &&
        strcmp(d->det_build_id, d->state.hal.build_id) == 0) {
        schedule_steady_or_backoff_timer(d);
        return d->state.sync_state == A2H_SYNC_UNSUPPORTED ? A2H_RC_UNSUPPORTED : A2H_RC_CAPACITY;
    }

    d->state.sync_state = A2H_SYNC_APPLYING;
    bool was_suppressed = d->stock_pool_suppressed;
    bool keep_suppressed_in_apply = false;
    a2h_config_t apply_cfg = d->state.config;
    if (d->state.rollback_armed && apply_cfg.mode != A2H_MODE_OFF && apply_cfg.routes.speaker_enabled) {
        a2h_route_hysteresis_t preview_h = d->route_hyst;
        a2h_playback_state_t preview_pb;
        bool preview_keep = false;
        (void)a2h_policy_apply_route_hysteresis(&preview_h, &d->state.playback,
                                                d->path2_armed, a2h_now_mono_ms(),
                                                &preview_pb, &preview_keep);
        a2h_policy_decision_t preview_dec;
        a2h_policy_evaluate(&apply_cfg, &preview_pb, &preview_dec);
        a2h_solo_promo_t preview_promo = d->solo_promo;
        const char *preview_route = preview_pb.active_route[0] ? preview_pb.active_route : "idle";
        const char *preview_src = d->state.diag.l3.lease_held
                                ? d->state.diag.l3.haptics_source
                                : d->state.hal.alsa.haptics_source;
        bool preview_busy = d->state.diag.l3.lease_held || d->path2_armed ||
                            d->pending_path1_reeval || d->capture_stopping;
        (void)a2h_policy_apply_solo_speaker_promo(&preview_promo, &apply_cfg, preview_route,
                                                  d->state.hal.alsa.available,
                                                  access(d->dsp_bin_path, X_OK) == 0,
                                                  preview_src, preview_busy,
                                                  a2h_now_mono_ms(), &preview_dec);
        if (preview_dec.suppress_stock_pool || (preview_keep && !preview_dec.call_blocked) ||
            d->state.diag.l3.lease_held || d->pending_path1_reeval) {
            /* Update double-buffered whitelist without flashing pool.mode out of OFF during BT/USB/Path2! */
            apply_cfg.routes.speaker_enabled = false;
            keep_suppressed_in_apply = true;
        }
    }

    const a2h_route_backend_t *spk = a2h_backend_speaker();
    a2h_route_result_t res;
    int rc = spk->apply(&d->state.hal, &apply_cfg, &res);

    a2h_route_status_t *rs = &d->state.routes[A2H_ROUTE_SPEAKER];
    rs->cap        = res.cap;
    rs->active     = res.active;
    rs->verified   = res.verified;
    rs->latency_ms = res.latency_ms;
    a2h_strlcpy(rs->backend, spk->impl_name, sizeof(rs->backend));
    a2h_strlcpy(rs->code, res.code, sizeof(rs->code));
    a2h_strlcpy(rs->detail, res.detail, sizeof(rs->detail));
    d->state.rollback_armed = res.rollback_armed;
    d->state.diag.l1.rollback_verified_against_disk = res.rollback_verified_disk;
    d->state.diag.l1.pool_mode_effective            = res.effective_pool_mode;
    d->stock_pool_suppressed = (rc == A2H_RC_OK) ? keep_suppressed_in_apply : false;
    d->state.diag.l1.stock_suppressed_for_path2 = d->stock_pool_suppressed;

    if (rc == A2H_RC_OK) {
        d->det_failed        = false;
        d->transient_retries = 0;
        if (d->pending_restart_recovery) {
            d->state.restarts_recovered++;
            d->pending_restart_recovery = false;
        }
        d->state.applied_revision  = d->state.config.revision;
        d->state.verified_revision = d->state.config.revision;
        d->state.last_error.has_error = false;
        d->state.last_error.code[0] = '\0';
        d->state.last_error.message[0] = '\0';
        bool any_route_enabled = d->state.config.routes.speaker_enabled ||
                                 d->state.config.routes.bg_enabled ||
                                 d->state.config.routes.bt_enabled ||
                                 d->state.config.routes.usb_enabled;
        bool eff_active = any_route_enabled && (d->state.config.mode != A2H_MODE_OFF);
        d->state.sync_state = eff_active ? A2H_SYNC_VERIFIED_ACTIVE : A2H_SYNC_READY_IDLE;
        update_pool_metrics(d);
        daemon_log(d, "INFO", "verified rev=%llu mode=%s hal_pid=%d pool=%u/%uB",
                   (unsigned long long)d->state.config.revision,
                   a2h_mode_str(d->state.config.mode),
                   d->state.hal.pid, d->state.pool_bytes_used, d->state.pool_bytes_max);
        bool pol_triggered = false;
        evaluate_and_drive_policy_ex(d, &pol_triggered);
        if (!pol_triggered) {
            if (was_suppressed && d->stock_pool_suppressed) {
                sync_helper_bg_mode(d);
            } else {
                trigger_hal_reeval(d);
            }
        }
        persist_and_broadcast_state(d);
        maybe_post_boot_notification(d);
        schedule_steady_or_backoff_timer(d);
        return A2H_RC_OK;
    }

    d->state.last_error.has_error = true;
    a2h_strlcpy(d->state.last_error.code, res.code, sizeof(d->state.last_error.code));
    a2h_strlcpy(d->state.last_error.message, res.detail, sizeof(d->state.last_error.message));

    if (rc == A2H_RC_UNSUPPORTED || rc == A2H_RC_CAPACITY) {
        d->det_failed   = true;
        d->det_hal_pid  = d->state.hal.pid;
        d->det_revision = d->state.config.revision;
        a2h_strlcpy(d->det_build_id, d->state.hal.build_id, sizeof(d->det_build_id));
        d->transient_retries = 0;
        d->pending_restart_recovery = false;
        d->state.sync_state = (rc == A2H_RC_UNSUPPORTED) ? A2H_SYNC_UNSUPPORTED : A2H_SYNC_ERROR;
        daemon_log(d, "WARN", "fail-closed rc=%d code=%s detail=%s (will not retry until change)",
                   rc, res.code, res.detail);
        persist_and_broadcast_state(d);
        maybe_post_boot_notification(d);
        schedule_steady_or_backoff_timer(d);
        return rc;
    }

    d->state.sync_state = (d->state.hal.pid <= 1 || d->pending_restart_recovery)
                        ? A2H_SYNC_RESYNCING : A2H_SYNC_ERROR;
    static const int64_t k_backoff_ms[MAX_TRANSIENT] = {
        150, 150, 300, 600, 1200, 2400, 4800, 8000, 8000, 8000
    };
    int64_t delay_ms = (d->transient_retries < MAX_TRANSIENT)
                     ? k_backoff_ms[d->transient_retries] : 15000LL;
    d->transient_retries++;
    daemon_log(d, "WARN", "transient apply error rc=%d code=%s retry=%d next_ms=%lld",
               rc, res.code, d->transient_retries, (long long)delay_ms);
    persist_and_broadcast_state(d);
    set_timer_ms(d, delay_ms);
    return rc;
}

/* ---- helper.dex watch child process management ---- */
static void stop_helper_watch(daemon_t *d, bool wait_exit) {
    if (d->helper_in_fd >= 0) {
        (void)write_pipe_line(d->helper_in_fd, "capture_stop\n");
        close(d->helper_in_fd);
        d->helper_in_fd = -1;
    }
    if (d->helper_fd >= 0) {
        epoll_ctl(d->ep_fd, EPOLL_CTL_DEL, d->helper_fd, NULL);
        close(d->helper_fd);
        d->helper_fd = -1;
    }
    if (d->helper_pid > 0) {
        pid_t hpid = d->helper_pid;
        kill(hpid, SIGTERM);
        if (wait_exit) {
            int st = 0;
            bool exited = false;
            for (int i = 0; i < 20; i++) {
                pid_t r = waitpid(hpid, &st, WNOHANG);
                if (r == hpid || (r < 0 && errno == ECHILD)) { exited = true; break; }
                struct timespec ts = { .tv_sec = 0, .tv_nsec = 10000000L };
                nanosleep(&ts, NULL);
            }
            if (!exited) {
                kill(hpid, SIGKILL);
                (void)waitpid(hpid, &st, 0);
            }
            d->helper_pid = -1;
        } else {
            int st = 0;
            pid_t r = waitpid(hpid, &st, WNOHANG);
            if (r == hpid || (r < 0 && errno == ECHILD)) {
                d->helper_pid = -1;
            }
        }
    }
    d->capture_started = false;
    d->capture_stopping = false;
    d->capture_stop_deadline_ms = 0;
    d->state.playback.helper_connected = false;
    reset_l2_capture_idle(&d->state.diag.l2);
}

static void start_helper_watch(daemon_t *d) {
    if (d->helper_fd >= 0) return;
    if (access(d->helper_dex_path, R_OK) != 0) return;
    d->helper_waiting_boot = false;
    ensure_pcm_pipe(d);

    int out_pfd[2] = { -1, -1 };
    int in_pfd[2]  = { -1, -1 };
    if (pipe2(out_pfd, O_NONBLOCK | O_CLOEXEC) != 0) return;
    if (pipe2(in_pfd, O_CLOEXEC) != 0) {
        close(out_pfd[0]); close(out_pfd[1]);
        return;
    }

    pid_t pid = fork();
    if (pid < 0) {
        close(out_pfd[0]); close(out_pfd[1]);
        close(in_pfd[0]);  close(in_pfd[1]);
        return;
    }
    if (pid == 0) {
        reset_child_signals();
        close(out_pfd[0]);
        close(in_pfd[1]);
        dup2(in_pfd[0], 0);
        dup2(out_pfd[1], 1);
        int devnull = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (devnull >= 0) {
            dup2(devnull, 2);
            if (devnull > 2) close(devnull);
        }
        bool has_pcm_fd = false;
        if (d->pcm_pipe[1] >= 0 && dup2(d->pcm_pipe[1], 3) >= 0) {
            fcntl(3, F_SETFD, 0); /* Keep fd 3 open across exec! */
            has_pcm_fd = true;
        }
        if (in_pfd[0] > 3)  close(in_pfd[0]);
        if (out_pfd[1] > 3) close(out_pfd[1]);
        setenv("CLASSPATH", d->helper_dex_path, 1);
        if (has_pcm_fd) {
            execl("/system/bin/app_process", "app_process", "/system/bin",
                  "AudioWatchEvents", "watch", "--stdin-ctl", "--pcm-fd", "3", (char *)NULL);
        } else {
            execl("/system/bin/app_process", "app_process", "/system/bin",
                  "AudioWatchEvents", "watch", "--stdin-ctl", (char *)NULL);
        }
        _exit(127);
    }

    close(out_pfd[1]);
    close(in_pfd[0]);
    int fl = fcntl(in_pfd[1], F_GETFL, 0);
    if (fl >= 0) fcntl(in_pfd[1], F_SETFL, fl | O_NONBLOCK);

    d->helper_fd            = out_pfd[0];
    d->helper_in_fd         = in_pfd[1];
    d->helper_pid           = pid;
    d->helper_line_len      = 0;
    d->helper_next_spawn_ms = 0;

    struct epoll_event ev = { .events = EPOLLIN | EPOLLHUP | EPOLLERR, .data.fd = d->helper_fd };
    if (epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, d->helper_fd, &ev) != 0) {
        stop_helper_watch(d, false);
        return;
    }
    char bg_cmd[24];
    snprintf(bg_cmd, sizeof(bg_cmd), "bg_mode %d\n", d->state.config.routes.bg_enabled ? 1 : 0);
    (void)write_pipe_line(d->helper_in_fd, bg_cmd);
    daemon_log(d, "INFO", "started helper.dex watch pid=%d (pcm_fd=%d)",
               (int)pid, d->pcm_pipe[1] >= 0 ? 3 : -1);
}

/* ---- Parse helper.dex JSON events ("playback" & "capture_status") ---- */
static bool parse_streams_array(a2h_jscan_t *js, a2h_playback_state_t *pb) {
    if (!a2h_jscan_expect(js, '[')) return false;
    pb->stream_count = 0;
    if (a2h_jscan_expect(js, ']')) return true;
    for (;;) {
        if (!a2h_jscan_expect(js, '{')) return false;
        a2h_stream_info_t st;
        a2h_memset(&st, 0, sizeof(st));
        st.capture_allowed = true;
        if (!a2h_jscan_expect(js, '}')) {
            for (;;) {
                char k[32];
                if (!a2h_jscan_string(js, k, sizeof(k), NULL) || !a2h_jscan_expect(js, ':')) return false;
                int64_t iv = 0;
                double dv = 0.0;
                if (strcmp(k, "uid") == 0) {
                    if (!a2h_jscan_i64(js, &iv)) return false;
                    st.uid = (int32_t)iv;
                } else if (strcmp(k, "package") == 0) {
                    if (!a2h_jscan_string(js, st.package, sizeof(st.package), NULL)) return false;
                } else if (strcmp(k, "piid") == 0) {
                    if (!a2h_jscan_i64(js, &iv)) return false;
                    st.piid = (int32_t)iv;
                } else if (strcmp(k, "session") == 0) {
                    if (!a2h_jscan_i64(js, &iv)) return false;
                    st.session = (int32_t)iv;
                } else if (strcmp(k, "usage") == 0) {
                    if (!a2h_jscan_i64(js, &iv)) return false;
                    st.usage = (int32_t)iv;
                } else if (strcmp(k, "flags") == 0) {
                    if (!a2h_jscan_i64(js, &iv)) return false;
                    st.flags = (int32_t)iv;
                } else if (strcmp(k, "active") == 0) {
                    if (!a2h_jscan_bool(js, &st.active)) return false;
                } else if (strcmp(k, "foreground") == 0) {
                    if (!a2h_jscan_bool(js, &st.foreground)) return false;
                } else if (strcmp(k, "route") == 0) {
                    if (!a2h_jscan_string(js, st.route, sizeof(st.route), NULL)) return false;
                } else if (strcmp(k, "capture_allowed") == 0) {
                    if (!a2h_jscan_bool(js, &st.capture_allowed)) return false;
                } else if (strcmp(k, "gain_db") == 0) {
                    if (!a2h_jscan_double(js, &dv)) return false;
                    st.gain_db_centi = (int32_t)(dv * 100.0 + (dv >= 0.0 ? 0.5 : -0.5));
                } else {
                    if (!a2h_jscan_skip_value(js, 1)) return false;
                }
                if (a2h_jscan_expect(js, ',')) continue;
                if (!a2h_jscan_expect(js, '}')) return false;
                break;
            }
        }
        if (pb->stream_count < A2H_MAX_STREAMS) {
            pb->streams[pb->stream_count++] = st;
        }
        if (a2h_jscan_expect(js, ',')) continue;
        return a2h_jscan_expect(js, ']');
    }
}

static void handle_helper_line(daemon_t *d, const char *line, size_t len) {
    a2h_jscan_t js;
    a2h_jscan_init(&js, line, len);
    if (!a2h_jscan_expect(&js, '{')) return;

    char ev_type[32] = {0};
    char cap_detail[128] = {0};
    uint64_t ev_scope_gen = 0;
    a2h_playback_state_t pb = d->state.playback;
    pb.helper_connected = true;
    a2h_diag_l2_t l2 = d->state.diag.l2;
    bool has_streams_field = false;

    if (!a2h_jscan_expect(&js, '}')) {
        for (;;) {
            char key[40];
            if (!a2h_jscan_string(&js, key, sizeof(key), NULL) || !a2h_jscan_expect(&js, ':')) return;
            int64_t iv = 0;
            uint64_t uv = 0;
            if (strcmp(key, "event") == 0) {
                if (!a2h_jscan_string(&js, ev_type, sizeof(ev_type), NULL)) return;
            } else if (strcmp(key, "route") == 0) {
                if (!a2h_jscan_string(&js, pb.active_route, sizeof(pb.active_route), NULL)) return;
            } else if (strcmp(key, "audio_mode") == 0) {
                if (!a2h_jscan_i64(&js, &iv)) return;
                pb.audio_mode = (int32_t)iv;
            } else if (strcmp(key, "playing") == 0) {
                if (!a2h_jscan_bool(&js, &pb.playing)) return;
            } else if (strcmp(key, "active_players") == 0) {
                if (!a2h_jscan_i64(&js, &iv)) return;
                pb.active_players = (int32_t)iv;
            } else if (strcmp(key, "foreground_uid") == 0) {
                if (!a2h_jscan_i64(&js, &iv)) return;
                pb.foreground_uid = (int32_t)iv;
            } else if (strcmp(key, "vibrator_active") == 0) {
                if (!a2h_jscan_bool(&js, &pb.vibrator_active)) return;
            } else if (strcmp(key, "bt_codec") == 0) {
                if (!a2h_jscan_string(&js, pb.bt_codec, sizeof(pb.bt_codec), NULL)) return;
            } else if (strcmp(key, "bt_device") == 0) {
                if (!a2h_jscan_string(&js, pb.bt_device, sizeof(pb.bt_device), NULL)) return;
            } else if (strcmp(key, "usb_device") == 0) {
                if (!a2h_jscan_string(&js, pb.usb_device, sizeof(pb.usb_device), NULL)) return;
            } else if (strcmp(key, "usb_hires_direct") == 0) {
                if (!a2h_jscan_bool(&js, &pb.usb_hires_direct)) return;
            } else if (strcmp(key, "observed_at_ms") == 0) {
                if (!a2h_jscan_i64(&js, &pb.observed_at_ms)) return;
            } else if (strcmp(key, "haptic_media_enabled") == 0) {
                if (!a2h_jscan_bool(&js, &pb.system_haptic_media_enabled)) return;
                pb.has_haptic_setting = true;
            } else if (strcmp(key, "streams") == 0) {
                if (!parse_streams_array(&js, &pb)) return;
                has_streams_field = true;
            } else if (strcmp(key, "capture_state") == 0) {
                if (!a2h_jscan_string(&js, l2.capture_state, sizeof(l2.capture_state), NULL)) return;
            } else if (strcmp(key, "capture_rate_hz") == 0) {
                if (!a2h_jscan_u64(&js, &uv)) return;
                l2.capture_rate_hz = (uint32_t)uv;
            } else if (strcmp(key, "capture_channels") == 0) {
                if (!a2h_jscan_u64(&js, &uv)) return;
                l2.capture_channels = (uint32_t)uv;
            } else if (strcmp(key, "capture_clock_stable") == 0) {
                if (!a2h_jscan_bool(&js, &l2.capture_clock_stable)) return;
            } else if (strcmp(key, "raw_zero_windows") == 0) {
                if (!a2h_jscan_u64(&js, &uv)) return;
                l2.raw_zero_windows = (uint32_t)uv;
            } else if (strcmp(key, "scope_generation") == 0) {
                if (!a2h_jscan_u64(&js, &uv)) return;
                ev_scope_gen = uv;
                if (uv > l2.scope_generation) l2.scope_generation = uv;
            } else if (strcmp(key, "detail") == 0) {
                if (!a2h_jscan_string(&js, cap_detail, sizeof(cap_detail), NULL)) return;
            } else {
                if (!a2h_jscan_skip_value(&js, 1)) return;
            }
            if (a2h_jscan_expect(&js, ',')) continue;
            if (!a2h_jscan_expect(&js, '}')) return;
            break;
        }
    }

    if (strcmp(ev_type, "playback") == 0) {
        bool had_pending_timer = (d->route_pending_deadline_ms > 0);
        bool had_track_timer   = (d->track_grace_deadline_ms > 0);
        bool had_promo_timer   = (d->solo_promo_deadline_ms > 0);
        bool had_cap_timer     = (d->capture_stop_deadline_ms > 0);
        d->helper_ever_connected = true;
        d->helper_fail_streak = 0;
        if (!has_streams_field && !pb.playing) pb.stream_count = 0;
        refresh_alsa_and_l3(d);
        d->state.playback = pb;
        bool triggered_here = false;
        evaluate_and_drive_policy_ex(d, &triggered_here);
        if (d->deferred_boot_trigger) {
            d->deferred_boot_trigger = false;
            if (!triggered_here) {
                trigger_hal_reeval(d);
            }
        }
        persist_and_broadcast_state(d);
        if (had_pending_timer || d->route_pending_deadline_ms > 0 ||
            had_track_timer || d->track_grace_deadline_ms > 0 ||
            had_promo_timer || d->solo_promo_deadline_ms > 0 ||
            had_cap_timer || d->capture_stop_deadline_ms > 0) {
            schedule_steady_or_backoff_timer(d);
        }
    } else if (strcmp(ev_type, "capture_status") == 0) {
        d->helper_ever_connected = true;
        d->helper_fail_streak = 0;
        d->state.diag.l2.capture_rate_hz      = l2.capture_rate_hz;
        d->state.diag.l2.capture_channels     = l2.capture_channels;
        if (strcmp(l2.capture_state, "idle") == 0 ||
            (!d->capture_started && !d->path2_armed && strcmp(l2.capture_state, "error") != 0)) {
            reset_l2_capture_idle(&d->state.diag.l2);
        } else {
            d->state.diag.l2.capture_clock_stable = l2.capture_clock_stable;
            d->state.diag.l2.raw_zero_windows     = l2.raw_zero_windows;
            a2h_strlcpy(d->state.diag.l2.capture_state, l2.capture_state,
                        sizeof(d->state.diag.l2.capture_state));
        }

        bool is_stopped = false;
        /* Note: bounded 1x/30s BT consecutive-zero auto-rearm is owned exclusively by
         * PreMixCaptureEngine (consecZeroWindows >= 20L). Never rearm on cumulative raw_zero_windows! */
        if (strcmp(l2.capture_state, "error") == 0) {
            if (ev_scope_gen == 0 || ev_scope_gen == d->scope_gen) {
                d->capture_started = false;
            }
            is_stopped = true;
            daemon_log(d, "WARN", "helper capture error scope=%llu detail=%s",
                       (unsigned long long)ev_scope_gen, cap_detail[0] ? cap_detail : "unknown");
        } else if (strcmp(l2.capture_state, "idle") == 0) {
            if (d->capture_started && (ev_scope_gen == 0 || ev_scope_gen == d->scope_gen)) {
                d->capture_started = false;
            }
            is_stopped = true;
        }
        if (is_stopped && d->capture_stopping && !d->capture_started) {
            d->capture_stopping         = false;
            d->capture_stop_deadline_ms = 0;
            if (!d->path2_armed && !d->state.diag.l3.lease_held && !d->pending_path1_reeval) {
                refresh_alsa_and_l3(d);
                a2h_policy_solo_promo_reset(&d->solo_promo);
                d->solo_promo_deadline_ms = 0;
                evaluate_and_drive_policy(d);
            }
            schedule_steady_or_backoff_timer(d);
        }
        persist_and_broadcast_state(d);
    }
}

static void on_helper_readable(daemon_t *d) {
    char tmp[2048];
    for (;;) {
        ssize_t n = read(d->helper_fd, tmp, sizeof(tmp));
        if (n > 0) {
            for (ssize_t i = 0; i < n; i++) {
                if (tmp[i] == '\n') {
                    d->helper_line[d->helper_line_len] = '\0';
                    handle_helper_line(d, d->helper_line, d->helper_line_len);
                    d->helper_line_len = 0;
                } else if (tmp[i] != '\r' && d->helper_line_len + 1u < sizeof(d->helper_line)) {
                    d->helper_line[d->helper_line_len++] = tmp[i];
                }
            }
        } else if (n == 0 || (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
            bool was_connected = d->state.playback.helper_connected;
            stop_helper_watch(d, false);
            if (d->path2_armed && d->dsp_in_fd >= 0) {
                if (write_pipe_line(d->dsp_in_fd, "release\n")) {
                    d->pending_path1_reeval = true;
                }
                d->path2_armed = false;
                d->path2_yielded = false;
            }
            d->path2_arm_retry_ms = 0;
            d->path2_arm_retry_count = 0;
            d->active_uid_count = 0;
            d->route_pending_deadline_ms = 0;
            d->route_hyst.pending_since_ms = 0;
            a2h_policy_solo_promo_reset(&d->solo_promo);
            d->solo_promo_deadline_ms = 0;
            refresh_alsa_and_l3(d);
            refresh_honest_l4_stock_sink(d);
            if (!was_connected && !d->helper_ever_connected && !is_boot_completed()) {
                d->helper_waiting_boot = true;
                if (d->helper_boot_wait_start_ms == 0) {
                    d->helper_boot_wait_start_ms = a2h_now_mono_ms();
                }
                d->helper_next_spawn_ms = 0;
                daemon_log(d, "INFO", "helper.dex exited before boot completed; waiting for sys.boot_completed=1");
            } else if (!was_connected && !d->helper_ever_connected && !d->helper_boot_reattach_used) {
                d->helper_boot_reattach_used = true;
                d->helper_next_spawn_ms = a2h_now_mono_ms() + HELPER_BOOT_REATTACH_MS;
                daemon_log(d, "INFO", "helper.dex initial attach deferred (AudioService warming up); single re-attach in %llds",
                           (long long)(HELPER_BOOT_REATTACH_MS / 1000LL));
            } else {
                d->helper_fail_streak++;
                if (d->helper_fail_streak <= MAX_HELPER_FAILS) {
                    int shift = (d->helper_fail_streak - 1 < 4) ? (d->helper_fail_streak - 1) : 4;
                    int64_t delay = 5000LL << shift;
                    daemon_log(d, "WARN", "helper.dex watch pipe closed (streak=%d); respawn in %llds",
                               d->helper_fail_streak, (long long)(delay / 1000LL));
                    d->helper_next_spawn_ms = a2h_now_mono_ms() + delay;
                } else {
                    daemon_log(d, "WARN", "helper.dex watch exceeded %d consecutive failures; pausing until reprobe",
                               MAX_HELPER_FAILS);
                    d->helper_next_spawn_ms = 0;
                }
            }
            persist_and_broadcast_state(d);
            schedule_steady_or_backoff_timer(d);
            return;
        } else {
            break;
        }
    }
}

/* ---- Parse a2h_dsp stdout JSON events ("dsp_status", "scope_parked", "dsp_error") ---- */
static bool parse_dsp_l3_obj(a2h_jscan_t *js, a2h_diag_l3_t *l3) {
    if (!a2h_jscan_expect(js, '{')) return false;
    if (a2h_jscan_expect(js, '}')) return true;
    for (;;) {
        char k[40];
        if (!a2h_jscan_string(js, k, sizeof(k), NULL) || !a2h_jscan_expect(js, ':')) return false;
        int64_t iv = 0;
        uint64_t uv = 0;
        if (strcmp(k, "guardian_pid") == 0) {
            if (!a2h_jscan_i64(js, &iv)) return false;
            l3->guardian_pid = (int32_t)iv;
        } else if (strcmp(k, "lease_held") == 0) {
            if (!a2h_jscan_bool(js, &l3->lease_held)) return false;
        } else if (strcmp(k, "lease_owner") == 0) {
            if (!a2h_jscan_string(js, l3->lease_owner, sizeof(l3->lease_owner), NULL)) return false;
        } else if (strcmp(k, "lease_generation") == 0) {
            if (!a2h_jscan_u64(js, &uv)) return false;
            l3->lease_generation = uv;
        } else if (strcmp(k, "busy_foreign") == 0) {
            if (!a2h_jscan_bool(js, &l3->busy_foreign)) return false;
        } else if (strcmp(k, "haptics_source") == 0) {
            if (!a2h_jscan_string(js, l3->haptics_source, sizeof(l3->haptics_source), NULL)) return false;
        } else if (strcmp(k, "asp_a2h_slot") == 0) {
            if (!a2h_jscan_string(js, l3->asp_a2h_slot, sizeof(l3->asp_a2h_slot), NULL)) return false;
        } else if (strcmp(k, "asp_pcm_slot") == 0) {
            if (!a2h_jscan_string(js, l3->asp_pcm_slot, sizeof(l3->asp_pcm_slot), NULL)) return false;
        } else if (strcmp(k, "dl3_ch3_on") == 0) {
            if (!a2h_jscan_bool(js, &l3->dl3_ch3_on)) return false;
        } else if (strcmp(k, "dl3_ch4_on") == 0) {
            if (!a2h_jscan_bool(js, &l3->dl3_ch4_on)) return false;
        } else if (strcmp(k, "cs35l43_isolation_ok") == 0) {
            if (!a2h_jscan_bool(js, &l3->cs35l43_isolation_ok)) return false;
        } else if (strcmp(k, "cs35l43_checks_passed") == 0) {
            if (!a2h_jscan_u64(js, &uv)) return false;
            l3->cs35l43_checks_passed = (uint32_t)uv;
        } else if (strcmp(k, "cs35l43_checks_total") == 0) {
            if (!a2h_jscan_u64(js, &uv)) return false;
            l3->cs35l43_checks_total = (uint32_t)uv;
        } else if (strcmp(k, "cs35l43_failed_control") == 0) {
            if (!a2h_jscan_string(js, l3->cs35l43_failed_control, sizeof(l3->cs35l43_failed_control), NULL)) return false;
        } else {
            if (!a2h_jscan_skip_value(js, 1)) return false;
        }
        if (a2h_jscan_expect(js, ',')) continue;
        return a2h_jscan_expect(js, '}');
    }
}

static bool parse_dsp_l4_obj(a2h_jscan_t *js, a2h_diag_l4_t *l4) {
    if (!a2h_jscan_expect(js, '{')) return false;
    if (a2h_jscan_expect(js, '}')) return true;
    for (;;) {
        char k[40];
        if (!a2h_jscan_string(js, k, sizeof(k), NULL) || !a2h_jscan_expect(js, ':')) return false;
        int64_t iv = 0;
        uint64_t uv = 0;
        if (strcmp(k, "active_sink") == 0) {
            if (!a2h_jscan_string(js, l4->active_sink, sizeof(l4->active_sink), NULL)) return false;
        } else if (strcmp(k, "fallback_active") == 0) {
            if (!a2h_jscan_bool(js, &l4->fallback_active)) return false;
        } else if (strcmp(k, "fallback_reason") == 0) {
            if (!a2h_jscan_string(js, l4->fallback_reason, sizeof(l4->fallback_reason), NULL)) return false;
        } else if (strcmp(k, "pcm_device") == 0) {
            if (!a2h_jscan_string(js, l4->pcm_device, sizeof(l4->pcm_device), NULL)) return false;
        } else if (strcmp(k, "pcm_state") == 0) {
            if (!a2h_jscan_string(js, l4->pcm_state, sizeof(l4->pcm_state), NULL)) return false;
        } else if (strcmp(k, "appl_ptr") == 0) {
            if (!a2h_jscan_u64(js, &l4->appl_ptr)) return false;
        } else if (strcmp(k, "hw_ptr") == 0) {
            if (!a2h_jscan_u64(js, &l4->hw_ptr)) return false;
        } else if (strcmp(k, "submitted_frames") == 0) {
            if (!a2h_jscan_u64(js, &l4->submitted_frames)) return false;
        } else if (strcmp(k, "played_frames") == 0) {
            if (!a2h_jscan_u64(js, &l4->played_frames)) return false;
        } else if (strcmp(k, "queued_frames") == 0) {
            if (!a2h_jscan_u64(js, &uv)) return false;
            l4->queued_frames = (uint32_t)uv;
        } else if (strcmp(k, "xrun_count") == 0) {
            if (!a2h_jscan_u64(js, &uv)) return false;
            l4->xrun_count = (uint32_t)uv;
        } else if (strcmp(k, "delay_comp_ms") == 0) {
            if (!a2h_jscan_u64(js, &uv)) return false;
            l4->delay_comp_ms = (uint32_t)uv;
        } else if (strcmp(k, "vibe_state") == 0) {
            if (!a2h_jscan_i64(js, &iv)) return false;
            l4->vibe_state = (int32_t)iv;
        } else if (strcmp(k, "observed_at_ms") == 0) {
            if (!a2h_jscan_i64(js, &l4->observed_at_ms)) return false;
        } else {
            if (!a2h_jscan_skip_value(js, 1)) return false;
        }
        if (a2h_jscan_expect(js, ',')) continue;
        return a2h_jscan_expect(js, '}');
    }
}

static void handle_dsp_line(daemon_t *d, const char *line, size_t len) {
    a2h_jscan_t js;
    a2h_jscan_init(&js, line, len);
    if (!a2h_jscan_expect(&js, '{')) return;

    char ev_type[32] = {0};
    char err_code[64] = {0};
    char err_msg[256] = {0};
    uint64_t parked_gen = 0;
    a2h_diag_l3_t l3 = d->state.diag.l3;
    a2h_diag_l4_t l4 = d->state.diag.l4;

    if (!a2h_jscan_expect(&js, '}')) {
        for (;;) {
            char key[32];
            if (!a2h_jscan_string(&js, key, sizeof(key), NULL) || !a2h_jscan_expect(&js, ':')) return;
            if (strcmp(key, "event") == 0) {
                if (!a2h_jscan_string(&js, ev_type, sizeof(ev_type), NULL)) return;
            } else if (strcmp(key, "l3") == 0) {
                if (!parse_dsp_l3_obj(&js, &l3)) return;
            } else if (strcmp(key, "l4") == 0) {
                if (!parse_dsp_l4_obj(&js, &l4)) return;
            } else if (strcmp(key, "scope_gen") == 0) {
                if (!a2h_jscan_u64(&js, &parked_gen)) return;
            } else if (strcmp(key, "code") == 0) {
                if (!a2h_jscan_string(&js, err_code, sizeof(err_code), NULL)) return;
            } else if (strcmp(key, "message") == 0) {
                if (!a2h_jscan_string(&js, err_msg, sizeof(err_msg), NULL)) return;
            } else {
                if (!a2h_jscan_skip_value(&js, 1)) return;
            }
            if (a2h_jscan_expect(&js, ',')) continue;
            if (!a2h_jscan_expect(&js, '}')) return;
            break;
        }
    }

    if (strcmp(ev_type, "scope_parked") == 0) {
        if (d->helper_in_fd >= 0 && parked_gen > 0) {
            char ack[64];
            snprintf(ack, sizeof(ack), "scope_ack %llu\n", (unsigned long long)parked_gen);
            (void)write_pipe_line(d->helper_in_fd, ack);
        }
    } else if (strcmp(ev_type, "dsp_status") == 0) {
        d->dsp_fail_streak = 0;
        l3.dsp_connected = true;
        l3.dsp_pid       = (int32_t)d->dsp_pid;
        l3.cs35l43_state[0] = '\0';
        if (l3.lease_held) {
            d->path2_arm_retry_count = 0;
            d->path2_arm_retry_ms    = 0;
            l3.busy_foreign          = false;
            l3.cs35l43_checked       = (l3.cs35l43_isolation_ok ||
                                        l3.cs35l43_checks_passed > 0u ||
                                        l3.cs35l43_failed_control[0] != '\0');
            a2h_strlcpy(l3.cs35l43_state, a2h_l3_cs35l43_state_str(&l3), sizeof(l3.cs35l43_state));
            if (d->state.last_error.has_error &&
                (strcmp(d->state.last_error.code, "BUSY_UNKNOWN_OWNER") == 0 ||
                 strcmp(d->state.last_error.code, "IO_ERROR") == 0 ||
                 strcmp(d->state.last_error.code, "XRUN_LIMIT") == 0)) {
                d->state.last_error.has_error = false;
                d->state.last_error.code[0] = '\0';
                d->state.last_error.message[0] = '\0';
            }
            d->state.diag.l3 = l3;
        } else {
            /* Do NOT overwrite L3 with a2h_dsp's blank 0/12 snapshot on idle/release; refresh read-only ALSA! */
            d->state.diag.l3.dsp_connected    = true;
            d->state.diag.l3.dsp_pid          = l3.dsp_pid;
            d->state.diag.l3.guardian_pid     = 0;
            d->state.diag.l3.lease_held       = false;
            d->state.diag.l3.lease_generation = l3.lease_generation;
            d->state.diag.l3.busy_foreign     = l3.busy_foreign;
            a2h_strlcpy(d->state.diag.l3.lease_owner, "none", sizeof(d->state.diag.l3.lease_owner));
            refresh_alsa_and_l3(d);
        }
        d->state.diag.l4 = l4;
        /* Honest L4 active_sink when Path 2 is not armed (requires live read-only Haptics Source == "A2H") */
        refresh_honest_l4_stock_sink(d);
        if (!l3.lease_held && d->pending_path1_reeval) {
            d->pending_path1_reeval = false;
            a2h_policy_solo_promo_reset(&d->solo_promo);
            d->solo_promo_deadline_ms = 0;
            bool reeval_triggered = false;
            evaluate_and_drive_policy_ex(d, &reeval_triggered);
            if (!reeval_triggered && !d->path2_armed && !d->stock_pool_suppressed &&
                d->state.diag.l2.active_path == A2H_PATH_SPEAKER_FAST &&
                d->state.playback.playing) {
                trigger_hal_reeval(d);
            }
            if (d->solo_promo_deadline_ms > 0 || d->capture_stop_deadline_ms > 0) {
                schedule_steady_or_backoff_timer(d);
            }
        }
        persist_and_broadcast_state(d);
    } else if (strcmp(ev_type, "dsp_error") == 0) {
        daemon_log(d, "WARN", "a2h_dsp error code=%s msg=%s", err_code, err_msg);
        d->pending_path1_reeval = false;
        if (strcmp(err_code, "BUSY_UNKNOWN_OWNER") == 0) {
            d->state.diag.l3.busy_foreign = true;
            d->path2_armed   = false;
            d->path2_yielded = false;
            if (d->state.diag.l2.active_path == A2H_PATH_ISOLATED_DSP &&
                d->path2_arm_retry_count < MAX_PATH2_ARM_RETRY) {
                d->path2_arm_retry_count++;
                d->path2_arm_retry_ms = a2h_now_mono_ms() + 500LL;
                if (d->stock_pool_suppressed &&
                    (d->path2_arm_retry_count == 1 || d->path2_arm_retry_count == 3)) {
                    trigger_hal_reeval(d);
                }
                daemon_log(d, "INFO", "Path2 ARM busy (attempt %d/%d); retrying in 500ms",
                           d->path2_arm_retry_count, MAX_PATH2_ARM_RETRY);
                schedule_steady_or_backoff_timer(d);
            }
        } else if (strcmp(err_code, "ISOLATION_FAIL") == 0) {
            d->state.diag.l3.cs35l43_checked      = true;
            d->state.diag.l3.cs35l43_isolation_ok = false;
            a2h_strlcpy(d->state.diag.l3.cs35l43_state, "fail",
                        sizeof(d->state.diag.l3.cs35l43_state));
            if (err_msg[0]) {
                a2h_strlcpy(d->state.diag.l3.cs35l43_failed_control, err_msg,
                            sizeof(d->state.diag.l3.cs35l43_failed_control));
            }
            d->path2_armed   = false;
            d->path2_yielded = false;
        } else {
            /* XRUN_LIMIT / IO_ERROR / any other unarm error from a2h_dsp: never stay falsely armed! */
            d->path2_armed   = false;
            d->path2_yielded = false;
            if (d->state.diag.l2.active_path == A2H_PATH_ISOLATED_DSP &&
                strcmp(err_code, "IO_ERROR") == 0 &&
                d->path2_arm_retry_count < 3) {
                d->path2_arm_retry_count++;
                d->path2_arm_retry_ms = a2h_now_mono_ms() + 1000LL;
                schedule_steady_or_backoff_timer(d);
            }
        }
        d->state.last_error.has_error = true;
        a2h_strlcpy(d->state.last_error.code, err_code[0] ? err_code : "DSP_ERROR",
                    sizeof(d->state.last_error.code));
        a2h_strlcpy(d->state.last_error.message, err_msg[0] ? err_msg : "DSP hardware error",
                    sizeof(d->state.last_error.message));
        persist_and_broadcast_state(d);
    }
}

static void on_dsp_readable(daemon_t *d) {
    char tmp[1024];
    for (;;) {
        ssize_t n = read(d->dsp_fd, tmp, sizeof(tmp));
        if (n > 0) {
            for (ssize_t i = 0; i < n; i++) {
                if (tmp[i] == '\n') {
                    d->dsp_line[d->dsp_line_len] = '\0';
                    handle_dsp_line(d, d->dsp_line, d->dsp_line_len);
                    d->dsp_line_len = 0;
                } else if (tmp[i] != '\r' && d->dsp_line_len + 1u < sizeof(d->dsp_line)) {
                    d->dsp_line[d->dsp_line_len++] = tmp[i];
                }
            }
        } else if (n == 0 || (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
            stop_dsp_child(d, false);
            if (d->helper_in_fd >= 0) {
                (void)write_pipe_line(d->helper_in_fd, "capture_stop\n");
            }
            d->capture_started          = false;
            d->capture_stopping         = false;
            d->capture_stop_deadline_ms = 0;
            if (d->stock_pool_suppressed &&
                d->state.diag.l2.active_path != A2H_PATH_ISOLATED_DSP &&
                d->state.diag.l2.active_path != A2H_PATH_PAUSE_GATE) {
                a2h_policy_solo_promo_reset(&d->solo_promo);
                d->solo_promo_deadline_ms = 0;
                evaluate_and_drive_policy(d);
            }
            d->dsp_fail_streak++;
            if (d->dsp_fail_streak <= MAX_DSP_FAILS) {
                int64_t delay = 3000LL << ((d->dsp_fail_streak - 1 < 3) ? (d->dsp_fail_streak - 1) : 3);
                d->dsp_next_spawn_ms = a2h_now_mono_ms() + delay;
                daemon_log(d, "WARN", "a2h_dsp pipe closed (streak=%d); retry in %llds",
                           d->dsp_fail_streak, (long long)(delay / 1000LL));
            } else {
                d->dsp_next_spawn_ms = 0;
                daemon_log(d, "WARN", "a2h_dsp exceeded %d failures; paused until reprobe", MAX_DSP_FAILS);
            }
            persist_and_broadcast_state(d);
            schedule_steady_or_backoff_timer(d);
            return;
        } else {
            break;
        }
    }
}

/* ---- UDS Client Request Handling ---- */
static void send_json_reply(daemon_t *d, client_t *c, bool ok, int code, const char *err_code,
                            const char *err_msg, const char *raw_data_json) {
    size_t raw_len = raw_data_json ? strlen(raw_data_json) : 2u;
    size_t need = raw_len + 512u;
    char *out = d->wire_scratch;
    size_t cap = sizeof(d->wire_scratch);
    bool heap_used = false;
    if (need > cap) {
        out = (char *)malloc(need);
        if (!out) return;
        cap = need;
        heap_used = true;
    }

    a2h_jbuf_t jb;
    a2h_jbuf_init(&jb, out, cap - 1u);
    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "ok", false);   a2h_jbuf_bool(&jb, ok);
    a2h_jbuf_key(&jb, "code", true);  a2h_jbuf_i64(&jb, code);
    if (ok) {
        a2h_jbuf_key(&jb, "data", true);
        a2h_jbuf_raw(&jb, raw_data_json ? raw_data_json : "{}");
    } else {
        a2h_jbuf_key(&jb, "error", true);   a2h_jbuf_str(&jb, err_code ? err_code : "error");
        a2h_jbuf_key(&jb, "message", true); a2h_jbuf_str(&jb, err_msg ? err_msg : "command failed");
        if (raw_data_json) {
            a2h_jbuf_key(&jb, "data", true);
            a2h_jbuf_raw(&jb, raw_data_json);
        }
    }
    a2h_jbuf_ch(&jb, '}');
    a2h_jbuf_ch(&jb, '\n');

    if (!jb.overflow &&
        a2h_ipc_write_all(c->fd, out, jb.len, A2H_IPC_REPLY_TIMEOUT_MS) != A2H_RC_OK) {
        close_client(d, c);
    }
    if (heap_used) free(out);
}

static void run_dsp_probe_readonly(daemon_t *d, char *out, size_t cap) {
    out[0] = '\0';
    if (access(d->dsp_bin_path, X_OK) != 0) return;
    char *argv[] = {
        d->dsp_bin_path, "--probe-only", "--runtime-dir", d->runtime_dir, NULL
    };
    int ec = 0;
    (void)run_bounded_capture(argv, out, cap, 2500, &ec);
}

static void build_diag_json(daemon_t *d, char *out, size_t cap) {
    char *pr_json  = (char *)malloc(16384);
    char *dsp_pr   = (char *)malloc(4096);
    char *lg_json  = (char *)malloc(24576);
    if (!pr_json || !dsp_pr || !lg_json) {
        free(pr_json); free(dsp_pr); free(lg_json);
        a2h_strlcpy(out, "{}", cap);
        return;
    }
    pr_json[0] = dsp_pr[0] = lg_json[0] = '\0';

    refresh_alsa_and_l3(d);
    refresh_honest_l4_stock_sink(d);
    d->state.updated_at_ms = a2h_now_epoch_ms();
    update_pool_metrics(d);
    sync_dsp_backend_view_and_routes(d);
    d->state_scratch[0] = '\0';
    (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
    run_dsp_probe_readonly(d, dsp_pr, 4096);
    (void)a2h_probe_to_json(&d->state.hal, d->state.routes, dsp_pr[0] == '{' ? dsp_pr : NULL,
                            pr_json, 16384, NULL);
    a2h_logs_read_tail_json(d->log_path, 200, lg_json, 24576);
    (void)a2h_diag_format_json(d->state_scratch, pr_json, lg_json, out, cap);

    free(pr_json);
    free(dsp_pr);
    free(lg_json);
}

static void handle_client_command(daemon_t *d, client_t *c, const char *req, size_t len) {
    a2h_jscan_t js;
    a2h_jscan_init(&js, req, len);
    if (!a2h_jscan_expect(&js, '{')) {
        send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_json", "request must be JSON object", NULL);
        return;
    }

    char cmd[32] = {0};
    char mode_arg[24] = {0};
    char sink_arg[24] = "auto";
    bool force_arg = false;
    int64_t lines_arg = 120;
    int64_t duration_arg = 300;
    const char *payload_ptr = NULL;
    size_t payload_len = 0;

    if (!a2h_jscan_expect(&js, '}')) {
        for (;;) {
            char key[32];
            if (!a2h_jscan_string(&js, key, sizeof(key), NULL) || !a2h_jscan_expect(&js, ':')) {
                send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_json", "bad request syntax", NULL);
                return;
            }
            if (strcmp(key, "cmd") == 0) {
                if (!a2h_jscan_string(&js, cmd, sizeof(cmd), NULL)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_cmd", "cmd must be string", NULL);
                    return;
                }
            } else if (strcmp(key, "mode") == 0) {
                if (!a2h_jscan_string(&js, mode_arg, sizeof(mode_arg), NULL)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_mode", "mode must be string", NULL);
                    return;
                }
            } else if (strcmp(key, "sink") == 0) {
                if (!a2h_jscan_string(&js, sink_arg, sizeof(sink_arg), NULL)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_sink", "sink must be string", NULL);
                    return;
                }
            } else if (strcmp(key, "duration_ms") == 0) {
                if (!a2h_jscan_i64(&js, &duration_arg)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_duration", "duration_ms must be int", NULL);
                    return;
                }
            } else if (strcmp(key, "force") == 0) {
                if (!a2h_jscan_bool(&js, &force_arg)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_force", "force must be bool", NULL);
                    return;
                }
            } else if (strcmp(key, "lines") == 0) {
                if (!a2h_jscan_i64(&js, &lines_arg)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_lines", "lines must be int", NULL);
                    return;
                }
            } else if (strcmp(key, "payload") == 0) {
                if (!a2h_jscan_capture_raw(&js, &payload_ptr, &payload_len)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_payload", "payload invalid", NULL);
                    return;
                }
            } else {
                if (!a2h_jscan_skip_value(&js, 1)) {
                    send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_json", "bad value", NULL);
                    return;
                }
            }
            if (a2h_jscan_expect(&js, ',')) continue;
            if (!a2h_jscan_expect(&js, '}')) {
                send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_json", "unterminated request", NULL);
                return;
            }
            break;
        }
    }

    if (strcmp(cmd, "status") == 0) {
        refresh_alsa_and_l3(d);
        refresh_honest_l4_stock_sink(d);
        d->state.updated_at_ms = a2h_now_epoch_ms();
        update_pool_metrics(d);
        sync_dsp_backend_view_and_routes(d);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
    } else if (strcmp(cmd, "watch") == 0) {
        c->is_watch = true;
        free(c->inbuf);
        c->inbuf = NULL; c->incap = 0; c->inlen = 0;

        refresh_alsa_and_l3(d);
        refresh_honest_l4_stock_sink(d);
        d->state.updated_at_ms = a2h_now_epoch_ms();
        update_pool_metrics(d);
        sync_dsp_backend_view_and_routes(d);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        int n = snprintf(d->wire_scratch, sizeof(d->wire_scratch),
                         "{\"ok\":true,\"code\":0,\"event\":\"state\",\"data\":%s}\n",
                         d->state_scratch);
        if (n > 0 && (size_t)n < sizeof(d->wire_scratch)) {
            if (a2h_ipc_write_all(c->fd, d->wire_scratch, (size_t)n, A2H_IPC_REPLY_TIMEOUT_MS) != A2H_RC_OK) {
                close_client(d, c);
            }
        }
    } else if (strcmp(cmd, "commit") == 0) {
        if (!payload_ptr || payload_len == 0) {
            send_json_reply(d, c, false, A2H_RC_INVALID, "missing_payload", "commit requires payload", NULL);
            return;
        }
        uint32_t max_b = d->state.hal.tier0.buf_stride ? d->state.hal.tier0.buf_stride : A2H_DEFAULT_POOL_MAX;
        a2h_config_t next_cfg;
        char ecode[64] = {0}, emsg[192] = {0};
        int crc = a2h_config_apply_commit_json(payload_ptr, payload_len, &d->state.config,
                                               max_b, &next_cfg, ecode, sizeof(ecode), emsg, sizeof(emsg));
        if (crc != A2H_RC_OK) {
            send_json_reply(d, c, false, crc, ecode, emsg, NULL);
            return;
        }
        if (a2h_config_save_atomic(d->config_dir, &next_cfg) != A2H_RC_OK) {
            send_json_reply(d, c, false, A2H_RC_IO, "storage_write_failed", "failed to write config.json", NULL);
            return;
        }
        d->state.config = next_cfg;
        int arc = reconcile_apply(d, false, false);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        if (arc == A2H_RC_OK) {
            send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
        } else {
            send_json_reply(d, c, false, arc, d->state.last_error.code, d->state.last_error.message, d->state_scratch);
        }
    } else if (strcmp(cmd, "set_mode") == 0 || strcmp(cmd, "toggle_mode") == 0 || strcmp(cmd, "toggle_bg") == 0) {
        a2h_config_t next_cfg = d->state.config;
        if (strcmp(cmd, "toggle_bg") == 0) {
            next_cfg.routes.bg_enabled = !next_cfg.routes.bg_enabled;
        } else if (strcmp(cmd, "toggle_mode") == 0) {
            if (next_cfg.mode == A2H_MODE_GLOBAL || next_cfg.mode == A2H_MODE_OFF) {
                next_cfg.mode = A2H_MODE_WHITELIST;
            } else {
                next_cfg.mode = A2H_MODE_GLOBAL;
            }
        } else {
            if (strcmp(mode_arg, "global") == 0)         next_cfg.mode = A2H_MODE_GLOBAL;
            else if (strcmp(mode_arg, "whitelist") == 0) next_cfg.mode = A2H_MODE_WHITELIST;
            else if (strcmp(mode_arg, "off") == 0)       next_cfg.mode = A2H_MODE_OFF;
            else {
                send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_mode", "expected global|whitelist|off", NULL);
                return;
            }
        }
        next_cfg.revision = d->state.config.revision + 1u;
        if (a2h_config_save_atomic(d->config_dir, &next_cfg) != A2H_RC_OK) {
            send_json_reply(d, c, false, A2H_RC_IO, "storage_write_failed", "failed to save config.json", NULL);
            return;
        }
        d->state.config = next_cfg;
        int arc = reconcile_apply(d, false, false);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        if (arc == A2H_RC_OK) {
            send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
        } else {
            send_json_reply(d, c, false, arc, d->state.last_error.code, d->state.last_error.message, d->state_scratch);
        }
    } else if (strcmp(cmd, "apply") == 0) {
        int arc = reconcile_apply(d, force_arg, false);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        if (arc == A2H_RC_OK) send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
        else send_json_reply(d, c, false, arc, d->state.last_error.code, d->state.last_error.message, d->state_scratch);
    } else if (strcmp(cmd, "reprobe") == 0) {
        if (d->helper_fd < 0) {
            d->helper_waiting_boot = false;
            d->helper_fail_streak = 0;
            start_helper_watch(d);
        }
        d->dsp_fail_streak = 0;
        int arc = reconcile_apply(d, true, true);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        if (arc == A2H_RC_OK) send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
        else send_json_reply(d, c, false, arc, d->state.last_error.code, d->state.last_error.message, d->state_scratch);
    } else if (strcmp(cmd, "rollback") == 0) {
        /* Stop Path 2 & release ALSA hardware lease BEFORE HAL rollback */
        if (d->helper_in_fd >= 0) (void)write_pipe_line(d->helper_in_fd, "capture_stop\n");
        d->capture_started          = false;
        d->capture_stopping         = false;
        d->capture_stop_deadline_ms = 0;
        d->active_uid_count = 0;
        d->route_pending_deadline_ms = 0;
        d->route_hyst.pending_since_ms = 0;
        a2h_policy_solo_promo_reset(&d->solo_promo);
        d->solo_promo_deadline_ms = 0;
        stop_dsp_child(d, true);

        if (!d->state.hal.valid || !a2h_hal_pid_alive_same(d->state.hal.pid, d->state.hal.starttime_ticks)) {
            a2h_hal_discover_live(&d->state.hal, d->runtime_dir);
            attach_hal_pidfd(d, d->state.hal.pid, d->state.hal.starttime_ticks);
        }
        a2h_route_result_t rres;
        int rrc = a2h_backend_speaker()->rollback(&d->state.hal, &rres);
        if (rrc == A2H_RC_OK) {
            d->state.config.mode = A2H_MODE_OFF;
            d->state.config.revision++;
            (void)a2h_config_save_atomic(d->config_dir, &d->state.config);
            d->state.desired_revision  = d->state.config.revision;
            d->state.applied_revision  = d->state.config.revision;
            d->state.verified_revision = d->state.config.revision;
            d->state.rollback_armed    = false;
            d->stock_pool_suppressed   = false;
            d->state.diag.l1.stock_suppressed_for_path2 = false;
            d->state.diag.l1.pool_mode_effective        = A2H_MODE_OFF;
            d->state.sync_state        = A2H_SYNC_READY_IDLE;
            d->state.last_error.has_error = false;
            d->state.diag.l2.active_path = A2H_PATH_NONE;
            reset_l2_capture_idle(&d->state.diag.l2);
            a2h_strlcpy(d->state.diag.l2.block_reason, "MODE_OFF", sizeof(d->state.diag.l2.block_reason));
            a2h_strlcpy(d->state.diag.l4.active_sink, "none", sizeof(d->state.diag.l4.active_sink));
            refresh_alsa_and_l3(d);
            a2h_route_status_t *rs = &d->state.routes[A2H_ROUTE_SPEAKER];
            rs->cap = rres.cap; rs->active = false; rs->verified = true;
            a2h_strlcpy(rs->code, rres.code, sizeof(rs->code));
            a2h_strlcpy(rs->detail, rres.detail, sizeof(rs->detail));
            daemon_log(d, "INFO", "rolled back to stock is_A2H_app, released DSP lease, set mode=off");
            trigger_hal_reeval(d);
            persist_and_broadcast_state(d);
            (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
            send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
        } else {
            d->state.last_error.has_error = true;
            a2h_strlcpy(d->state.last_error.code, rres.code, sizeof(d->state.last_error.code));
            a2h_strlcpy(d->state.last_error.message, rres.detail, sizeof(d->state.last_error.message));
            persist_and_broadcast_state(d);
            (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
            send_json_reply(d, c, false, rrc, rres.code, rres.detail, d->state_scratch);
        }
    } else if (strcmp(cmd, "probe") == 0) {
        a2h_hal_ctx_t pr_hal;
        a2h_memset(&pr_hal, 0, sizeof(pr_hal));
        a2h_strlcpy(pr_hal.module_dir, d->module_dir, sizeof(pr_hal.module_dir));
        a2h_hal_discover_live_ex(&pr_hal, d->runtime_dir, false);
        a2h_route_status_t pr_routes[A2H_ROUTE_COUNT];
        a2h_memset(pr_routes, 0, sizeof(pr_routes));
        a2h_probe_all_routes(&pr_hal, pr_routes);
        char dsp_pr[4096];
        run_dsp_probe_readonly(d, dsp_pr, sizeof(dsp_pr));
        char pr_json[16384];
        (void)a2h_probe_to_json(&pr_hal, pr_routes, dsp_pr[0] == '{' ? dsp_pr : NULL,
                                pr_json, sizeof(pr_json), NULL);
        send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, pr_json);
    } else if (strcmp(cmd, "dsp_test") == 0) {
        if (strcmp(sink_arg, "auto") != 0 && strcmp(sink_arg, "tdm_a2h") != 0 &&
            strcmp(sink_arg, "tdm_pcm") != 0 && strcmp(sink_arg, "input_ff") != 0) {
            send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_sink",
                            "sink must be auto|tdm_a2h|tdm_pcm|input_ff", NULL);
            return;
        }
        if (duration_arg < 100 || duration_arg > 1500) {
            send_json_reply(d, c, false, A2H_RC_INVALID, "invalid_duration",
                            "duration_ms must be 100..1500", NULL);
            return;
        }
        if (access(d->dsp_bin_path, X_OK) != 0) {
            send_json_reply(d, c, false, A2H_RC_UNAVAILABLE, "dsp_missing",
                            "a2h_dsp binary not found", NULL);
            return;
        }
        /* Temporarily release active Path 2 so dsp-test can cleanly acquire ALSA lease */
        bool was_armed = d->path2_armed || d->capture_started;
        if (was_armed) {
            if (d->helper_in_fd >= 0) (void)write_pipe_line(d->helper_in_fd, "capture_stop\n");
            d->capture_started          = false;
            d->capture_stopping         = false;
            d->capture_stop_deadline_ms = 0;
            stop_dsp_child(d, true);
        }
        char dur_str[16];
        snprintf(dur_str, sizeof(dur_str), "%lld", (long long)duration_arg);
        char *argv[] = {
            d->dsp_bin_path, "--dsp-test",
            "--sink", sink_arg,
            "--duration-ms", dur_str,
            "--runtime-dir", d->runtime_dir,
            NULL
        };
        char out_buf[8192];
        int ec = 0;
        int test_timeout_ms = (int)duration_arg * 2 + 4500;
        int crc = run_bounded_capture(argv, out_buf, sizeof(out_buf), test_timeout_ms, &ec);
        refresh_alsa_and_l3(d);
        if (was_armed) evaluate_and_drive_policy(d);
        else refresh_honest_l4_stock_sink(d);
        persist_and_broadcast_state(d);
        schedule_steady_or_backoff_timer(d);

        if (crc != A2H_RC_OK) {
            send_json_reply(d, c, false, crc, "dsp_test_timeout", "a2h_dsp self-test timed out", NULL);
        } else if (out_buf[0] == '{') {
            if (ec == 0) {
                send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, out_buf);
            } else {
                char detail_msg[256];
                const char *emsg = extract_json_str_field(out_buf, "message", detail_msg, sizeof(detail_msg))
                                 ? detail_msg
                                 : "a2h_dsp self-test reported failure";
                send_json_reply(d, c, false, ec, "dsp_test_failed", emsg, out_buf);
            }
        } else {
            send_json_reply(d, c, false, ec ? ec : A2H_RC_UNAVAILABLE,
                            "dsp_test_failed", "a2h_dsp produced no JSON output", NULL);
        }
    } else if (strcmp(cmd, "diag") == 0) {
        char *diag_buf = (char *)malloc(98304);
        if (!diag_buf) {
            send_json_reply(d, c, false, A2H_RC_IO, "oom", "out of memory", NULL);
            return;
        }
        build_diag_json(d, diag_buf, 98304);
        send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, diag_buf);
        free(diag_buf);
    } else if (strcmp(cmd, "logs") == 0) {
        char *lbuf = (char *)malloc(32768);
        if (!lbuf) {
            send_json_reply(d, c, false, A2H_RC_IO, "oom", "out of memory", NULL);
            return;
        }
        a2h_logs_read_tail_json(d->log_path, (int)lines_arg, lbuf, 32768);
        send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, lbuf);
        free(lbuf);
    } else if (strcmp(cmd, "shutdown") == 0) {
        send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, "{\"shutting_down\":true}");
        d->running = false;
    } else {
        send_json_reply(d, c, false, A2H_RC_INVALID, "unknown_cmd", "unsupported daemon command", NULL);
    }
}

static bool client_ensure_inbuf(client_t *c, size_t need) {
    if (need > A2H_MAX_IPC_MSG) return false;
    if (c->incap >= need) return true;
    size_t ncap = c->incap ? c->incap : CLIENT_INIT_INCAP;
    while (ncap < need) {
        ncap *= 2u;
        if (ncap > A2H_MAX_IPC_MSG) ncap = A2H_MAX_IPC_MSG;
    }
    char *nb = (char *)realloc(c->inbuf, ncap);
    if (!nb) return false;
    c->inbuf = nb;
    c->incap = ncap;
    return true;
}

static void on_client_event(daemon_t *d, int fd, uint32_t ev_mask) {
    client_t *c = NULL;
    for (int i = 0; i < MAX_CLIENTS; i++) {
        if (d->clients[i].fd == fd) { c = &d->clients[i]; break; }
    }
    if (!c) return;

    char buf[2048];
    for (;;) {
        ssize_t n = read(fd, buf, sizeof(buf));
        if (n > 0) {
            if (c->is_watch) continue;
            for (ssize_t i = 0; i < n; i++) {
                if (c->fd < 0) return;
                if (buf[i] == '\n') {
                    if (c->inbuf) c->inbuf[c->inlen] = '\0';
                    const char *line = c->inbuf ? c->inbuf : "";
                    size_t llen = c->inlen;
                    c->inlen = 0;
                    handle_client_command(d, c, line, llen);
                    if (c->fd < 0 || c->is_watch) break;
                } else if (buf[i] != '\r') {
                    if (!client_ensure_inbuf(c, c->inlen + 2u)) {
                        send_json_reply(d, c, false, A2H_RC_INVALID, "line_too_long",
                                        "IPC request exceeds limit", NULL);
                        close_client(d, c);
                        return;
                    }
                    c->inbuf[c->inlen++] = buf[i];
                }
            }
        } else if (n == 0 || (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
            close_client(d, c);
            return;
        } else {
            if (ev_mask & (EPOLLERR | EPOLLHUP | EPOLLRDHUP)) {
                close_client(d, c);
            }
            break;
        }
    }
}

static void on_inotify_event(daemon_t *d) {
    char buf[4096] __attribute__((aligned(__alignof__(struct inotify_event))));
    bool cfg_touched = false;
    for (;;) {
        ssize_t n = read(d->inotify_fd, buf, sizeof(buf));
        if (n <= 0) break;
        for (char *p = buf; p < buf + n; ) {
            struct inotify_event *ev = (struct inotify_event *)p;
            if (ev->len > 0 && strcmp(ev->name, "config.json") == 0) {
                cfg_touched = true;
            }
            p += sizeof(struct inotify_event) + ev->len;
        }
    }
    if (!cfg_touched) return;

    a2h_config_t loaded;
    bool migrated = false;
    if (a2h_config_load_or_migrate(d->config_dir, &loaded, &migrated) != A2H_RC_OK) {
        daemon_log(d, "WARN", "ignored invalid external edit to config.json");
        return;
    }
    if (loaded.revision == d->state.config.revision &&
        a2h_memcmp(&loaded, &d->state.config, sizeof(loaded)) == 0) {
        return;
    }
    daemon_log(d, "INFO", "reloaded external config.json rev=%llu", (unsigned long long)loaded.revision);
    d->state.config = loaded;
    (void)reconcile_apply(d, false, false);
}

static void reap_children(daemon_t *d) {
    int wstatus = 0;
    pid_t reaped;
    while ((reaped = waitpid(-1, &wstatus, WNOHANG)) > 0) {
        if (reaped == d->helper_pid) {
            d->helper_pid = -1;
        } else if (reaped == d->dsp_pid) {
            d->dsp_pid = -1;
        } else if (reaped == d->trigger_pid) {
            d->trigger_pid = -1;
            if (d->trigger_pending && d->running) {
                d->trigger_pending = false;
                trigger_hal_reeval(d);
            }
        }
    }
}

static void on_signal_event(daemon_t *d) {
    struct signalfd_siginfo si;
    for (;;) {
        ssize_t n = read(d->sig_fd, &si, sizeof(si));
        if (n != (ssize_t)sizeof(si)) break;
        if (si.ssi_signo == SIGTERM || si.ssi_signo == SIGINT) {
            d->running = false;
        } else if (si.ssi_signo == SIGCHLD) {
            reap_children(d);
        }
    }
}

static void setup_signal_handlers(sigset_t *out_mask) {
    signal(SIGPIPE, SIG_IGN);
    sigemptyset(out_mask);
    sigaddset(out_mask, SIGTERM);
    sigaddset(out_mask, SIGINT);
    sigaddset(out_mask, SIGCHLD);
    (void)sigprocmask(SIG_BLOCK, out_mask, NULL);
}

static int init_daemon_runtime(daemon_t *d, int argc, char **argv, const sigset_t *sigmask) {
    d->ep_fd = d->listen_fd = d->inotify_fd = d->inotify_wd = d->timer_fd = -1;
    d->sig_fd = d->hal_pidfd = d->helper_fd = d->helper_in_fd = d->lock_fd = -1;
    d->dsp_fd = d->dsp_in_fd = -1;
    d->pcm_pipe[0] = d->pcm_pipe[1] = -1;
    d->helper_pid = d->dsp_pid = d->trigger_pid = -1;
    d->running = true;
    for (int i = 0; i < MAX_CLIENTS; i++) d->clients[i].fd = -1;

    a2h_detect_module_dir(d->module_dir, sizeof(d->module_dir));
    a2h_strlcpy(d->runtime_dir, A2H_DEFAULT_RUNTIME_DIR, sizeof(d->runtime_dir));

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--module-dir") == 0 && i + 1 < argc) {
            a2h_strlcpy(d->module_dir, argv[++i], sizeof(d->module_dir));
        } else if (strcmp(argv[i], "--runtime-dir") == 0 && i + 1 < argc) {
            a2h_strlcpy(d->runtime_dir, argv[++i], sizeof(d->runtime_dir));
        } else if (strcmp(argv[i], "--daemon") == 0) {
            /* Accepted for service.sh compatibility */
        }
    }

    snprintf(d->config_dir, sizeof(d->config_dir), "%s/config", d->module_dir);
    snprintf(d->log_path, sizeof(d->log_path), "%s/a2h_v2.log", d->module_dir);
    snprintf(d->helper_dex_path, sizeof(d->helper_dex_path), "%s/bin/helper.dex", d->module_dir);
    snprintf(d->dsp_bin_path, sizeof(d->dsp_bin_path), "%s/bin/a2h_dsp", d->module_dir);
    snprintf(d->sock_path, sizeof(d->sock_path), "%s/%s", d->runtime_dir, A2H_SOCK_NAME);
    snprintf(d->lock_path, sizeof(d->lock_path), "%s/a2hd.lock", d->runtime_dir);
    snprintf(d->rollback_path, sizeof(d->rollback_path), "%s/rollback.bin", d->runtime_dir);

    (void)mkdir(d->runtime_dir, 0700);
    (void)chmod(d->runtime_dir, 0700);
    (void)mkdir(d->config_dir, 0755);

    /* Acquire exclusive flock singleton lock */
    d->lock_fd = open(d->lock_path, O_RDWR | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (d->lock_fd < 0 || flock(d->lock_fd, LOCK_EX | LOCK_NB) != 0) {
        if (d->lock_fd >= 0) { close(d->lock_fd); d->lock_fd = -1; }
        return A2H_RC_UNAVAILABLE;
    }
    if (ftruncate(d->lock_fd, 0) == 0) {
        char pbuf[32];
        int plen = snprintf(pbuf, sizeof(pbuf), "%ld\n", (long)getpid());
        if (plen > 0) (void)write(d->lock_fd, pbuf, (size_t)plen);
    }

    /* Initialize state & load or auto-migrate v1/v2 -> Schema v3 config.json */
    d->state.daemon_pid = (int32_t)getpid();
    d->state.sync_state = A2H_SYNC_BOOTSTRAPPING;
    a2h_strlcpy(d->state.playback.active_route, "idle", sizeof(d->state.playback.active_route));
    a2h_strlcpy(d->effective_route, "idle", sizeof(d->effective_route));
    d->state.pool_bytes_max = A2H_DEFAULT_POOL_MAX;
    d->state.pool_double_buffered = true;
    d->state.diag.l2.capture_rate_hz  = 16000u;
    d->state.diag.l2.capture_channels = 1u;
    d->state.diag.l3.cs35l43_checks_total = A2H_CS35L43_CHECK_COUNT;
    a2h_strlcpy(d->state.diag.l3.cs35l43_state, "standby", sizeof(d->state.diag.l3.cs35l43_state));
    d->state.diag.l4.vibe_state = -1;
    a2h_strlcpy(d->state.diag.l1.pool_magic, "A2H2", sizeof(d->state.diag.l1.pool_magic));
    a2h_strlcpy(d->state.diag.l2.capture_state, "idle", sizeof(d->state.diag.l2.capture_state));
    a2h_strlcpy(d->state.diag.l3.lease_owner, "none", sizeof(d->state.diag.l3.lease_owner));
    a2h_strlcpy(d->state.diag.l4.active_sink, "none", sizeof(d->state.diag.l4.active_sink));
    a2h_strlcpy(d->state.diag.l4.pcm_state, "STOPPED", sizeof(d->state.diag.l4.pcm_state));

    bool migrated = false;
    if (a2h_config_load_or_migrate(d->config_dir, &d->state.config, &migrated) != A2H_RC_OK) {
        a2h_config_init_default(&d->state.config);
        (void)a2h_config_save_atomic(d->config_dir, &d->state.config);
    }
    daemon_log(d, "INFO", "a2hd %s starting pid=%d migrated=%d schema=%u rev=%llu",
               A2H_VERSION_STR, (int)getpid(), migrated ? 1 : 0,
               d->state.config.schema, (unsigned long long)d->state.config.revision);

    d->ep_fd      = epoll_create1(EPOLL_CLOEXEC);
    d->listen_fd  = a2h_ipc_listen(d->sock_path);
    d->inotify_fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    d->timer_fd   = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    d->sig_fd     = signalfd(-1, sigmask, SFD_NONBLOCK | SFD_CLOEXEC);
    if (d->ep_fd < 0 || d->listen_fd < 0 || d->inotify_fd < 0 || d->timer_fd < 0 || d->sig_fd < 0) {
        daemon_log(d, "ERR", "failed to initialize event loop fds");
        return A2H_RC_IO;
    }

    d->inotify_wd = inotify_add_watch(d->inotify_fd, d->config_dir, IN_MOVED_TO | IN_CLOSE_WRITE);

    struct epoll_event ev;
    ev.events = EPOLLIN; ev.data.fd = d->listen_fd;
    epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, d->listen_fd, &ev);
    ev.events = EPOLLIN; ev.data.fd = d->inotify_fd;
    epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, d->inotify_fd, &ev);
    ev.events = EPOLLIN; ev.data.fd = d->timer_fd;
    epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, d->timer_fd, &ev);
    ev.events = EPOLLIN; ev.data.fd = d->sig_fd;
    epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, d->sig_fd, &ev);

    ensure_pcm_pipe(d);
    if (is_boot_completed()) {
        start_helper_watch(d);
    } else {
        d->helper_waiting_boot       = true;
        d->helper_boot_wait_start_ms = a2h_now_mono_ms();
        daemon_log(d, "INFO", "deferring helper.dex watch until sys.boot_completed=1");
    }
    (void)reconcile_apply(d, true, false);
    return A2H_RC_OK;
}

static void on_accept_clients(daemon_t *d) {
    for (;;) {
        int cfd = a2h_ipc_accept_root(d->listen_fd);
        if (cfd < 0) break;
        int slot = -1;
        for (int s = 0; s < MAX_CLIENTS; s++) {
            if (d->clients[s].fd < 0) { slot = s; break; }
        }
        if (slot < 0) {
            close(cfd);
            continue;
        }
        d->clients[slot].fd = cfd;
        d->clients[slot].is_watch = false;
        d->clients[slot].inlen = 0;
        struct epoll_event cev = { .events = EPOLLIN | EPOLLRDHUP, .data.fd = cfd };
        if (epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, cfd, &cev) != 0) {
            close(cfd);
            d->clients[slot].fd = -1;
        }
    }
}

static void reset_hal_state_on_exit(daemon_t *d) {
    a2h_rollback_clear(d->rollback_path);
    d->state.rollback_armed = false;
    d->stock_pool_suppressed = false;
    d->state.diag.l1.stock_suppressed_for_path2 = false;
    d->state.diag.l1.rollback_verified_against_disk = false;
    a2h_policy_solo_promo_reset(&d->solo_promo);
    d->solo_promo_deadline_ms = 0;
    d->state.hal.valid = false;
    d->state.hal.pid = 0;
    d->pending_restart_recovery = true;
    d->det_failed = false;
    d->transient_retries = 0;
}

static void on_timer_event(daemon_t *d) {
    uint64_t exp = 0;
    (void)read(d->timer_fd, &exp, sizeof(exp));

    if (!d->boot_notified) d->boot_wait_ticks++;
    int64_t now = a2h_now_mono_ms();
    if (d->helper_fd < 0 && d->helper_waiting_boot) {
        if (is_boot_completed() ||
            (d->helper_boot_wait_start_ms > 0 &&
             now - d->helper_boot_wait_start_ms >= HELPER_BOOT_WAIT_MAX_MS)) {
            d->helper_waiting_boot = false;
            start_helper_watch(d);
        }
    } else if (d->helper_fd < 0 && d->helper_next_spawn_ms > 0 && now >= d->helper_next_spawn_ms) {
        start_helper_watch(d);
    }
    if (d->dsp_fd < 0 && d->dsp_next_spawn_ms > 0 && now >= d->dsp_next_spawn_ms) {
        d->dsp_next_spawn_ms = 0;
        evaluate_and_drive_policy(d);
    }
    if (!d->path2_armed && d->path2_arm_retry_ms > 0 && now >= d->path2_arm_retry_ms) {
        d->path2_arm_retry_ms = 0;
        evaluate_and_drive_policy(d);
        persist_and_broadcast_state(d);
    }
    if (d->route_pending_deadline_ms > 0 && now >= d->route_pending_deadline_ms) {
        d->route_pending_deadline_ms = 0;
        evaluate_and_drive_policy(d);
        persist_and_broadcast_state(d);
    }
    if (d->track_grace_deadline_ms > 0 && now >= d->track_grace_deadline_ms) {
        evaluate_and_drive_policy(d);
        persist_and_broadcast_state(d);
    }
    if (d->capture_stop_deadline_ms > 0 && now >= d->capture_stop_deadline_ms) {
        d->capture_stop_deadline_ms = 0;
        if (d->capture_stopping) {
            d->capture_stopping = false;
            if (!d->capture_started && !d->path2_armed) {
                reset_l2_capture_idle(&d->state.diag.l2);
            }
            if (!d->path2_armed && !d->state.diag.l3.lease_held && !d->pending_path1_reeval) {
                refresh_alsa_and_l3(d);
                a2h_policy_solo_promo_reset(&d->solo_promo);
                d->solo_promo_deadline_ms = 0;
                evaluate_and_drive_policy(d);
                persist_and_broadcast_state(d);
            }
        }
    }
    if (d->solo_promo_deadline_ms > 0 && now >= d->solo_promo_deadline_ms) {
        d->solo_promo_deadline_ms = 0;
        refresh_alsa_and_l3(d);
        evaluate_and_drive_policy(d);
        persist_and_broadcast_state(d);
    }

    if (d->pidfd_unsupported && d->state.hal.pid > 1 &&
        !a2h_hal_pid_alive_same(d->state.hal.pid, d->state.hal.starttime_ticks)) {
        daemon_log(d, "WARN", "Audio HAL pid=%d disappeared (timer fallback); resyncing",
                   d->state.hal.pid);
        reset_hal_state_on_exit(d);
        (void)reconcile_apply(d, true, false);
    } else if (d->state.sync_state == A2H_SYNC_RESYNCING ||
               d->state.sync_state == A2H_SYNC_BOOTSTRAPPING ||
               (d->state.sync_state == A2H_SYNC_ERROR && !d->det_failed)) {
        (void)reconcile_apply(d, true, false);
    } else {
        maybe_post_boot_notification(d);
        schedule_steady_or_backoff_timer(d);
    }
}

static void cleanup_daemon_runtime(daemon_t *d) {
    daemon_log(d, "INFO", "a2hd %s shutting down cleanly", A2H_VERSION_STR);
    stop_helper_watch(d, true);
    stop_dsp_child(d, true);
    if (d->pcm_pipe[0] >= 0) close(d->pcm_pipe[0]);
    if (d->pcm_pipe[1] >= 0) close(d->pcm_pipe[1]);
    reap_children(d);
    close_hal_pidfd(d);
    a2h_alsa_cache_close();
    for (int i = 0; i < MAX_CLIENTS; i++) {
        close_client(d, &d->clients[i]);
    }
    if (d->listen_fd >= 0) {
        close(d->listen_fd);
        unlink(d->sock_path);
    }
    if (d->inotify_fd >= 0) close(d->inotify_fd);
    if (d->timer_fd >= 0)   close(d->timer_fd);
    if (d->sig_fd >= 0)     close(d->sig_fd);
    if (d->ep_fd >= 0)      close(d->ep_fd);
    if (d->lock_fd >= 0) {
        flock(d->lock_fd, LOCK_UN);
        close(d->lock_fd);
    }
}

int main(int argc, char **argv) {
    /* Fast side-effect-free --version check for service.sh version-aware health check! */
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--version") == 0) {
            puts(A2H_VERSION_STR);
            return A2H_RC_OK;
        }
    }

    daemon_t *d = (daemon_t *)calloc(1, sizeof(daemon_t));
    if (!d) return A2H_RC_IO;

    sigset_t sigmask;
    setup_signal_handlers(&sigmask);

    int init_rc = init_daemon_runtime(d, argc, argv, &sigmask);
    if (init_rc == A2H_RC_UNAVAILABLE) {
        free(d);
        return A2H_RC_UNAVAILABLE;
    }

    /* Event-driven epoll loop (true infinite epoll_wait(-1), 0 wakeups in steady-state!) */
    struct epoll_event events[16];
    while (init_rc == A2H_RC_OK && d->running) {
        int nfds = epoll_wait(d->ep_fd, events, 16, -1);
        if (nfds < 0) {
            if (errno == EINTR) continue;
            break;
        }

        for (int i = 0; i < nfds && d->running; i++) {
            int fd = events[i].data.fd;
            if (fd == d->sig_fd) {
                on_signal_event(d);
            } else if (fd == d->listen_fd) {
                on_accept_clients(d);
            } else if (fd == d->inotify_fd) {
                on_inotify_event(d);
            } else if (fd == d->hal_pidfd && d->hal_pidfd >= 0) {
                daemon_log(d, "WARN", "Audio HAL pid=%d exited (pidfd); resyncing", d->state.hal.pid);
                close_hal_pidfd(d);
                reset_hal_state_on_exit(d);
                d->state.sync_state = A2H_SYNC_RESYNCING;
                if (d->helper_fd < 0) d->helper_fail_streak = 0;
                persist_and_broadcast_state(d);
                set_timer_ms(d, 150);
            } else if (fd == d->helper_fd && d->helper_fd >= 0) {
                on_helper_readable(d);
            } else if (fd == d->dsp_fd && d->dsp_fd >= 0) {
                on_dsp_readable(d);
            } else if (fd == d->timer_fd) {
                on_timer_event(d);
            } else {
                on_client_event(d, fd, events[i].events);
            }
        }
    }

    cleanup_daemon_runtime(d);
    int exit_rc = d->running ? A2H_RC_IO : A2H_RC_OK;
    free(d);
    return exit_rc;
}
