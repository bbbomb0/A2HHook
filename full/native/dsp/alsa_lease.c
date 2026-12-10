/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_FREESTANDING

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "alsa_lease.h"
#include "a2h/lra_f0.h"
#include "a2h/util.h"

#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/random.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/system_properties.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define A2H_HEARTBEAT_INTERVAL_MS 100u
#define A2H_GUARDIAN_TIMEOUT_MS   1000u

static const char *const A2H_CARRIER_NAMES[2] = {
    "I2SOUT4_CH3 DL3_CH1",
    "I2SOUT4_CH4 DL3_CH2"
};

static const char *const A2H_CS35L43_NAMES[A2H_CS35L43_CHECK_COUNT] = {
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

/* =========================================================================
 * Time & Process Identity Utilities
 * ========================================================================= */

uint64_t a2h_mono_ns(void) {
    return a2h_monotonic_ns();
}

uint64_t a2h_mono_ms(void) {
    return a2h_monotonic_ms();
}

bool a2h_read_boot_id(char out[37]) {
    if (!out) return false;
    memset(out, 0, 37);
    int fd = open("/proc/sys/kernel/random/boot_id", O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    char buf[64];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n < 36) return false;
    buf[n] = '\0';
    memcpy(out, buf, 36);
    out[36] = '\0';
    return true;
}

bool a2h_read_proc_starttime(pid_t pid, uint64_t *out_start) {
    if (pid <= 0 || !out_start) return false;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/stat", (int)pid);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char buf[1024];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';

    /* Skip past "(comm)" safely via last ')' */
    char *rp = strrchr(buf, ')');
    if (!rp || rp[1] != ' ') return false;
    char *p = rp + 2;

    /* After ") ", field 3 is state; field 22 is starttime (index 19 after state) */
    int field = 3;
    while (*p && field < 22) {
        while (*p && *p != ' ') p++;
        while (*p == ' ') p++;
        field++;
    }
    if (field != 22 || !isdigit((unsigned char)*p)) return false;
    char *end = NULL;
    unsigned long long val = strtoull(p, &end, 10);
    if (end == p) return false;
    *out_start = (uint64_t)val;
    return true;
}

bool a2h_proc_is_alive_with_start(pid_t pid, uint64_t expected_start) {
    if (pid <= 0 || expected_start == 0) return false;
    if (kill(pid, 0) != 0 && errno == ESRCH) return false;
    uint64_t cur_start = 0;
    if (!a2h_read_proc_starttime(pid, &cur_start)) return false;
    if (cur_start != expected_start) return false;
    /* Also check not zombie */
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/stat", (int)pid);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char buf[512];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';
    char *rp = strrchr(buf, ')');
    if (!rp || rp[1] != ' ') return false;
    return rp[2] != 'Z' && rp[2] != 'X';
}

/* =========================================================================
 * Dynamic Hardware Discovery (/proc/asound/pcm, f0_stored, vibe_state)
 * ========================================================================= */

bool a2h_discover_dl3_pcm(char *out_path, size_t cap, int *out_card, int *out_dev) {
    if (!out_path || cap < 24) return false;
    FILE *fp = fopen("/proc/asound/pcm", "r");
    if (!fp) return false;

    char line[256];
    int found_count = 0;
    int best_card = -1, best_dev = -1;
    while (fgets(line, sizeof(line), fp)) {
        int card = -1, dev = -1;
        if (sscanf(line, "%d-%d:", &card, &dev) != 2) continue;
        if (!strstr(line, "Playback_3 (*)")) continue;
        if (!strstr(line, "playback 1")) continue;
        if (strstr(line, "capture")) continue;
        best_card = card;
        best_dev = dev;
        found_count++;
    }
    fclose(fp);
    if (found_count != 1 || best_card < 0 || best_dev < 0) return false;

    snprintf(out_path, cap, "/dev/snd/pcmC%dD%dp", best_card, best_dev);
    if (out_card) *out_card = best_card;
    if (out_dev) *out_dev = best_dev;
    return true;
}

double a2h_read_lra_f0_hz(void) {
    return a2h_read_lra_f0_hz_uncached();
}

/* =========================================================================
 * G2: MT6991 Zero-XRUN RT Tuning & Dynamic Afe_ISR_Handle IRQ Steering
 * ========================================================================= */

struct a2h_sched_attr {
    uint32_t size;
    uint32_t sched_policy;
    uint64_t sched_flags;
    int32_t  sched_nice;
    uint32_t sched_priority;
    uint64_t sched_runtime;
    uint64_t sched_deadline;
    uint64_t sched_period;
    uint32_t sched_util_min;
    uint32_t sched_util_max;
};

void a2h_apply_rt_tuning(void) {
    /* 1. Pin to quiet mid-cores CPU 4-6 (avoids Mali GPU IRQ-heavy CPU0 on MT6991) */
    cpu_set_t set;
    CPU_ZERO(&set);
    long ncpu = sysconf(_SC_NPROCESSORS_CONF);
    if (ncpu >= 7) {
        CPU_SET(4, &set);
        CPU_SET(5, &set);
        CPU_SET(6, &set);
    } else if (ncpu >= 2) {
        for (long c = 1; c < ncpu && c < CPU_SETSIZE; c++) CPU_SET((int)c, &set);
    }
    if (CPU_COUNT(&set) > 0) {
        (void)sched_setaffinity(0, sizeof(set), &set);
    }

    /* 2. SCHED_FIFO priority 3 */
    struct sched_param sp;
    memset(&sp, 0, sizeof(sp));
    sp.sched_priority = 3;
    (void)sched_setscheduler(0, SCHED_FIFO, &sp);

    /* 3. uclamp_min = 256 (KEEP_POLICY | KEEP_PARAMS | UTIL_CLAMP_MIN = 0x38) */
#ifdef SYS_sched_setattr
    struct a2h_sched_attr attr;
    memset(&attr, 0, sizeof(attr));
    attr.size = sizeof(attr);
    attr.sched_flags = 0x08ull | 0x10ull | 0x20ull;
    attr.sched_util_min = 256u;
    (void)syscall(SYS_sched_setattr, 0, &attr, 0u);
#endif

    /* 4. Lock pages in RAM (best-effort) */
    (void)mlockall(MCL_CURRENT | MCL_FUTURE);
}

static bool a2h_cpu4_online(void) {
    int fd = open("/sys/devices/system/cpu/cpu4/online", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char c = '0';
    ssize_t n = read(fd, &c, 1);
    close(fd);
    return n == 1 && c == '1';
}

static int a2h_find_afe_irq_num(void) {
    FILE *fp = fopen("/proc/interrupts", "r");
    if (!fp) return -1;
    char line[512];
    int found = -1;
    while (fgets(line, sizeof(line), fp)) {
        if (!strstr(line, "Afe_ISR_Handle")) continue;
        char *p = line;
        while (*p == ' ' || *p == '\t') p++;
        char *end = NULL;
        long irq = strtol(p, &end, 10);
        if (end != p && *end == ':' && irq > 0 && irq < 65536) {
            found = (int)irq;
            break;
        }
    }
    fclose(fp);
    return found;
}

static void a2h_steer_afe_irq(a2h_alsa_lease_t *l) {
    l->afe_irq_num = -1;
    l->afe_irq_steered = false;
    l->afe_irq_orig_affinity[0] = '\0';
    if (!a2h_cpu4_online()) return;

    int irq = a2h_find_afe_irq_num();
    if (irq <= 0) return;

    char path[96];
    snprintf(path, sizeof(path), "/proc/irq/%d/smp_affinity_list", irq);
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return;
    char orig[32];
    ssize_t n = read(fd, orig, sizeof(orig) - 1);
    close(fd);
    if (n <= 0) return;
    orig[n] = '\0';
    while (n > 0 && (orig[n - 1] == '\n' || orig[n - 1] == '\r' || orig[n - 1] == ' ')) {
        orig[--n] = '\0';
    }
    if (orig[0] == '\0') return;

    int wfd = open(path, O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (wfd < 0) return;
    ssize_t w = write(wfd, "4\n", 2);
    close(wfd);
    if (w == 2) {
        l->afe_irq_num = irq;
        l->afe_irq_steered = true;
        snprintf(l->afe_irq_orig_affinity, sizeof(l->afe_irq_orig_affinity), "%s", orig);
    }
}

static void a2h_restore_afe_irq(a2h_alsa_lease_t *l) {
    if (!l || !l->afe_irq_steered || l->afe_irq_num <= 0 || l->afe_irq_orig_affinity[0] == '\0') {
        return;
    }
    char path[96];
    snprintf(path, sizeof(path), "/proc/irq/%d/smp_affinity_list", l->afe_irq_num);
    int wfd = open(path, O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (wfd >= 0) {
        char buf[40];
        int len = snprintf(buf, sizeof(buf), "%s\n", l->afe_irq_orig_affinity);
        if (len > 0) (void)write(wfd, buf, (size_t)len);
        close(wfd);
    }
    l->afe_irq_steered = false;
}

/* =========================================================================
 * G1: fallback_asp_pcm -> Stock Path 1 A2H Handoff Fix (vibrator_audio_socket_0)
 * ========================================================================= */

bool a2h_pcm_handoff_notify_stop(void) {
    /* 1. Non-destructively verify /dev/snd/pcmC0D8p is free (zero HW_PARAMS/writes!) */
    int d8_fd = open("/dev/snd/pcmC0D8p", O_WRONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (d8_fd < 0) {
        /* EBUSY means external RichTap/dynamic haptic stream is genuinely active -> ABORT! */
        return false;
    }

    /* 2. Connect /dev/socket/vibrator_audio_socket_0 (AF_UNIX, SOCK_SEQPACKET) */
    int sfd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (sfd < 0) {
        close(d8_fd);
        return false;
    }

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    snprintf(addr.sun_path, sizeof(addr.sun_path), "/dev/socket/vibrator_audio_socket_0");

    bool ok = false;
    if (connect(sfd, (const struct sockaddr *)&addr, sizeof(addr)) == 0) {
        /* 72-byte zeroed STOP packet: LE u32@0=42, u32@4=1, u8@8=0 (active=false) */
        uint8_t msg[72];
        memset(msg, 0, sizeof(msg));
        msg[0] = 42u;
        msg[4] = 1u;
        msg[8] = 0u;
        if (send(sfd, msg, sizeof(msg), MSG_NOSIGNAL) == (ssize_t)sizeof(msg)) {
            struct pollfd pfd = { .fd = sfd, .events = POLLIN };
            if (poll(&pfd, 1, 700) == 1 && (pfd.revents & POLLIN)) {
                uint8_t ack[8];
                ssize_t r = recv(sfd, ack, sizeof(ack), 0);
                if (r >= 2 && ack[0] == 0x01u && ack[1] == 0x00u) {
                    ok = true;
                }
            }
        }
    }

    close(sfd);
    close(d8_fd);
    return ok;
}

int a2h_open_vibe_state_fd(void) {
    static const char *const paths[] = {
        "/sys/bus/i2c/devices/1-0043/input/input3/default/vibe_state",
        "/sys/devices/platform/soc/13930000.i2c/i2c-1/1-0043/input/input3/default/vibe_state"
    };
    for (size_t i = 0; i < sizeof(paths) / sizeof(paths[0]); i++) {
        int fd = open(paths[i], O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
        if (fd >= 0) return fd;
    }
    return -1;
}

int a2h_read_vibe_state(int fd) {
    if (fd < 0) return -1;
    char buf[32];
    ssize_t n = pread(fd, buf, sizeof(buf) - 1, 0);
    if (n <= 0) return -1;
    buf[n] = '\0';
    int val = -1;
    if (sscanf(buf, "%d", &val) != 1) return -1;
    return val;
}

/* =========================================================================
 * Low-Level ALSA Control Helpers (Zero Hardcoded numid!)
 * ========================================================================= */

static bool ctl_find_by_name(int fd, const char *name, struct snd_ctl_elem_info *out_info) {
    struct snd_ctl_elem_info info;
    memset(&info, 0, sizeof(info));
    info.id.iface = SNDRV_CTL_ELEM_IFACE_MIXER;
    size_t len = strlen(name);
    if (len >= sizeof(info.id.name)) return false;
    memcpy(info.id.name, name, len + 1);
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) != 0) return false;
    if (strcmp((const char *)info.id.name, name) != 0) return false;
    if (out_info) *out_info = info;
    return true;
}

static bool ctl_is_owned(int fd, const struct snd_ctl_elem_id *id) {
    struct snd_ctl_elem_info info;
    memset(&info, 0, sizeof(info));
    info.id = *id;
    unsigned bits = SNDRV_CTL_ELEM_ACCESS_LOCK | SNDRV_CTL_ELEM_ACCESS_OWNER;
    return ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) == 0 && (info.access & bits) == bits;
}

static bool ctl_is_foreign_locked(const struct snd_ctl_elem_info *info) {
    return (info->access & SNDRV_CTL_ELEM_ACCESS_LOCK) != 0 &&
           (info->access & SNDRV_CTL_ELEM_ACCESS_OWNER) == 0;
}

static bool ctl_read_int(int fd, const struct snd_ctl_elem_id *id, long *out_val) {
    struct snd_ctl_elem_value v;
    memset(&v, 0, sizeof(v));
    v.id = *id;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_READ, &v) != 0) return false;
    *out_val = v.value.integer.value[0];
    return true;
}

static bool ctl_write_int_verify(int fd, const struct snd_ctl_elem_id *id, long val) {
    struct snd_ctl_elem_value v;
    memset(&v, 0, sizeof(v));
    v.id = *id;
    v.value.integer.value[0] = val;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_WRITE, &v) != 0) return false;
    long rb = -1;
    return ctl_read_int(fd, id, &rb) && rb == val;
}

static bool ctl_read_enum_idx(int fd, const struct snd_ctl_elem_id *id, unsigned *out_idx) {
    struct snd_ctl_elem_value v;
    memset(&v, 0, sizeof(v));
    v.id = *id;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_READ, &v) != 0) return false;
    *out_idx = v.value.enumerated.item[0];
    return true;
}

static bool ctl_read_enum_str(int fd, const struct snd_ctl_elem_id *id,
                              unsigned *out_idx, char *out_str, size_t cap) {
    struct snd_ctl_elem_info info;
    memset(&info, 0, sizeof(info));
    info.id = *id;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) != 0) return false;
    if (info.type != SNDRV_CTL_ELEM_TYPE_ENUMERATED) return false;
    unsigned idx = 0;
    if (!ctl_read_enum_idx(fd, id, &idx)) return false;
    if (idx >= info.value.enumerated.items) return false;
    info.value.enumerated.item = idx;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) != 0) return false;
    if (out_idx) *out_idx = idx;
    if (out_str && cap > 0) {
        snprintf(out_str, cap, "%s", info.value.enumerated.name);
    }
    return true;
}

static bool ctl_find_enum_item(int fd, const struct snd_ctl_elem_id *id,
                               const char *label, unsigned *out_idx) {
    struct snd_ctl_elem_info info;
    memset(&info, 0, sizeof(info));
    info.id = *id;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) != 0) return false;
    if (info.type != SNDRV_CTL_ELEM_TYPE_ENUMERATED) return false;
    unsigned items = info.value.enumerated.items;
    for (unsigned i = 0; i < items; i++) {
        info.value.enumerated.item = i;
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) != 0) return false;
        if (strcmp(info.value.enumerated.name, label) == 0) {
            *out_idx = i;
            return true;
        }
    }
    return false;
}

static bool ctl_write_enum_verify(int fd, const struct snd_ctl_elem_id *id, unsigned idx) {
    struct snd_ctl_elem_value v;
    memset(&v, 0, sizeof(v));
    v.id = *id;
    v.value.enumerated.item[0] = idx;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_WRITE, &v) != 0) return false;
    unsigned rb = 0xFFFFu;
    return ctl_read_enum_idx(fd, id, &rb) && rb == idx;
}

static bool ctl_snapshot_cs35l43(int fd,
                                 a2h_cs35l43_snapshot_t *snap,
                                 struct snd_ctl_elem_id *out_ids) {
    memset(snap, 0, sizeof(*snap));
    snap->b_asprx1_slot = -1;
    snap->t_asprx1_slot = -1;

    for (unsigned i = 0; i < A2H_CS35L43_CHECK_COUNT; i++) {
        struct snd_ctl_elem_info info;
        if (!ctl_find_by_name(fd, A2H_CS35L43_NAMES[i], &info) || info.count != 1) {
            return false;
        }
        if (out_ids) out_ids[i] = info.id;
        if (i < 2u) {
            if (info.type != SNDRV_CTL_ELEM_TYPE_INTEGER) return false;
            long val = -1;
            if (!ctl_read_int(fd, &info.id, &val)) return false;
            if (i == 0u) snap->b_asprx1_slot = (int32_t)val;
            else         snap->t_asprx1_slot = (int32_t)val;
        } else {
            char label[24];
            memset(label, 0, sizeof(label));
            if (!ctl_read_enum_str(fd, &info.id, NULL, label, sizeof(label))) return false;
            char *dst = NULL;
            switch (i) {
                case 2:  dst = snap->b_dsp_rx1_src; break;
                case 3:  dst = snap->b_dsp_rx2_src; break;
                case 4:  dst = snap->t_dsp_rx1_src; break;
                case 5:  dst = snap->t_dsp_rx2_src; break;
                case 6:  dst = snap->b_dsp_rx3_src; break;
                case 7:  dst = snap->t_dsp_rx3_src; break;
                case 8:  dst = snap->b_pcm_src;     break;
                case 9:  dst = snap->t_pcm_src;     break;
                case 10: dst = snap->b_hr_pcm_src;  break;
                case 11: dst = snap->t_hr_pcm_src;  break;
                default: break;
            }
            if (dst) snprintf(dst, 24, "%s", label);
        }
    }
    return true;
}

static bool ctl_check_static_bus_invariants(int fd, bool *out_dsp_bypass, bool *out_bus_ok) {
    *out_dsp_bypass = false;
    *out_bus_ok = false;

    struct snd_ctl_elem_info info;
    /* DSP Bypass must be Off (0) */
    if (ctl_find_by_name(fd, "DSP Bypass", &info)) {
        long val = 0;
        if (ctl_read_int(fd, &info.id, &val) && val != 0) {
            *out_dsp_bypass = true;
        }
    }

    bool ch4_ok = false, master_ok = false, dspa_ok = false;
    char label[32];

    if (ctl_find_by_name(fd, "I2SOUT4_CH_NUM", &info) &&
        ctl_read_enum_str(fd, &info.id, NULL, label, sizeof(label))) {
        ch4_ok = (strcmp(label, "4CH") == 0);
    }
    if (ctl_find_by_name(fd, "I2SOUT4_SLAVE_MODE", &info) &&
        ctl_read_enum_str(fd, &info.id, NULL, label, sizeof(label))) {
        master_ok = (strcmp(label, "Master") == 0);
    }
    if (ctl_find_by_name(fd, "ASP Mode", &info) &&
        ctl_read_enum_str(fd, &info.id, NULL, label, sizeof(label))) {
        dspa_ok = (strcmp(label, "DSP A") == 0);
    }

    *out_bus_ok = ch4_ok && master_ok && dspa_ok;
    return true;
}

/* Read existing dsp_lease.lock for Non-Adoption verification (zero writes!) */
static void inspect_existing_lease_file(const char *runtime_dir,
                                        const uint8_t own_token[16],
                                        a2h_lease_probe_input_t *in,
                                        a2h_dsp_l3_telemetry_t *opt_l3) {
    if (!runtime_dir || !runtime_dir[0]) return;
    char path[320];
    snprintf(path, sizeof(path), "%s/dsp_lease.lock", runtime_dir);

    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) {
        if (errno != ENOENT) {
            /* Symlink or unreadable -> treat as unsafe foreign lock */
            in->lock_file_present = true;
            in->lock_file_nlink_ok = false;
            in->lock_file_sha_ok = false;
        }
        return;
    }

    in->lock_file_present = true;
    struct stat st;
    if (fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_uid == 0 && st.st_nlink == 1) {
        in->lock_file_nlink_ok = true;
    } else {
        in->lock_file_nlink_ok = false;
    }

    a2h_dsp_lease_record_t rec;
    memset(&rec, 0, sizeof(rec));
    ssize_t n = read(fd, &rec, sizeof(rec));
    close(fd);

    if (n == (ssize_t)sizeof(rec) && a2h_lease_record_verify(&rec)) {
        in->lock_file_sha_ok = true;
        char cur_boot[37];
        if (a2h_read_boot_id(cur_boot) && strncmp(cur_boot, rec.boot_id, 36) == 0) {
            in->lock_same_boot_id = true;
        }
        if (own_token && memcmp(own_token, rec.owner_token, 16) == 0) {
            in->lock_same_owner_token = true;
        }
        in->lock_holder_alive = a2h_proc_is_alive_with_start((pid_t)rec.pid, rec.starttime);
        in->lock_guardian_alive = a2h_proc_is_alive_with_start((pid_t)rec.guardian_pid, rec.guardian_start);
        if (opt_l3 && in->lock_same_boot_id && (in->lock_holder_alive || in->lock_guardian_alive)) {
            opt_l3->lease_held = true;
            opt_l3->busy_foreign = !in->lock_same_owner_token;
            opt_l3->lease_generation = rec.generation;
            opt_l3->dsp_pid = rec.pid;
            opt_l3->guardian_pid = rec.guardian_pid;
            snprintf(opt_l3->lease_owner, sizeof(opt_l3->lease_owner), "%s",
                     in->lock_same_owner_token ? "self" : "foreign");
        }
    } else {
        in->lock_file_sha_ok = false;
    }
}

/* =========================================================================
 * Pure Read-Only Hardware Probe (Zero ALSA Writes!)
 * ========================================================================= */

a2h_probe_status_t a2h_alsa_probe_readonly(const char *runtime_dir,
                                           a2h_sink_kind_t target_kind,
                                           a2h_sink_probe_info_t *out_probe,
                                           a2h_dsp_l3_telemetry_t *out_l3) {
    a2h_sink_probe_info_t p;
    memset(&p, 0, sizeof(p));
    p.kind = target_kind;
    p.sample_rate = A2H_DSP_OUTPUT_RATE_HZ;
    p.channels = 2;
    p.period_frames = A2H_DSP_PERIOD_FRAMES;
    p.lra_f0_hz = a2h_read_lra_f0_hz();

    a2h_dsp_l3_telemetry_t l3;
    memset(&l3, 0, sizeof(l3));
    l3.cs35l43_checks_total = A2H_CS35L43_CHECK_COUNT;
    snprintf(l3.lease_owner, sizeof(l3.lease_owner), "none");

    int card = -1, dev = -1;
    if (!a2h_discover_dl3_pcm(p.endpoint, sizeof(p.endpoint), &card, &dev)) {
        p.status = A2H_PROBE_UNSUPPORTED;
        snprintf(p.reason, sizeof(p.reason), "DL3 Playback_3 PCM node not found");
        if (out_probe) *out_probe = p;
        if (out_l3) *out_l3 = l3;
        return p.status;
    }

    int ctl_fd = open("/dev/snd/controlC0", O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (ctl_fd < 0) {
        p.status = (errno == EACCES || errno == EPERM) ? A2H_PROBE_PERM_DENIED : A2H_PROBE_IO_ERROR;
        snprintf(p.reason, sizeof(p.reason), "open controlC0 failed: errno=%d", errno);
        if (out_probe) *out_probe = p;
        if (out_l3) *out_l3 = l3;
        return p.status;
    }

    a2h_lease_probe_input_t in;
    memset(&in, 0, sizeof(in));

    struct snd_ctl_elem_info info_src, info_a2h, info_pcm, info_c0, info_c1;
    if (!ctl_find_by_name(ctl_fd, "Haptics Source", &info_src) ||
        !ctl_find_by_name(ctl_fd, "ASP A2H Slot", &info_a2h) ||
        !ctl_find_by_name(ctl_fd, "ASP PCM Slot", &info_pcm) ||
        !ctl_find_by_name(ctl_fd, A2H_CARRIER_NAMES[0], &info_c0) ||
        !ctl_find_by_name(ctl_fd, A2H_CARRIER_NAMES[1], &info_c1)) {
        close(ctl_fd);
        p.status = A2H_PROBE_UNSUPPORTED;
        snprintf(p.reason, sizeof(p.reason), "Required CS40L26A/I2SOUT4 ALSA controls missing");
        if (out_probe) *out_probe = p;
        if (out_l3) *out_l3 = l3;
        return p.status;
    }

    /* Verify required enum items exist */
    unsigned idx_off = 0, idx_pcm = 0, idx_a2h = 0, idx_s0 = 0, idx_s2 = 0;
    bool enums_ok = ctl_find_enum_item(ctl_fd, &info_src.id, "Off", &idx_off) &&
                    ctl_find_enum_item(ctl_fd, &info_src.id,
                                       target_kind == A2H_SINK_TDM_PCM_SLOT2 ? "PCM" : "A2H",
                                       target_kind == A2H_SINK_TDM_PCM_SLOT2 ? &idx_pcm : &idx_a2h) &&
                    ctl_find_enum_item(ctl_fd, &info_a2h.id, "0", &idx_s0) &&
                    ctl_find_enum_item(ctl_fd, &info_a2h.id, "2", &idx_s2);
    if (!enums_ok) {
        close(ctl_fd);
        p.status = A2H_PROBE_UNSUPPORTED;
        snprintf(p.reason, sizeof(p.reason), "Required enum items missing on CS40L26A");
        if (out_probe) *out_probe = p;
        if (out_l3) *out_l3 = l3;
        return p.status;
    }

    in.any_foreign_elem_lock = ctl_is_foreign_locked(&info_src) ||
                               ctl_is_foreign_locked(&info_a2h) ||
                               ctl_is_foreign_locked(&info_pcm) ||
                               ctl_is_foreign_locked(&info_c0) ||
                               ctl_is_foreign_locked(&info_c1);

    unsigned cur_src = 0, cur_a2h = 0, cur_pcm = 0;
    ctl_read_enum_str(ctl_fd, &info_src.id, &cur_src, l3.haptics_source, sizeof(l3.haptics_source));
    ctl_read_enum_str(ctl_fd, &info_a2h.id, &cur_a2h, l3.asp_a2h_slot, sizeof(l3.asp_a2h_slot));
    ctl_read_enum_str(ctl_fd, &info_pcm.id, &cur_pcm, l3.asp_pcm_slot, sizeof(l3.asp_pcm_slot));
    in.haptics_source = (cur_src == idx_off) ? 0u : 1u;
    in.asp_a2h_slot = (cur_a2h == idx_s0) ? 0u : 1u;

    long c0_val = 0, c1_val = 0;
    ctl_read_int(ctl_fd, &info_c0.id, &c0_val);
    ctl_read_int(ctl_fd, &info_c1.id, &c1_val);
    in.ch3_dl3_on = (c0_val != 0) ? 1u : 0u;
    in.ch4_dl3_on = (c1_val != 0) ? 1u : 0u;
    l3.dl3_ch3_on = (c0_val != 0);
    l3.dl3_ch4_on = (c1_val != 0);

    ctl_check_static_bus_invariants(ctl_fd, &in.dsp_bypass, &in.bus_4ch_master_dspa_ok);
    p.dsp_bypass = in.dsp_bypass;

    bool cs_read_ok = ctl_snapshot_cs35l43(ctl_fd, &in.cs35l43, NULL);
    close(ctl_fd);

    if (!cs_read_ok) {
        p.status = A2H_PROBE_ISOLATION_FAIL;
        snprintf(p.reason, sizeof(p.reason), "CS35L43 isolation controls unreadable");
        if (out_probe) *out_probe = p;
        if (out_l3) *out_l3 = l3;
        return p.status;
    }

    inspect_existing_lease_file(runtime_dir, NULL, &in, &l3);

    a2h_cs35l43_verdict_t iso;
    bool can_clean = false;
    p.status = a2h_lease_evaluate_non_adoption(&in, &iso, &can_clean, p.reason, sizeof(p.reason));
    p.cs35l43_ok = iso.ok;
    p.cs35l43_passed = iso.passed_count;

    l3.cs35l43_isolation_ok = iso.ok;
    l3.cs35l43_checks_passed = iso.passed_count;
    l3.cs35l43_checks_total = iso.total_count;
    snprintf(l3.cs35l43_failed_control, sizeof(l3.cs35l43_failed_control), "%s", iso.failed_control);
    if (p.status == A2H_PROBE_BUSY_FOREIGN) {
        l3.busy_foreign = true;
    }

    if (out_probe) *out_probe = p;
    if (out_l3) *out_l3 = l3;
    return p.status;
}

/* =========================================================================
 * Recovery & Guardian Process (Shares controlC0 fd ONLY, NEVER pcm_fd!)
 * ========================================================================= */

int a2h_alsa_lease_recover_owned(a2h_alsa_lease_t *l) {
    if (!l || l->ctl_fd < 0) return -EINVAL;
    int fd = l->ctl_fd;
    int rc = 0;

    /* Strict reverse order: NEVER modify any control whose OWNER flag was lost! */
    if (l->source_locked && ctl_is_owned(fd, &l->id_haptics_source)) {
        if (!ctl_write_enum_verify(fd, &l->id_haptics_source, l->enum_source_off)) {
            rc = -EIO;
        } else {
            l->source_active = false;
        }
    }

    /* Restore ASP A2H Slot -> "0" only while Haptics Source == Off and OWNER held */
    unsigned cur_src = 0xFFFFu;
    bool src_is_off = ctl_read_enum_idx(fd, &l->id_haptics_source, &cur_src) &&
                      cur_src == l->enum_source_off;
    if (src_is_off && l->a2h_slot_locked && ctl_is_owned(fd, &l->id_asp_a2h_slot)) {
        if (!ctl_write_enum_verify(fd, &l->id_asp_a2h_slot, l->enum_a2h_slot_0)) {
            rc = -EIO;
        }
    }

    /* Restore carriers I2SOUT4_CH3/CH4 DL3 -> Off + readback + unlock */
    for (int i = 1; i >= 0; i--) {
        if (l->carrier_locked[i] && ctl_is_owned(fd, &l->id_carriers[i])) {
            if (!ctl_write_int_verify(fd, &l->id_carriers[i], 0)) rc = -EIO;
            if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_UNLOCK, &l->id_carriers[i]) != 0) rc = -EIO;
            l->carrier_locked[i] = false;
        }
    }

    /* Restore & unlock competing I2SOUT4_CH3/CH4 switches */
    if (l->competing_locked) {
        for (int i = (int)l->competing_count - 1; i >= 0; i--) {
            if (ctl_is_owned(fd, &l->id_competing[i])) {
                if (l->competing_baseline[i] != 0) {
                    (void)ctl_write_int_verify(fd, &l->id_competing[i], l->competing_baseline[i]);
                }
                (void)ioctl(fd, SNDRV_CTL_IOCTL_ELEM_UNLOCK, &l->id_competing[i]);
            }
        }
        l->competing_locked = false;
    }

    /* Unlock ASP PCM Slot -> ASP A2H Slot -> Haptics Source */
    if (l->pcm_slot_locked && ctl_is_owned(fd, &l->id_asp_pcm_slot)) {
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_UNLOCK, &l->id_asp_pcm_slot) != 0) rc = -EIO;
        l->pcm_slot_locked = false;
    }
    if (l->a2h_slot_locked && ctl_is_owned(fd, &l->id_asp_a2h_slot)) {
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_UNLOCK, &l->id_asp_a2h_slot) != 0) rc = -EIO;
        l->a2h_slot_locked = false;
    }
    if (l->source_locked && ctl_is_owned(fd, &l->id_haptics_source)) {
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_UNLOCK, &l->id_haptics_source) != 0) rc = -EIO;
        l->source_locked = false;
    }
    return rc;
}

static void run_guardian_child(a2h_alsa_lease_t *l, pid_t parent_pid,
                               uint64_t parent_start, int hb_read_fd, int ready_write_fd) {
    /* Sanitize stdio to /dev/null and close all inherited FDs except ctl_fd, hb_read_fd & ready_write_fd
     * (prevents holding a duplicate read-end of the A2FP audio pipe or reusing fd 0/1/2 on later opens!) */
    l->lock_fd = -1;
    l->vibe_fd = -1;
    int devnull = open("/dev/null", O_RDWR | O_CLOEXEC);
    if (devnull >= 0) {
        if (devnull != STDIN_FILENO)  (void)dup2(devnull, STDIN_FILENO);
        if (devnull != STDOUT_FILENO) (void)dup2(devnull, STDOUT_FILENO);
        if (devnull != STDERR_FILENO) (void)dup2(devnull, STDERR_FILENO);
        if (devnull > STDERR_FILENO)  close(devnull);
    } else {
        close(STDIN_FILENO);
        close(STDOUT_FILENO);
        close(STDERR_FILENO);
    }
    long max_fd = sysconf(_SC_OPEN_MAX);
    int fd_limit = (max_fd > 3 && max_fd < 1024) ? (int)max_fd : 1024;
    for (int fd = 3; fd < fd_limit; fd++) {
        if (fd != l->ctl_fd && fd != hb_read_fd && fd != ready_write_fd) {
            (void)close(fd);
        }
    }

    signal(SIGHUP, SIG_IGN);
    signal(SIGINT, SIG_IGN);
    signal(SIGTERM, SIG_IGN);
    signal(SIGPIPE, SIG_IGN);

    uint8_t rdy = 'R';
    if (write(ready_write_fd, &rdy, 1) != 1) _exit(30);
    close(ready_write_fd);

    bool clean_finish = false;
    uint64_t last_seen = a2h_mono_ms();
    struct pollfd pfd = { .fd = hb_read_fd, .events = POLLIN | POLLHUP };

    for (;;) {
        uint64_t now = a2h_mono_ms();
        uint64_t elapsed = (now >= last_seen) ? (now - last_seen) : 0;
        if (elapsed >= A2H_GUARDIAN_TIMEOUT_MS) break;
        int wait_ms = (int)(A2H_GUARDIAN_TIMEOUT_MS - elapsed);
        if (wait_ms > 200) wait_ms = 200;

        int pr = poll(&pfd, 1, wait_ms);
        if (pr < 0 && errno == EINTR) continue;
        if (pr < 0) break;
        if (pr > 0) {
            uint8_t b = 0;
            ssize_t n = read(hb_read_fd, &b, 1);
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) break; /* EOF / parent closed pipe */
            if (b == 'H') {
                last_seen = a2h_mono_ms();
                continue;
            }
            if (b == 'F') {
                clean_finish = true;
                break;
            }
            break;
        }
    }
    close(hb_read_fd);

    if (clean_finish) {
        close(l->ctl_fd);
        _exit(0);
    }

    /* Parent crashed or stalled! Wait up to 500ms for parent death so kernel auto-closes pcm_fd */
    for (int i = 0; i < 50 && a2h_proc_is_alive_with_start(parent_pid, parent_start); i++) {
        usleep(10000);
    }
    if (a2h_proc_is_alive_with_start(parent_pid, parent_start)) {
        kill(parent_pid, SIGKILL);
        for (int i = 0; i < 50 && a2h_proc_is_alive_with_start(parent_pid, parent_start); i++) {
            usleep(10000);
        }
    }

    /* Retry recovery up to 20 times */
    int rc = -EIO;
    for (int i = 0; i < 20; i++) {
        rc = a2h_alsa_lease_recover_owned(l);
        if (rc == 0) break;
        usleep(25000);
    }

    /* G2: Unconditionally restore Afe_ISR_Handle IRQ affinity on Guardian crash recovery */
    a2h_restore_afe_irq(l);
    /* G1: If PCM fallback was active before crash and ALSA recovered to Off, clear HAL latch */
    if (rc == 0 && l->active_mode == A2H_SINK_TDM_PCM_SLOT2) {
        (void)a2h_pcm_handoff_notify_stop();
    }

    if (rc == 0 && l->lock_path[0] != '\0') {
        unlink(l->lock_path);
    }
    close(l->ctl_fd);
    _exit(rc == 0 ? 0 : 31);
}

/* =========================================================================
 * Full Lease Acquisition (Subscribe-Before-Snapshot + Non-Adoption + Guardian)
 * ========================================================================= */

static bool discover_competing_switches(int fd, a2h_alsa_lease_t *l) {
    struct snd_ctl_elem_list list;
    memset(&list, 0, sizeof(list));
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &list) != 0 || list.count == 0 || list.count > 20000) {
        return false;
    }
    struct snd_ctl_elem_id *all = calloc(list.count, sizeof(*all));
    if (!all) return false;
    list.space = list.count;
    list.pids = all;
    bool ok = (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &list) == 0 && list.used == list.count);
    l->competing_count = 0;

    for (unsigned i = 0; ok && i < list.count; i++) {
        const char *name = (const char *)all[i].name;
        if (strncmp(name, "I2SOUT4_CH3 ", 12) != 0 && strncmp(name, "I2SOUT4_CH4 ", 12) != 0) {
            continue;
        }
        if (strcmp(name, A2H_CARRIER_NAMES[0]) == 0 || strcmp(name, A2H_CARRIER_NAMES[1]) == 0) {
            continue;
        }
        struct snd_ctl_elem_info info;
        memset(&info, 0, sizeof(info));
        info.id = all[i];
        long val = 0;
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) != 0 ||
            info.type != SNDRV_CTL_ELEM_TYPE_BOOLEAN || info.count != 1 ||
            (info.access & (SNDRV_CTL_ELEM_ACCESS_USER | SNDRV_CTL_ELEM_ACCESS_LOCK)) != 0 ||
            !ctl_read_int(fd, &info.id, &val)) {
            ok = false;
            break;
        }
        if (l->competing_count >= A2H_MAX_COMPETING_SWITCHES) {
            ok = false;
            break;
        }
        l->id_competing[l->competing_count] = info.id;
        l->competing_baseline[l->competing_count] = val;
        l->competing_count++;
    }
    free(all);
    return ok && l->competing_count > 0;
}

static bool write_lease_lock_file(a2h_alsa_lease_t *l) {
    if (l->lock_fd < 0) return false;
    a2h_lease_record_sign(&l->record);
    if (ftruncate(l->lock_fd, 0) != 0) return false;
    ssize_t w = pwrite(l->lock_fd, &l->record, sizeof(l->record), 0);
    if (w != (ssize_t)sizeof(l->record)) return false;
    return fsync(l->lock_fd) == 0;
}

int a2h_alsa_lease_acquire(a2h_alsa_lease_t *l,
                           const char *runtime_dir,
                           a2h_sink_kind_t mode,
                           const uint8_t owner_token[16],
                           uint64_t generation,
                           a2h_probe_status_t *out_probe_status,
                           char *err_buf,
                           size_t err_cap) {
    memset(l, 0, sizeof(*l));
    l->ctl_fd = -1;
    l->lock_fd = -1;
    l->hb_write_fd = -1;
    l->vibe_fd = -1;
    l->active_mode = mode;
    l->lra_f0_hz = a2h_read_lra_f0_hz();
    snprintf(l->runtime_dir, sizeof(l->runtime_dir), "%s", runtime_dir ? runtime_dir : "/data/local/tmp/a2h_v2");
    snprintf(l->lock_path, sizeof(l->lock_path), "%s/dsp_lease.lock", l->runtime_dir);

    if (!a2h_discover_dl3_pcm(l->pcm_path, sizeof(l->pcm_path), &l->pcm_card, &l->pcm_device)) {
        if (out_probe_status) *out_probe_status = A2H_PROBE_UNSUPPORTED;
        snprintf(err_buf, err_cap, "DL3 Playback_3 PCM device not found");
        return -ENODEV;
    }

    /* 1. Open controlC0 and IMMEDIATELY Subscribe-Before-Snapshot */
    l->ctl_fd = open("/dev/snd/controlC0", O_RDWR | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (l->ctl_fd < 0) {
        int e = errno;
        if (out_probe_status) *out_probe_status = (e == EACCES || e == EPERM) ? A2H_PROBE_PERM_DENIED : A2H_PROBE_IO_ERROR;
        snprintf(err_buf, err_cap, "open controlC0 failed: errno=%d", e);
        return -e;
    }
    int one = 1;
    if (ioctl(l->ctl_fd, SNDRV_CTL_IOCTL_SUBSCRIBE_EVENTS, &one) != 0) {
        int e = errno;
        close(l->ctl_fd); l->ctl_fd = -1;
        if (out_probe_status) *out_probe_status = A2H_PROBE_IO_ERROR;
        snprintf(err_buf, err_cap, "SUBSCRIBE_EVENTS failed: errno=%d", e);
        return -e;
    }

    /* 2. Inspect target controls & Non-Adoption preconditions */
    a2h_lease_probe_input_t in;
    memset(&in, 0, sizeof(in));

    struct snd_ctl_elem_info info_src, info_a2h, info_pcm, info_c0, info_c1;
    if (!ctl_find_by_name(l->ctl_fd, "Haptics Source", &info_src) ||
        !ctl_find_by_name(l->ctl_fd, "ASP A2H Slot", &info_a2h) ||
        !ctl_find_by_name(l->ctl_fd, "ASP PCM Slot", &info_pcm) ||
        !ctl_find_by_name(l->ctl_fd, A2H_CARRIER_NAMES[0], &info_c0) ||
        !ctl_find_by_name(l->ctl_fd, A2H_CARRIER_NAMES[1], &info_c1)) {
        close(l->ctl_fd); l->ctl_fd = -1;
        if (out_probe_status) *out_probe_status = A2H_PROBE_UNSUPPORTED;
        snprintf(err_buf, err_cap, "Required CS40L26A/I2SOUT4 controls missing");
        return -ENODEV;
    }

    l->id_haptics_source = info_src.id;
    l->id_asp_a2h_slot   = info_a2h.id;
    l->id_asp_pcm_slot   = info_pcm.id;
    l->id_carriers[0]    = info_c0.id;
    l->id_carriers[1]    = info_c1.id;

    if (!ctl_find_enum_item(l->ctl_fd, &info_src.id, "Off", &l->enum_source_off) ||
        !ctl_find_enum_item(l->ctl_fd, &info_src.id, "PCM", &l->enum_source_pcm) ||
        !ctl_find_enum_item(l->ctl_fd, &info_src.id, "A2H", &l->enum_source_a2h) ||
        !ctl_find_enum_item(l->ctl_fd, &info_a2h.id, "0", &l->enum_a2h_slot_0) ||
        !ctl_find_enum_item(l->ctl_fd, &info_a2h.id, "2", &l->enum_a2h_slot_2) ||
        !ctl_find_enum_item(l->ctl_fd, &info_pcm.id, "2", &l->enum_pcm_slot_2)) {
        close(l->ctl_fd); l->ctl_fd = -1;
        if (out_probe_status) *out_probe_status = A2H_PROBE_UNSUPPORTED;
        snprintf(err_buf, err_cap, "Required CS40L26A enum labels missing");
        return -ENODEV;
    }

    in.any_foreign_elem_lock = ctl_is_foreign_locked(&info_src) ||
                               ctl_is_foreign_locked(&info_a2h) ||
                               ctl_is_foreign_locked(&info_pcm) ||
                               ctl_is_foreign_locked(&info_c0) ||
                               ctl_is_foreign_locked(&info_c1);

    unsigned cur_src = 0, cur_a2h = 0;
    ctl_read_enum_idx(l->ctl_fd, &l->id_haptics_source, &cur_src);
    ctl_read_enum_idx(l->ctl_fd, &l->id_asp_a2h_slot, &cur_a2h);
    in.haptics_source = (cur_src == l->enum_source_off) ? 0u : 1u;
    in.asp_a2h_slot   = (cur_a2h == l->enum_a2h_slot_0) ? 0u : 1u;

    long c0_val = 0, c1_val = 0;
    ctl_read_int(l->ctl_fd, &l->id_carriers[0], &c0_val);
    ctl_read_int(l->ctl_fd, &l->id_carriers[1], &c1_val);
    in.ch3_dl3_on = (c0_val != 0) ? 1u : 0u;
    in.ch4_dl3_on = (c1_val != 0) ? 1u : 0u;

    ctl_check_static_bus_invariants(l->ctl_fd, &in.dsp_bypass, &in.bus_4ch_master_dspa_ok);
    l->dsp_bypass = in.dsp_bypass;

    if (!ctl_snapshot_cs35l43(l->ctl_fd, &in.cs35l43, l->id_cs35l43)) {
        close(l->ctl_fd); l->ctl_fd = -1;
        if (out_probe_status) *out_probe_status = A2H_PROBE_ISOLATION_FAIL;
        snprintf(err_buf, err_cap, "CS35L43 isolation snapshot failed");
        return -EIO;
    }
    l->cs35l43_known = true;

    inspect_existing_lease_file(l->runtime_dir, owner_token, &in, NULL);

    bool can_clean_stale = false;
    a2h_probe_status_t st = a2h_lease_evaluate_non_adoption(
        &in, &l->last_iso, &can_clean_stale, err_buf, err_cap);
    if (out_probe_status) *out_probe_status = st;
    if (st != A2H_PROBE_OK) {
        close(l->ctl_fd); l->ctl_fd = -1;
        return (st == A2H_PROBE_BUSY_FOREIGN) ? -EBUSY : -EPERM;
    }

    if (can_clean_stale) {
        (void)unlink(l->lock_path);
    }

    /* 3. Create & flock dsp_lease.lock (root 0600, O_NOFOLLOW) */
    l->lock_fd = open(l->lock_path, O_RDWR | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (l->lock_fd < 0) {
        int e = errno;
        close(l->ctl_fd); l->ctl_fd = -1;
        snprintf(err_buf, err_cap, "open dsp_lease.lock failed: errno=%d", e);
        return -e;
    }
    if (flock(l->lock_fd, LOCK_EX | LOCK_NB) != 0) {
        int e = errno;
        close(l->lock_fd); l->lock_fd = -1;
        close(l->ctl_fd); l->ctl_fd = -1;
        if (out_probe_status) *out_probe_status = A2H_PROBE_BUSY_FOREIGN;
        snprintf(err_buf, err_cap, "BUSY_UNKNOWN_OWNER:dsp_lease_flock");
        return -e;
    }

    /* Prepare A2DL record */
    memset(&l->record, 0, sizeof(l->record));
    if (owner_token) {
        memcpy(l->record.owner_token, owner_token, 16);
    } else {
        (void)getrandom(l->record.owner_token, 16, 0);
    }
    l->record.generation = generation;
    (void)a2h_read_boot_id(l->record.boot_id);
    l->record.pid = (int32_t)getpid();
    uint64_t self_start = 0;
    (void)a2h_read_proc_starttime(getpid(), &self_start);
    l->record.starttime = self_start;
    l->record.acquired_mono_ns = a2h_mono_ns();
    l->record.baseline_source = l->enum_source_off;
    l->record.baseline_slot = l->enum_a2h_slot_0;
    l->record.baseline_ch3_dl3 = 0;
    l->record.baseline_ch4_dl3 = 0;

    struct snd_ctl_elem_info info_dvl, info_svc;
    if (ctl_find_by_name(l->ctl_fd, "DVL Algo Enable", &info_dvl)) {
        long v = 0; if (ctl_read_int(l->ctl_fd, &info_dvl.id, &v)) l->record.baseline_dvl = (uint32_t)v;
    }
    if (ctl_find_by_name(l->ctl_fd, "SVC Algo Enable", &info_svc)) {
        long v = 0; if (ctl_read_int(l->ctl_fd, &info_svc.id, &v)) l->record.baseline_svc = (uint32_t)v;
    }

    /* 4. Lock controls in strict CONTRACT_V3_FULL §5.3 order BEFORE writing any mutation */
    if (ioctl(l->ctl_fd, SNDRV_CTL_IOCTL_ELEM_LOCK, &l->id_haptics_source) != 0) {
        snprintf(err_buf, err_cap, "BUSY_UNKNOWN_OWNER:lock_haptics_source");
        goto fail_locked;
    }
    l->source_locked = true;
    l->record.active_mask |= A2H_LEASE_ACTIVE_SOURCE_LOCKED;

    /* Re-verify Haptics Source == Off after acquiring lock */
    if (!ctl_read_enum_idx(l->ctl_fd, &l->id_haptics_source, &cur_src) || cur_src != l->enum_source_off) {
        snprintf(err_buf, err_cap, "BUSY_UNKNOWN_OWNER:source_changed_before_lock");
        goto fail_locked;
    }

    if (ioctl(l->ctl_fd, SNDRV_CTL_IOCTL_ELEM_LOCK, &l->id_asp_a2h_slot) != 0 ||
        ioctl(l->ctl_fd, SNDRV_CTL_IOCTL_ELEM_LOCK, &l->id_asp_pcm_slot) != 0) {
        snprintf(err_buf, err_cap, "BUSY_UNKNOWN_OWNER:lock_asp_slots");
        goto fail_locked;
    }
    l->a2h_slot_locked = true;
    l->pcm_slot_locked = true;
    l->record.active_mask |= A2H_LEASE_ACTIVE_SLOTS_LOCKED;

    /* Verify ASP PCM Slot == "2" (read-only) */
    unsigned cur_pcm_slot = 0xFFFFu;
    if (!ctl_read_enum_idx(l->ctl_fd, &l->id_asp_pcm_slot, &cur_pcm_slot) ||
        cur_pcm_slot != l->enum_pcm_slot_2) {
        snprintf(err_buf, err_cap, "ASP PCM Slot != 2 (unexpected hardware state)");
        goto fail_locked;
    }

    /* Discover & lock competing I2SOUT4_CH3/CH4 switches */
    if (discover_competing_switches(l->ctl_fd, l)) {
        for (uint32_t i = 0; i < l->competing_count; i++) {
            if (ioctl(l->ctl_fd, SNDRV_CTL_IOCTL_ELEM_LOCK, &l->id_competing[i]) != 0) {
                l->competing_count = i;
                l->competing_locked = (i > 0);
                snprintf(err_buf, err_cap, "BUSY_UNKNOWN_OWNER:lock_competing_switch");
                goto fail_locked;
            }
            if (l->competing_baseline[i] != 0) {
                (void)ctl_write_int_verify(l->ctl_fd, &l->id_competing[i], 0);
            }
        }
        l->competing_locked = true;
    }

    /* Lock carriers I2SOUT4_CH3 DL3_CH1 & I2SOUT4_CH4 DL3_CH2 */
    for (int i = 0; i < 2; i++) {
        if (ioctl(l->ctl_fd, SNDRV_CTL_IOCTL_ELEM_LOCK, &l->id_carriers[i]) != 0) {
            snprintf(err_buf, err_cap, "BUSY_UNKNOWN_OWNER:lock_carrier_%d", i);
            goto fail_locked;
        }
        l->carrier_locked[i] = true;
    }

    /* 5. Fork Guardian BEFORE mutating ALSA routing/slot controls! */
    int hb_pipe[2] = {-1, -1};
    int rdy_pipe[2] = {-1, -1};
    if (pipe2(hb_pipe, O_CLOEXEC) != 0 || pipe2(rdy_pipe, O_CLOEXEC) != 0) {
        if (hb_pipe[0] >= 0) { close(hb_pipe[0]); close(hb_pipe[1]); }
        if (rdy_pipe[0] >= 0) { close(rdy_pipe[0]); close(rdy_pipe[1]); }
        snprintf(err_buf, err_cap, "guardian pipe2 failed");
        goto fail_locked;
    }

    /* G2: Steer Afe_ISR_Handle IRQ to CPU4 BEFORE forking Guardian so Guardian inherits restore info! */
    a2h_steer_afe_irq(l);

    /* Persist initial A2DL lock record before fork */
    (void)write_lease_lock_file(l);

    pid_t parent_pid = getpid();
    uint64_t parent_start = l->record.starttime;
    pid_t gpid = fork();
    if (gpid < 0) {
        close(hb_pipe[0]); close(hb_pipe[1]);
        close(rdy_pipe[0]); close(rdy_pipe[1]);
        snprintf(err_buf, err_cap, "guardian fork failed");
        goto fail_locked;
    }
    if (gpid == 0) {
        close(hb_pipe[1]);
        close(rdy_pipe[0]);
        run_guardian_child(l, parent_pid, parent_start, hb_pipe[0], rdy_pipe[1]);
        _exit(0);
    }

    close(hb_pipe[0]);
    close(rdy_pipe[1]);
    l->hb_write_fd = hb_pipe[1];
    l->guardian_pid = gpid;

    /* Wait up to 2s for guardian ready byte 'R' */
    struct pollfd rpfd = { .fd = rdy_pipe[0], .events = POLLIN };
    uint8_t rbyte = 0;
    bool rdy_ok = (poll(&rpfd, 1, 2000) == 1 && read(rdy_pipe[0], &rbyte, 1) == 1 && rbyte == 'R');
    close(rdy_pipe[0]);
    if (!rdy_ok) {
        snprintf(err_buf, err_cap, "guardian failed to signal ready");
        goto fail_locked;
    }

    (void)a2h_read_proc_starttime(gpid, &l->guardian_start);
    l->record.guardian_pid = (int32_t)gpid;
    l->record.guardian_start = l->guardian_start;
    l->last_hb_ms = a2h_mono_ms();

    /* 6. Mutate routing controls (ASP A2H Slot = 2 if A2H mode; I2SOUT4_CH3/CH4 DL3 = On) */
    if (mode == A2H_SINK_TDM_A2H_SLOT23) {
        if (!ctl_write_enum_verify(l->ctl_fd, &l->id_asp_a2h_slot, l->enum_a2h_slot_2)) {
            snprintf(err_buf, err_cap, "Failed to set ASP A2H Slot = 2");
            goto fail_locked;
        }
    }
    if (!ctl_write_int_verify(l->ctl_fd, &l->id_carriers[0], 1) ||
        !ctl_write_int_verify(l->ctl_fd, &l->id_carriers[1], 1)) {
        snprintf(err_buf, err_cap, "Failed to enable I2SOUT4_CH3/CH4 DL3 carriers");
        goto fail_locked;
    }
    l->record.active_mask |= A2H_LEASE_ACTIVE_CARRIERS_ON;
    (void)write_lease_lock_file(l);

    l->vibe_fd = a2h_open_vibe_state_fd();
    l->lease_held = true;
    return 0;

fail_locked:
    if (out_probe_status && *out_probe_status == A2H_PROBE_OK) {
        *out_probe_status = A2H_PROBE_BUSY_FOREIGN;
    }
    (void)a2h_alsa_lease_release(l);
    return -EBUSY;
}

int a2h_alsa_lease_activate_source(a2h_alsa_lease_t *l, bool enable) {
    if (!l || !l->lease_held || l->ctl_fd < 0) return -EINVAL;

    if (enable) {
        /* Re-verify 12 CS35L43 isolation checks immediately before activating source! */
        if (a2h_alsa_lease_check_events(l) != 0 || !l->last_iso.ok) {
            return -EACCES;
        }
        unsigned target = (l->active_mode == A2H_SINK_TDM_PCM_SLOT2)
                              ? l->enum_source_pcm
                              : l->enum_source_a2h;
        if (!ctl_is_owned(l->ctl_fd, &l->id_haptics_source)) return -EPERM;
        if (!ctl_write_enum_verify(l->ctl_fd, &l->id_haptics_source, target)) return -EIO;
        l->source_active = true;
        if (l->active_mode == A2H_SINK_TDM_PCM_SLOT2) {
            l->pcm_fallback_ever_activated = true;
        }
        l->record.active_mask |= (l->active_mode == A2H_SINK_TDM_PCM_SLOT2)
                                     ? A2H_LEASE_ACTIVE_SOURCE_PCM
                                     : A2H_LEASE_ACTIVE_SOURCE_A2H;
        (void)write_lease_lock_file(l);
        return 0;
    } else {
        if (!ctl_is_owned(l->ctl_fd, &l->id_haptics_source)) return -EPERM;
        if (!ctl_write_enum_verify(l->ctl_fd, &l->id_haptics_source, l->enum_source_off)) return -EIO;
        l->source_active = false;
        l->record.active_mask &= ~(A2H_LEASE_ACTIVE_SOURCE_A2H | A2H_LEASE_ACTIVE_SOURCE_PCM);
        (void)write_lease_lock_file(l);
        return 0;
    }
}

int a2h_alsa_lease_check_events(a2h_alsa_lease_t *l) {
    if (!l || l->ctl_fd < 0 || !l->cs35l43_known) return -EINVAL;
    bool need_resnap = false;
    bool need_owner_check = false;

    for (unsigned n = 0; n < 128u; n++) {
        struct snd_ctl_event ev;
        memset(&ev, 0, sizeof(ev));
        ssize_t r = read(l->ctl_fd, &ev, sizeof(ev));
        if (r < 0 && errno == EINTR) continue;
        if (r < 0 && errno == EAGAIN) {
            if (!need_resnap && !need_owner_check) return l->last_iso.ok ? 0 : -EACCES;
            break;
        }
        if (r != (ssize_t)sizeof(ev) || ev.type != SNDRV_CTL_EVENT_ELEM) {
            return -EIO;
        }
        unsigned ev_numid = ev.data.elem.id.numid;
        for (unsigned k = 0; k < A2H_CS35L43_CHECK_COUNT; k++) {
            if (ev_numid == l->id_cs35l43[k].numid) {
                need_resnap = true;
                break;
            }
        }
        if (ev_numid == l->id_haptics_source.numid ||
            ev_numid == l->id_asp_a2h_slot.numid ||
            ev_numid == l->id_asp_pcm_slot.numid ||
            ev_numid == l->id_carriers[0].numid ||
            ev_numid == l->id_carriers[1].numid) {
            need_owner_check = true;
        }
        if (n == 127u) {
            need_resnap = true;
            need_owner_check = true;
            l->event_resnapshots++;
        }
    }

    if (need_resnap) {
        a2h_cs35l43_snapshot_t snap;
        if (!ctl_snapshot_cs35l43(l->ctl_fd, &snap, l->id_cs35l43)) {
            l->last_iso.ok = false;
            return -EIO;
        }
        if (!a2h_verify_cs35l43_isolation(&snap, &l->last_iso)) {
            return -EACCES;
        }
    }

    /* Also verify we still hold OWNER on Haptics Source & slots */
    if (!ctl_is_owned(l->ctl_fd, &l->id_haptics_source) ||
        !ctl_is_owned(l->ctl_fd, &l->id_asp_a2h_slot) ||
        !ctl_is_owned(l->ctl_fd, &l->id_carriers[0]) ||
        !ctl_is_owned(l->ctl_fd, &l->id_carriers[1])) {
        return -EPERM;
    }

    return 0;
}

int a2h_alsa_lease_heartbeat(a2h_alsa_lease_t *l) {
    if (!l || l->hb_write_fd < 0) return 0;
    uint64_t now = a2h_mono_ms();
    if (l->last_hb_ms != 0 && now >= l->last_hb_ms &&
        (now - l->last_hb_ms) < A2H_HEARTBEAT_INTERVAL_MS) {
        return 0;
    }
    uint8_t h = 'H';
    ssize_t w = write(l->hb_write_fd, &h, 1);
    if (w != 1) return -EPIPE;
    l->last_hb_ms = now;
    return 0;
}

int a2h_alsa_lease_release(a2h_alsa_lease_t *l) {
    if (!l) return 0;
    int rc = 0;

    if (l->ctl_fd >= 0) {
        rc = a2h_alsa_lease_recover_owned(l);
    }

    /* G2: Restore Afe_ISR_Handle IRQ affinity before terminating guardian */
    a2h_restore_afe_irq(l);

    /* G1: If fallback_asp_pcm ever activated Haptics Source=PCM and ALSA readback is Off, notify HAL STOP */
    if (rc == 0 && l->pcm_fallback_ever_activated) {
        (void)a2h_pcm_handoff_notify_stop();
        l->pcm_fallback_ever_activated = false;
    }

    /* Signal clean finish 'F' to guardian and reap it */
    if (l->hb_write_fd >= 0) {
        uint8_t fin = 'F';
        (void)write(l->hb_write_fd, &fin, 1);
        close(l->hb_write_fd);
        l->hb_write_fd = -1;
    }
    if (l->guardian_pid > 0) {
        int status = 0;
        bool reaped = false;
        for (int i = 0; i < 40; i++) {
            pid_t w = waitpid(l->guardian_pid, &status, WNOHANG);
            if (w == l->guardian_pid || (w < 0 && errno == ECHILD)) {
                reaped = true;
                break;
            }
            usleep(10000);
        }
        if (!reaped) {
            kill(l->guardian_pid, SIGKILL);
            (void)waitpid(l->guardian_pid, &status, 0);
        }
        l->guardian_pid = 0;
    }

    if (l->vibe_fd >= 0) {
        close(l->vibe_fd);
        l->vibe_fd = -1;
    }
    if (l->ctl_fd >= 0) {
        close(l->ctl_fd);
        l->ctl_fd = -1;
    }
    if (l->lock_fd >= 0) {
        if (rc == 0 && l->lock_path[0] != '\0') {
            (void)unlink(l->lock_path);
        }
        flock(l->lock_fd, LOCK_UN);
        close(l->lock_fd);
        l->lock_fd = -1;
    }

    l->lease_held = false;
    l->source_active = false;
    return rc;
}

void a2h_alsa_lease_fill_l3(a2h_alsa_lease_t *l, a2h_dsp_l3_telemetry_t *out) {
    memset(out, 0, sizeof(*out));
    out->dsp_pid = (int32_t)getpid();
    out->cs35l43_checks_total = A2H_CS35L43_CHECK_COUNT;
    if (!l || !l->lease_held || l->ctl_fd < 0) {
        snprintf(out->lease_owner, sizeof(out->lease_owner), "none");
        snprintf(out->haptics_source, sizeof(out->haptics_source), "Off");
        snprintf(out->asp_a2h_slot, sizeof(out->asp_a2h_slot), "0");
        snprintf(out->asp_pcm_slot, sizeof(out->asp_pcm_slot), "2");
        return;
    }

    out->lease_held = true;
    out->busy_foreign = false;
    out->guardian_pid = (int32_t)l->guardian_pid;
    out->lease_generation = l->record.generation;
    snprintf(out->lease_owner, sizeof(out->lease_owner), "self");

    ctl_read_enum_str(l->ctl_fd, &l->id_haptics_source, NULL, out->haptics_source, sizeof(out->haptics_source));
    ctl_read_enum_str(l->ctl_fd, &l->id_asp_a2h_slot, NULL, out->asp_a2h_slot, sizeof(out->asp_a2h_slot));
    ctl_read_enum_str(l->ctl_fd, &l->id_asp_pcm_slot, NULL, out->asp_pcm_slot, sizeof(out->asp_pcm_slot));

    long c0 = 0, c1 = 0;
    ctl_read_int(l->ctl_fd, &l->id_carriers[0], &c0);
    ctl_read_int(l->ctl_fd, &l->id_carriers[1], &c1);
    out->dl3_ch3_on = (c0 != 0);
    out->dl3_ch4_on = (c1 != 0);

    out->cs35l43_isolation_ok = l->last_iso.ok;
    out->cs35l43_checks_passed = l->last_iso.passed_count;
    out->cs35l43_checks_total = l->last_iso.total_count;
    snprintf(out->cs35l43_failed_control, sizeof(out->cs35l43_failed_control),
             "%s", l->last_iso.failed_control);
}

#endif /* !A2H_FREESTANDING */
