#include "a2h/backend.h"
#include "a2h/config.h"
#include "a2h/hal_ctx.h"
#include "a2h/ipc.h"
#include "a2h/json.h"
#include "a2h/state.h"
#include "a2h/util.h"

#include <errno.h>
#include <fcntl.h>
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
#define MAX_BOOT_WAIT_TICKS  90
#define CLIENT_INIT_INCAP    4096u
#define STATE_SCRATCH_CAP    32768u
#define WIRE_SCRATCH_CAP     40960u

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

    int ep_fd;
    int listen_fd;
    int inotify_fd;
    int inotify_wd;
    int timer_fd;
    int sig_fd;
    int hal_pidfd;
    int32_t hal_pidfd_pid;
    uint64_t hal_pidfd_start;

    int helper_fd;        /* stdout pipe from helper.dex watch */
    int helper_in_fd;     /* stdin control pipe to helper.dex watch ("trigger\n" / EOF) */
    pid_t helper_pid;
    int64_t helper_next_spawn_ms;
    int helper_fail_streak;

    pid_t trigger_pid;    /* fallback one-shot trigger child when helper_in_fd unavailable */
    bool  trigger_pending;

    int lock_fd;

    bool pidfd_unsupported;
    bool running;
    bool boot_notified;
    int  boot_wait_ticks;
    bool pending_restart_recovery;

    /* Smart error classification state (prevents rc=78 retry loops!) */
    bool     det_failed;
    int32_t  det_hal_pid;
    char     det_build_id[65];
    uint64_t det_revision;
    int      transient_retries;

    char   helper_line[4096];
    size_t helper_line_len;

    client_t    clients[MAX_CLIENTS];
    a2h_state_t state;

    /* Reusable scratch buffers (eliminates >150KB stack frames & per-RPC malloc churn) */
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

static void spawn_fallback_trigger(daemon_t *d) {
    if (access(d->helper_dex_path, R_OK) != 0) return;
    if (d->trigger_pid > 0) {
        /* Coalesce rapid updates: wait for in-flight JVM instead of forking concurrently */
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

static void trigger_hal_reeval(daemon_t *d) {
    /* Zero-fork fast path: signal long-lived helper.dex watch over stdin pipe (<1 ms, 0 JVM forks!) */
    if (d->helper_in_fd >= 0 && d->state.playback.helper_connected) {
        static const char cmd[] = "trigger\n";
        ssize_t w;
        do {
            w = write(d->helper_in_fd, cmd, sizeof(cmd) - 1u);
        } while (w < 0 && errno == EINTR);
        if (w == (ssize_t)(sizeof(cmd) - 1u)) {
            return;
        }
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
        snprintf(summary, sizeof(summary), "已生效 · %s模式 · 动态适配 (HAL PID %d)",
                 d->state.config.mode == A2H_MODE_GLOBAL ? "全局" : "白名单",
                 d->state.hal.pid);
    } else if (d->state.sync_state == A2H_SYNC_READY_IDLE) {
        snprintf(summary, sizeof(summary), "已就绪 · 当前处于暂停状态 (HAL PID %d)",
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

/* ---- Timer helper ---- */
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
    /* Avoid redundant tear-down/re-add if already watching this exact HAL instance */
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
}

static void persist_and_broadcast_state(daemon_t *d) {
    d->state.updated_at_ms = a2h_now_epoch_ms();
    update_pool_metrics(d);

    size_t st_len = 0;
    if (a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch) - 1u, &st_len) != A2H_RC_OK) {
        return;
    }
    d->state_scratch[st_len] = '\n';
    (void)a2h_write_file_atomic(d->runtime_dir, "state.json", d->state_scratch, st_len + 1u, 0644);
    d->state_scratch[st_len] = '\0';

    /* Push live event to all connected watch subscribers (evict any slow/dead client immediately!) */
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
            /* Evict on EPIPE/ECONNRESET/EAGAIN or partial write to preserve framing & zero FD leaks */
            if (w != (ssize_t)ev_len) {
                close_client(d, &d->clients[i]);
            }
        }
    }
}

static void schedule_steady_or_backoff_timer(daemon_t *d) {
    if (!d->boot_notified && d->boot_wait_ticks < MAX_BOOT_WAIT_TICKS) {
        set_timer_ms(d, 2000);
        return;
    }
    if (d->pidfd_unsupported && d->state.hal.pid > 1) {
        set_timer_ms(d, 2000);
        return;
    }
    if (d->helper_fd < 0 && d->helper_next_spawn_ms > 0) {
        int64_t wait = d->helper_next_spawn_ms - a2h_now_mono_ms();
        set_timer_ms(d, wait > 100 ? wait : 100);
        return;
    }
    /* Steady-state verified_active / ready_idle / unsupported -> 0 timerfd wakeups! */
    set_timer_ms(d, 0);
}

static int reconcile_apply(daemon_t *d, bool rediscover_hal, bool bypass_caches) {
    if (bypass_caches) {
        a2h_elf_cache_invalidate();
        a2h_alsa_cache_invalidate();
    }

    if (rediscover_hal || !d->state.hal.valid ||
        !a2h_hal_pid_alive_same(d->state.hal.pid, d->state.hal.starttime_ticks)) {
        d->det_failed = false;
        a2h_hal_discover_live_ex(&d->state.hal, d->runtime_dir, bypass_caches);
        attach_hal_pidfd(d, d->state.hal.pid, d->state.hal.starttime_ticks);
    } else {
        a2h_alsa_read_telemetry(&d->state.hal.alsa);
        d->state.hal.a2h_prop = a2h_get_a2h_prop();
    }

    a2h_probe_all_routes(&d->state.hal, d->state.routes);
    d->state.desired_revision = d->state.config.revision;

    /* Smart error classification: skip repeated deterministic failure for same tuple */
    if (!bypass_caches && d->det_failed &&
        d->det_hal_pid == d->state.hal.pid &&
        d->det_revision == d->state.config.revision &&
        strcmp(d->det_build_id, d->state.hal.build_id) == 0) {
        schedule_steady_or_backoff_timer(d);
        return d->state.sync_state == A2H_SYNC_UNSUPPORTED ? A2H_RC_UNSUPPORTED : A2H_RC_CAPACITY;
    }

    d->state.sync_state = A2H_SYNC_APPLYING;
    const a2h_route_backend_t *spk = a2h_backend_speaker();
    a2h_route_result_t res;
    int rc = spk->apply(&d->state.hal, &d->state.config, &res);

    a2h_route_status_t *rs = &d->state.routes[A2H_ROUTE_SPEAKER];
    rs->cap        = res.cap;
    rs->active     = res.active;
    rs->verified   = res.verified;
    rs->latency_ms = res.latency_ms;
    a2h_strlcpy(rs->backend, spk->impl_name, sizeof(rs->backend));
    a2h_strlcpy(rs->code, res.code, sizeof(rs->code));
    a2h_strlcpy(rs->detail, res.detail, sizeof(rs->detail));
    d->state.rollback_armed = res.rollback_armed;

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
        bool eff_active = d->state.config.routes.speaker_enabled &&
                          (d->state.config.mode != A2H_MODE_OFF);
        d->state.sync_state = eff_active ? A2H_SYNC_VERIFIED_ACTIVE : A2H_SYNC_READY_IDLE;
        update_pool_metrics(d);
        daemon_log(d, "INFO", "verified rev=%llu mode=%s hal_pid=%d pool=%u/%uB",
                   (unsigned long long)d->state.config.revision,
                   a2h_mode_str(d->state.config.mode),
                   d->state.hal.pid, d->state.pool_bytes_used, d->state.pool_bytes_max);
        trigger_hal_reeval(d);
        persist_and_broadcast_state(d);
        maybe_post_boot_notification(d);
        schedule_steady_or_backoff_timer(d);
        return A2H_RC_OK;
    }

    /* Classify deterministic vs transient error */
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

    /* Transient error (HAL_NOT_FOUND / HAL_MEM_UNREADABLE / PTRACE_BUSY): fast-start backoff */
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
                if (r == hpid || (r < 0 && errno == ECHILD)) {
                    exited = true;
                    break;
                }
                struct timespec ts = { .tv_sec = 0, .tv_nsec = 10000000L }; /* 10 ms */
                nanosleep(&ts, NULL);
            }
            if (!exited) {
                kill(hpid, SIGKILL);
                (void)waitpid(hpid, &st, 0);
            }
            d->helper_pid = -1;
        }
    }
    d->state.playback.helper_connected = false;
}

static void start_helper_watch(daemon_t *d) {
    if (d->helper_fd >= 0) return;
    if (access(d->helper_dex_path, R_OK) != 0) return;

    int out_pfd[2] = { -1, -1 };
    int in_pfd[2]  = { -1, -1 };
    if (pipe2(out_pfd, O_NONBLOCK | O_CLOEXEC) != 0) return;
    if (pipe2(in_pfd, O_CLOEXEC) != 0) {
        close(out_pfd[0]);
        close(out_pfd[1]);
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
        close(in_pfd[0]);
        close(out_pfd[1]);
        int devnull = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (devnull >= 0) {
            dup2(devnull, 2);
            if (devnull > 2) close(devnull);
        }
        setenv("CLASSPATH", d->helper_dex_path, 1);
        execl("/system/bin/app_process", "app_process", "/system/bin",
              "AudioWatchEvents", "watch", "--stdin-ctl", (char *)NULL);
        _exit(127);
    }

    close(out_pfd[1]);
    close(in_pfd[0]);
    /* Parent write end is non-blocking so trigger_hal_reeval never blocks epoll */
    int fl = fcntl(in_pfd[1], F_GETFL, 0);
    if (fl >= 0) fcntl(in_pfd[1], F_SETFL, fl | O_NONBLOCK);

    d->helper_fd          = out_pfd[0];
    d->helper_in_fd       = in_pfd[1];
    d->helper_pid         = pid;
    d->helper_line_len    = 0;
    d->helper_next_spawn_ms = 0;

    struct epoll_event ev = { .events = EPOLLIN | EPOLLHUP | EPOLLERR, .data.fd = d->helper_fd };
    if (epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, d->helper_fd, &ev) != 0) {
        stop_helper_watch(d, false);
        return;
    }
    daemon_log(d, "INFO", "started helper.dex watch pid=%d", (int)pid);
}

static bool alsa_telemetry_changed(const a2h_alsa_telemetry_t *a, const a2h_alsa_telemetry_t *b) {
    return a->available != b->available ||
           a->a2h_level != b->a2h_level ||
           a->dvl_algo_enable != b->dvl_algo_enable ||
           a->svc_algo_enable != b->svc_algo_enable ||
           a->haptics_source_has_a2h != b->haptics_source_has_a2h ||
           strcmp(a->haptics_source, b->haptics_source) != 0 ||
           strcmp(a->asp_a2h_slot, b->asp_a2h_slot) != 0;
}

static void handle_helper_line(daemon_t *d, const char *line, size_t len) {
    a2h_jscan_t js;
    a2h_jscan_init(&js, line, len);
    if (!a2h_jscan_expect(&js, '{')) return;

    a2h_playback_state_t prev_pb = d->state.playback;
    a2h_playback_state_t pb = prev_pb;
    pb.helper_connected = true;
    bool got_event = false;

    if (!a2h_jscan_expect(&js, '}')) {
        for (;;) {
            char key[32];
            if (!a2h_jscan_string(&js, key, sizeof(key), NULL) || !a2h_jscan_expect(&js, ':')) return;
            if (strcmp(key, "event") == 0) {
                char ev[32];
                if (!a2h_jscan_string(&js, ev, sizeof(ev), NULL)) return;
                got_event = true;
            } else if (strcmp(key, "route") == 0) {
                if (!a2h_jscan_string(&js, pb.active_route, sizeof(pb.active_route), NULL)) return;
            } else if (strcmp(key, "audio_mode") == 0) {
                int64_t v = 0;
                if (!a2h_jscan_i64(&js, &v)) return;
                pb.audio_mode = (int32_t)v;
            } else if (strcmp(key, "playing") == 0) {
                if (!a2h_jscan_bool(&js, &pb.playing)) return;
            } else if (strcmp(key, "active_players") == 0) {
                int64_t v = 0;
                if (!a2h_jscan_i64(&js, &v)) return;
                pb.active_players = (int32_t)v;
            } else if (strcmp(key, "observed_at_ms") == 0) {
                if (!a2h_jscan_i64(&js, &pb.observed_at_ms)) return;
            } else if (strcmp(key, "haptic_media_enabled") == 0) {
                if (!a2h_jscan_bool(&js, &pb.system_haptic_media_enabled)) return;
                pb.has_haptic_setting = true;
            } else {
                if (!a2h_jscan_skip_value(&js, 1)) return;
            }
            if (a2h_jscan_expect(&js, ',')) continue;
            if (!a2h_jscan_expect(&js, '}')) return;
            break;
        }
    }

    if (got_event) {
        d->helper_fail_streak = 0;
        a2h_alsa_telemetry_t prev_alsa = d->state.hal.alsa;
        a2h_alsa_read_telemetry(&d->state.hal.alsa);
        d->state.playback = pb;

        bool pb_changed = !prev_pb.helper_connected ||
                          prev_pb.audio_mode != pb.audio_mode ||
                          prev_pb.playing != pb.playing ||
                          prev_pb.active_players != pb.active_players ||
                          prev_pb.has_haptic_setting != pb.has_haptic_setting ||
                          prev_pb.system_haptic_media_enabled != pb.system_haptic_media_enabled ||
                          strcmp(prev_pb.active_route, pb.active_route) != 0;
        if (pb_changed || alsa_telemetry_changed(&prev_alsa, &d->state.hal.alsa)) {
            persist_and_broadcast_state(d);
        }
    }
}

static void on_helper_readable(daemon_t *d) {
    char tmp[1024];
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
            stop_helper_watch(d, false);
            d->helper_fail_streak++;
            if (d->helper_fail_streak <= MAX_HELPER_FAILS) {
                int shift = (d->helper_fail_streak - 1 < 4) ? (d->helper_fail_streak - 1) : 4;
                int64_t delay = 5000LL << shift;
                daemon_log(d, "WARN", "helper.dex watch pipe closed (streak=%d); respawn in %llds",
                           d->helper_fail_streak, (long long)(delay / 1000LL));
                d->helper_next_spawn_ms = a2h_now_mono_ms() + delay;
            } else {
                daemon_log(d, "WARN", "helper.dex watch exceeded %d consecutive failures; pausing respawn until reprobe",
                           MAX_HELPER_FAILS);
                d->helper_next_spawn_ms = 0;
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

static void build_diag_json(daemon_t *d, char *out, size_t cap) {
    char *pr_json = (char *)malloc(10240);
    char *lg_json = (char *)malloc(24576);
    if (!pr_json || !lg_json) {
        free(pr_json);
        free(lg_json);
        a2h_strlcpy(out, "{}", cap);
        return;
    }
    pr_json[0] = '\0';
    lg_json[0] = '\0';

    a2h_alsa_read_telemetry(&d->state.hal.alsa);
    d->state.updated_at_ms = a2h_now_epoch_ms();
    update_pool_metrics(d);
    d->state_scratch[0] = '\0';
    (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
    (void)a2h_probe_to_json(&d->state.hal, d->state.routes, pr_json, 10240, NULL);
    a2h_logs_read_tail_json(d->log_path, 200, lg_json, 24576);
    (void)a2h_diag_format_json(d->state_scratch, pr_json, lg_json, out, cap);

    free(pr_json);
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
    bool force_arg = false;
    int64_t lines_arg = 120;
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
        a2h_alsa_read_telemetry(&d->state.hal.alsa);
        d->state.updated_at_ms = a2h_now_epoch_ms();
        update_pool_metrics(d);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
    } else if (strcmp(cmd, "watch") == 0) {
        c->is_watch = true;
        /* Watch clients never send further input -> release input buffer immediately */
        free(c->inbuf);
        c->inbuf = NULL;
        c->incap = 0;
        c->inlen = 0;

        a2h_alsa_read_telemetry(&d->state.hal.alsa);
        d->state.updated_at_ms = a2h_now_epoch_ms();
        update_pool_metrics(d);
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
    } else if (strcmp(cmd, "set_mode") == 0 || strcmp(cmd, "toggle_mode") == 0) {
        a2h_config_t next_cfg = d->state.config;
        if (strcmp(cmd, "toggle_mode") == 0) {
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
        /* Explicit reprobe bypasses both ELF stat cache and ALSA numid cache */
        if (d->helper_fd < 0) {
            d->helper_fail_streak = 0;
            start_helper_watch(d);
        }
        int arc = reconcile_apply(d, true, true);
        (void)a2h_state_to_json(&d->state, d->state_scratch, sizeof(d->state_scratch), NULL);
        if (arc == A2H_RC_OK) send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, d->state_scratch);
        else send_json_reply(d, c, false, arc, d->state.last_error.code, d->state.last_error.message, d->state_scratch);
    } else if (strcmp(cmd, "rollback") == 0) {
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
            d->state.sync_state        = A2H_SYNC_READY_IDLE;
            d->state.last_error.has_error = false;
            a2h_route_status_t *rs = &d->state.routes[A2H_ROUTE_SPEAKER];
            rs->cap = rres.cap; rs->active = false; rs->verified = true;
            a2h_strlcpy(rs->code, rres.code, sizeof(rs->code));
            a2h_strlcpy(rs->detail, rres.detail, sizeof(rs->detail));
            daemon_log(d, "INFO", "rolled back to stock is_A2H_app and set mode=off");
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
        a2h_hal_discover_live_ex(&pr_hal, d->runtime_dir, false);
        a2h_route_status_t pr_routes[A2H_ROUTE_COUNT];
        a2h_memset(pr_routes, 0, sizeof(pr_routes));
        a2h_probe_all_routes(&pr_hal, pr_routes);
        char pr_json[12288];
        (void)a2h_probe_to_json(&pr_hal, pr_routes, pr_json, sizeof(pr_json), NULL);
        send_json_reply(d, c, true, A2H_RC_OK, NULL, NULL, pr_json);
    } else if (strcmp(cmd, "diag") == 0) {
        char *diag_buf = (char *)malloc(65536);
        if (!diag_buf) {
            send_json_reply(d, c, false, A2H_RC_IO, "oom", "out of memory", NULL);
            return;
        }
        build_diag_json(d, diag_buf, 65536);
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
            if (c->is_watch) continue; /* ignore client input once in watch mode */
            for (ssize_t i = 0; i < n; i++) {
                if (c->fd < 0) return; /* closed during reply */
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
                                        "IPC request exceeds 64KB limit", NULL);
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
    /* Skip self-triggered inotify reload if config is identical */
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

int main(int argc, char **argv) {
    daemon_t *d = (daemon_t *)calloc(1, sizeof(daemon_t));
    if (!d) return A2H_RC_IO;

    d->ep_fd = d->listen_fd = d->inotify_fd = d->inotify_wd = d->timer_fd = -1;
    d->sig_fd = d->hal_pidfd = d->helper_fd = d->helper_in_fd = d->lock_fd = -1;
    d->helper_pid = d->trigger_pid = -1;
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
    snprintf(d->sock_path, sizeof(d->sock_path), "%s/%s", d->runtime_dir, A2H_SOCK_NAME);
    snprintf(d->lock_path, sizeof(d->lock_path), "%s/a2hd.lock", d->runtime_dir);
    snprintf(d->rollback_path, sizeof(d->rollback_path), "%s/rollback.bin", d->runtime_dir);

    (void)mkdir(d->runtime_dir, 0700);
    (void)chmod(d->runtime_dir, 0700);
    (void)mkdir(d->config_dir, 0755);

    /* Acquire exclusive flock singleton lock */
    d->lock_fd = open(d->lock_path, O_RDWR | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (d->lock_fd < 0 || flock(d->lock_fd, LOCK_EX | LOCK_NB) != 0) {
        if (d->lock_fd >= 0) close(d->lock_fd);
        free(d);
        return A2H_RC_UNAVAILABLE;
    }
    if (ftruncate(d->lock_fd, 0) == 0) {
        char pbuf[32];
        int plen = snprintf(pbuf, sizeof(pbuf), "%ld\n", (long)getpid());
        if (plen > 0) (void)write(d->lock_fd, pbuf, (size_t)plen);
    }

    /* Race-free signalfd for SIGTERM, SIGINT, SIGCHLD (zero zombies, zero idle wakeups) */
    signal(SIGPIPE, SIG_IGN);
    sigset_t sigmask;
    sigemptyset(&sigmask);
    sigaddset(&sigmask, SIGTERM);
    sigaddset(&sigmask, SIGINT);
    sigaddset(&sigmask, SIGCHLD);
    (void)sigprocmask(SIG_BLOCK, &sigmask, NULL);

    /* Initialize state & load or auto-migrate config.json */
    d->state.daemon_pid = (int32_t)getpid();
    d->state.sync_state = A2H_SYNC_BOOTSTRAPPING;
    a2h_strlcpy(d->state.playback.active_route, "idle", sizeof(d->state.playback.active_route));
    d->state.pool_bytes_max = A2H_DEFAULT_POOL_MAX;
    d->state.pool_double_buffered = true;

    bool migrated = false;
    if (a2h_config_load_or_migrate(d->config_dir, &d->state.config, &migrated) != A2H_RC_OK) {
        a2h_config_init_default(&d->state.config);
        (void)a2h_config_save_atomic(d->config_dir, &d->state.config);
    }
    daemon_log(d, "INFO", "a2hd %s starting pid=%d migrated_v1=%d rev=%llu",
               A2H_VERSION_STR, (int)getpid(), migrated ? 1 : 0,
               (unsigned long long)d->state.config.revision);

    /* Create epoll, UDS socket, inotify, timerfd, signalfd */
    d->ep_fd      = epoll_create1(EPOLL_CLOEXEC);
    d->listen_fd  = a2h_ipc_listen(d->sock_path);
    d->inotify_fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    d->timer_fd   = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    d->sig_fd     = signalfd(-1, &sigmask, SFD_NONBLOCK | SFD_CLOEXEC);
    if (d->ep_fd < 0 || d->listen_fd < 0 || d->inotify_fd < 0 || d->timer_fd < 0 || d->sig_fd < 0) {
        daemon_log(d, "ERR", "failed to initialize event loop fds");
        goto cleanup;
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

    /* Initial discovery + apply + helper spawn */
    start_helper_watch(d);
    (void)reconcile_apply(d, true, false);

    /* Event-driven epoll loop (true infinite epoll_wait(-1), 0 wakeups in steady-state!) */
    struct epoll_event events[16];
    while (d->running) {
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
                    epoll_ctl(d->ep_fd, EPOLL_CTL_ADD, cfd, &cev);
                }
            } else if (fd == d->inotify_fd) {
                on_inotify_event(d);
            } else if (fd == d->hal_pidfd && d->hal_pidfd >= 0) {
                /* Instant zero-CPU wakeup on Audio HAL crash/restart! */
                daemon_log(d, "WARN", "Audio HAL pid=%d exited (pidfd); resyncing", d->state.hal.pid);
                close_hal_pidfd(d);
                a2h_rollback_clear(d->rollback_path);
                d->state.rollback_armed = false;
                d->state.hal.valid = false;
                d->state.hal.pid = 0;
                d->state.sync_state = A2H_SYNC_RESYNCING;
                d->pending_restart_recovery = true;
                d->det_failed = false;
                d->transient_retries = 0;
                if (d->helper_fd < 0) d->helper_fail_streak = 0;
                persist_and_broadcast_state(d);
                set_timer_ms(d, 150); /* fast recovery window (<300ms target) */
            } else if (fd == d->helper_fd && d->helper_fd >= 0) {
                on_helper_readable(d);
            } else if (fd == d->timer_fd) {
                uint64_t exp = 0;
                (void)read(d->timer_fd, &exp, sizeof(exp));

                if (!d->boot_notified) {
                    d->boot_wait_ticks++;
                }
                if (d->helper_fd < 0 && d->helper_next_spawn_ms > 0 &&
                    a2h_now_mono_ms() >= d->helper_next_spawn_ms) {
                    start_helper_watch(d);
                }

                if (d->pidfd_unsupported && d->state.hal.pid > 1 &&
                    !a2h_hal_pid_alive_same(d->state.hal.pid, d->state.hal.starttime_ticks)) {
                    daemon_log(d, "WARN", "Audio HAL pid=%d disappeared (timer fallback); resyncing",
                               d->state.hal.pid);
                    a2h_rollback_clear(d->rollback_path);
                    d->state.rollback_armed = false;
                    d->state.hal.valid = false;
                    d->state.hal.pid = 0;
                    d->pending_restart_recovery = true;
                    d->det_failed = false;
                    d->transient_retries = 0;
                    (void)reconcile_apply(d, true, false);
                } else if (d->state.sync_state == A2H_SYNC_RESYNCING ||
                           d->state.sync_state == A2H_SYNC_BOOTSTRAPPING ||
                           (d->state.sync_state == A2H_SYNC_ERROR && !d->det_failed)) {
                    (void)reconcile_apply(d, true, false);
                } else {
                    maybe_post_boot_notification(d);
                    schedule_steady_or_backoff_timer(d);
                }
            } else {
                on_client_event(d, fd, events[i].events);
            }
        }
    }

cleanup:
    daemon_log(d, "INFO", "a2hd shutting down cleanly");
    stop_helper_watch(d, true);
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
    int exit_rc = d->running ? A2H_RC_IO : A2H_RC_OK;
    free(d);
    return exit_rc;
}
