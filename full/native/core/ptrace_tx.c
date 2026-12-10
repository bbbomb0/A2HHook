/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/hal_ctx.h"
#include "a2h/config.h"
#include "a2h/util.h"

#include <ctype.h>
#include <dirent.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ptrace.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#ifdef __aarch64__
#include <asm/ptrace.h>
#endif

#ifndef NT_PRSTATUS
#define NT_PRSTATUS 1
#endif
#ifndef PTRACE_SEIZE
#define PTRACE_SEIZE 0x4206
#endif
#ifndef PTRACE_INTERRUPT
#define PTRACE_INTERRUPT 0x4207
#endif
#ifndef __NR_membarrier
#define __NR_membarrier 283
#endif
#ifndef MEMBARRIER_CMD_GLOBAL
#define MEMBARRIER_CMD_GLOBAL (1 << 0)
#endif
#ifndef MEMBARRIER_CMD_GLOBAL_EXPEDITED
#define MEMBARRIER_CMD_GLOBAL_EXPEDITED (1 << 1)
#endif

bool a2h_proc_read_mem(int32_t pid, uint64_t addr, void *buf, size_t len) {
    if (pid <= 1 || !buf || len == 0) return false;
    struct iovec local = { .iov_base = buf, .iov_len = len };
    struct iovec remote = { .iov_base = (void *)(uintptr_t)addr, .iov_len = len };
    ssize_t n = process_vm_readv(pid, &local, 1, &remote, 1, 0);
    if (n == (ssize_t)len) return true;

    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t r;
    do {
        r = pread(fd, buf, len, (off_t)addr);
    } while (r < 0 && errno == EINTR);
    close(fd);
    return r == (ssize_t)len;
}

bool a2h_proc_write_mem(int32_t pid, uint64_t addr, const void *buf, size_t len) {
    if (pid <= 1 || !buf || len == 0) return false;
    struct iovec local = { .iov_base = (void *)buf, .iov_len = len };
    struct iovec remote = { .iov_base = (void *)(uintptr_t)addr, .iov_len = len };
    ssize_t n = process_vm_writev(pid, &local, 1, &remote, 1, 0);
    if (n == (ssize_t)len) return true;

    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDWR | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t w;
    do {
        w = pwrite(fd, buf, len, (off_t)addr);
    } while (w < 0 && errno == EINTR);
    close(fd);
    return w == (ssize_t)len;
}

#define MAX_TIDS 512

typedef struct {
    pid_t tids[MAX_TIDS];
    bool  seized[MAX_TIDS];
    int   count;
} tid_set_t;

static bool tid_set_contains(const tid_set_t *ts, pid_t tid) {
    for (int i = 0; i < ts->count; i++) {
        if (ts->tids[i] == tid) return true;
    }
    return false;
}

static void detach_all(tid_set_t *ts) {
    for (int i = ts->count - 1; i >= 0; i--) {
        ptrace(PTRACE_DETACH, ts->tids[i], NULL, NULL);
    }
    ts->count = 0;
}

typedef enum {
    TID_STOP_OK     = 0,
    TID_STOP_EXITED = 1,
    TID_STOP_ERR    = 2
} tid_stop_rc_t;

static tid_stop_rc_t stop_one_tid(pid_t tid, bool *used_seize) {
    *used_seize = false;
    if (ptrace(PTRACE_SEIZE, tid, NULL, NULL) == 0) {
        *used_seize = true;
        if (ptrace(PTRACE_INTERRUPT, tid, NULL, NULL) != 0) {
            int err = errno;
            ptrace(PTRACE_DETACH, tid, NULL, NULL);
            return (err == ESRCH) ? TID_STOP_EXITED : TID_STOP_ERR;
        }
    } else {
        if (errno == ESRCH) return TID_STOP_EXITED;
        if (ptrace(PTRACE_ATTACH, tid, NULL, NULL) != 0) {
            return (errno == ESRCH) ? TID_STOP_EXITED : TID_STOP_ERR;
        }
    }

    for (int tries = 0; tries < 32; tries++) {
        int status = 0;
        pid_t r = waitpid(tid, &status, __WALL);
        if (r < 0) {
            if (errno == EINTR) continue;
            int err = errno;
            ptrace(PTRACE_DETACH, tid, NULL, NULL);
            return (err == ECHILD || err == ESRCH) ? TID_STOP_EXITED : TID_STOP_ERR;
        }
        if (WIFEXITED(status) || WIFSIGNALED(status)) {
            return TID_STOP_EXITED;
        }
        if (WIFSTOPPED(status)) {
            int sig = WSTOPSIG(status);
            if (*used_seize) {
                if ((status >> 16) == PTRACE_EVENT_STOP || sig == SIGSTOP || sig == SIGTRAP) {
                    return TID_STOP_OK;
                }
                ptrace(PTRACE_CONT, tid, NULL, (void *)(uintptr_t)sig);
                ptrace(PTRACE_INTERRUPT, tid, NULL, NULL);
                continue;
            } else {
                if (sig == SIGSTOP) return TID_STOP_OK;
                ptrace(PTRACE_CONT, tid, NULL, (void *)(uintptr_t)sig);
                continue;
            }
        }
    }
    ptrace(PTRACE_DETACH, tid, NULL, NULL);
    return TID_STOP_ERR;
}

static bool quiesce_process(int32_t pid, tid_set_t *ts) {
    ts->count = 0;
    char task_dir[64];
    snprintf(task_dir, sizeof(task_dir), "/proc/%d/task", pid);

    for (int round = 0; round < 4; round++) {
        DIR *d = opendir(task_dir);
        if (!d) {
            detach_all(ts);
            return false;
        }
        bool added_any = false;
        struct dirent *de;
        while ((de = readdir(d)) != NULL) {
            if (!isdigit((unsigned char)de->d_name[0])) continue;
            pid_t tid = (pid_t)strtol(de->d_name, NULL, 10);
            if (tid <= 0 || tid_set_contains(ts, tid)) continue;
            if (ts->count >= MAX_TIDS) {
                closedir(d);
                detach_all(ts);
                return false;
            }
            bool used_seize = false;
            tid_stop_rc_t src = stop_one_tid(tid, &used_seize);
            if (src == TID_STOP_OK) {
                ts->tids[ts->count]   = tid;
                ts->seized[ts->count] = used_seize;
                ts->count++;
                added_any = true;
            } else if (src == TID_STOP_EXITED) {
                continue;
            } else {
                closedir(d);
                detach_all(ts);
                return false;
            }
        }
        closedir(d);
        if (!added_any) break;
    }
    return ts->count > 0;
}

static bool any_thread_pc_in_range(const tid_set_t *ts, uint64_t start_va, uint32_t size) {
#ifdef __aarch64__
    for (int i = 0; i < ts->count; i++) {
        struct user_pt_regs regs;
        a2h_memset(&regs, 0, sizeof(regs));
        struct iovec iov = { .iov_base = &regs, .iov_len = sizeof(regs) };
        if (ptrace(PTRACE_GETREGSET, ts->tids[i], (void *)(uintptr_t)NT_PRSTATUS, &iov) != 0) {
            return true;
        }
        uint64_t pc = regs.pc;
        if (pc >= start_va && pc < start_va + (uint64_t)size) {
            return true;
        }
    }
    return false;
#else
    (void)ts; (void)start_va; (void)size;
    return false;
#endif
}

static bool poketext_buffer(pid_t tid, uint64_t va, const uint8_t *buf, uint32_t len) {
    size_t step = sizeof(long);
    for (uint32_t off = 0; off < len; off += (uint32_t)step) {
        long word = 0;
        uint32_t chunk = (len - off >= step) ? (uint32_t)step : (len - off);
        if (chunk < step) {
            errno = 0;
            long cur = ptrace(PTRACE_PEEKTEXT, tid, (void *)(uintptr_t)(va + off), NULL);
            if (cur == -1L && errno != 0) return false;
            word = cur;
        }
        a2h_memcpy(&word, buf + off, chunk);
        if (ptrace(PTRACE_POKETEXT, tid, (void *)(uintptr_t)(va + off), (void *)(uintptr_t)word) != 0) {
            return false;
        }
    }
    return true;
}

static bool peektext_verify(pid_t tid, uint64_t va, const uint8_t *expected, uint32_t len) {
    size_t step = sizeof(long);
    for (uint32_t off = 0; off < len; off += (uint32_t)step) {
        errno = 0;
        long word = ptrace(PTRACE_PEEKTEXT, tid, (void *)(uintptr_t)(va + off), NULL);
        if (word == -1L && errno != 0) return false;
        uint32_t chunk = (len - off >= step) ? (uint32_t)step : (len - off);
        if (a2h_memcmp(&word, expected + off, chunk) != 0) return false;
    }
    return true;
}

int a2h_ptrace_patch_text(int32_t pid, uint64_t func_va, uint32_t func_size,
                          const uint8_t *new_code, const uint8_t *rollback_code,
                          char *err_buf, size_t err_cap) {
    if (pid <= 1 || !new_code || func_size == 0 || (func_va & 3u) != 0 || (func_size & 3u) != 0) {
        if (err_buf) a2h_strlcpy(err_buf, "invalid ptrace patch arguments", err_cap);
        return A2H_RC_INVALID;
    }

    tid_set_t ts;
    bool safe_quiesced = false;
    for (int attempt = 0; attempt < 8; attempt++) {
        if (!quiesce_process(pid, &ts)) {
            if (err_buf) a2h_strlcpy(err_buf, "failed to quiesce HAL thread group", err_cap);
            return A2H_RC_UNAVAILABLE;
        }
        if (!any_thread_pc_in_range(&ts, func_va, func_size)) {
            safe_quiesced = true;
            break;
        }
        detach_all(&ts);
        struct timespec req = { .tv_sec = 0, .tv_nsec = 2000000L }; /* 2 ms */
        nanosleep(&req, NULL);
    }

    if (!safe_quiesced) {
        if (err_buf) a2h_strlcpy(err_buf, "HAL thread PC remained inside is_A2H_app after 8 retries", err_cap);
        return A2H_RC_UNAVAILABLE;
    }

    pid_t lead = ts.tids[0];
    bool write_ok = poketext_buffer(lead, func_va, new_code, func_size);
    if (syscall(__NR_membarrier, MEMBARRIER_CMD_GLOBAL_EXPEDITED, 0) != 0) {
        (void)syscall(__NR_membarrier, MEMBARRIER_CMD_GLOBAL, 0);
    }
    bool verify_ok = write_ok && peektext_verify(lead, func_va, new_code, func_size);

    if (!verify_ok) {
        if (rollback_code) {
            (void)poketext_buffer(lead, func_va, rollback_code, func_size);
            (void)syscall(__NR_membarrier, MEMBARRIER_CMD_GLOBAL_EXPEDITED, 0);
        }
        detach_all(&ts);
        if (err_buf) {
            a2h_strlcpy(err_buf,
                        write_ok ? "PTRACE_PEEKTEXT readback mismatch; rolled back"
                                 : "PTRACE_POKETEXT failed; rolled back",
                        err_cap);
        }
        return A2H_RC_IO;
    }

    detach_all(&ts);
    return A2H_RC_OK;
}

/* ---- Rollback Snapshot Persistence (/data/local/tmp/a2h_v2/rollback.bin, Lite-compatible ARB2 376B) ---- */
#define A2H_ROLLBACK_MAGIC 0x32425241u /* "ARB2" */

typedef struct {
    uint32_t magic;
    int32_t  hal_pid;
    uint64_t hal_starttime;
    uint64_t elf_base;
    uint64_t func_va;
    uint64_t pool_va;
    uint32_t func_size;
    uint32_t reserved;
    char     elf_sha256[65];
    uint8_t  pad[7];
    uint8_t  stock_code[A2H_MAX_STOCK_FUNC_SZ];
} a2h_rollback_file_t;

_Static_assert(sizeof(a2h_rollback_file_t) == 376, "a2h_rollback_file_t must be 376 bytes (ARB2 Lite ABI)");

bool a2h_rollback_save(const a2h_hal_ctx_t *hal, const char *path) {
    if (!hal || !hal->tier0.valid || !path) return false;
    a2h_rollback_file_t rb;
    a2h_memset(&rb, 0, sizeof(rb));
    rb.magic         = A2H_ROLLBACK_MAGIC;
    rb.hal_pid       = hal->pid;
    rb.hal_starttime = hal->starttime_ticks;
    rb.elf_base      = hal->elf_base;
    rb.func_va       = hal->elf_base + hal->tier0.is_a2h_app_va;
    rb.pool_va       = hal->elf_base + hal->tier0.rw_pool_va;
    rb.func_size     = hal->tier0.is_a2h_app_size;
    a2h_strlcpy(rb.elf_sha256, hal->elf_sha256, sizeof(rb.elf_sha256));
    /* Always persist authoritative dm-verity disk stock_code, NEVER patched RAM! */
    a2h_memcpy(rb.stock_code, hal->tier0.stock_code, hal->tier0.is_a2h_app_size);

    const char *slash = strrchr(path, '/');
    if (!slash) return false;
    char dir[256];
    size_t dlen = (size_t)(slash - path);
    if (dlen == 0 || dlen >= sizeof(dir)) return false;
    a2h_memcpy(dir, path, dlen);
    dir[dlen] = '\0';
    return a2h_write_file_atomic(dir, slash + 1, &rb, sizeof(rb), 0600) == A2H_RC_OK;
}

bool a2h_rollback_exists_for_hal(const a2h_hal_ctx_t *hal, const char *path,
                                 uint8_t out_stock[A2H_MAX_STOCK_FUNC_SZ],
                                 uint32_t *out_size) {
    if (!hal || !path) return false;
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    a2h_rollback_file_t rb;
    ssize_t n = read(fd, &rb, sizeof(rb));
    close(fd);
    if (n != (ssize_t)sizeof(rb)) return false;
    if (rb.magic != A2H_ROLLBACK_MAGIC) return false;
    if (rb.hal_pid != hal->pid || rb.hal_starttime != hal->starttime_ticks ||
        rb.elf_base != hal->elf_base ||
        rb.func_va != hal->elf_base + hal->tier0.is_a2h_app_va ||
        rb.pool_va != hal->elf_base + hal->tier0.rw_pool_va) {
        return false;
    }
    if (a2h_strcmp(rb.elf_sha256, hal->elf_sha256) != 0) return false;
    if (rb.func_size < 0x70u || rb.func_size > A2H_MAX_STOCK_FUNC_SZ) return false;
    /* Cross-verify rollback.stock_code against authoritative dm-verity on-disk ELF stock_code */
    if (hal->tier0.valid) {
        if (rb.func_size != hal->tier0.is_a2h_app_size ||
            a2h_memcmp(rb.stock_code, hal->tier0.stock_code, rb.func_size) != 0) {
            return false;
        }
    }
    if (out_stock) a2h_memcpy(out_stock, rb.stock_code, rb.func_size);
    if (out_size)  *out_size = rb.func_size;
    return true;
}

void a2h_rollback_clear(const char *path) {
    if (path) unlink(path);
}
