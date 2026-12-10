/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/hal_ctx.h"
#include "a2h/lra_f0.h"
#include "a2h/sink.h"
#include "a2h/util.h"

#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#ifdef __linux__
#include <sound/asound.h>
#endif
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

static bool g_f0_cached = false;
static double g_f0_hz = A2H_LRA_F0_DEFAULT_HZ;

double a2h_read_lra_f0_hz(void) {
    if (g_f0_cached) return g_f0_hz;
#ifdef __linux__
    g_f0_hz = a2h_read_lra_f0_hz_uncached();
#else
    g_f0_hz = A2H_LRA_F0_DEFAULT_HZ;
#endif
    g_f0_cached = true;
    return g_f0_hz;
}

#ifdef __linux__

#define A2H_ALSA_MAX_CARDS      4
#define A2H_ALSA_MAX_ENUM_ITEMS 16u
#define A2H_ALSA_MAX_ENUM_SCAN  64u

typedef enum {
    CTL_HAPTICS_SOURCE = 0,
    CTL_ASP_A2H_SLOT   = 1,
    CTL_ASP_PCM_SLOT   = 2,
    CTL_A2H_LEVEL      = 3,
    CTL_A2H_DELAY      = 4,
    CTL_DSP_BYPASS     = 5,
    CTL_DVL_ALGO       = 6,
    CTL_SVC_ALGO       = 7,
    CTL_DL3_CH3        = 8,
    CTL_DL3_CH4        = 9,
    CTL_COUNT          = 10
} alsa_ctl_idx_t;

static const char *const k_ctl_names[CTL_COUNT] = {
    "Haptics Source",
    "ASP A2H Slot",
    "ASP PCM Slot",
    "A2H Level",
    "A2H Delay",
    "DSP Bypass",
    "DVL Algo Enable",
    "SVC Algo Enable",
    "I2SOUT4_CH3 DL3_CH1",
    "I2SOUT4_CH4 DL3_CH2"
};

/* 12 mandatory CS35L43 SmartPA isolation controls (CONTRACT_V3_FULL §5.3, read-only O_RDONLY check) */
#define A2H_CS35_ENUM_COUNT (A2H_CS35L43_CHECK_COUNT - 2u)

static const char *const k_cs35_names[A2H_CS35L43_CHECK_COUNT] = {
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

typedef struct {
    bool                   present;
    struct snd_ctl_elem_id id;
    int                    type;
} alsa_cached_ctl_t;

typedef struct {
    bool              resolved;
    int               fd_plus1;
    int32_t           card_idx;
    alsa_cached_ctl_t ctls[CTL_COUNT];
    bool              haptics_has_a2h;
    int32_t           haptics_a2h_idx;
    uint32_t          haptics_enum_count;
    char              haptics_enum_names[A2H_ALSA_MAX_ENUM_ITEMS][64];
    uint32_t          a2h_slot_enum_count;
    char              a2h_slot_enum_names[A2H_ALSA_MAX_ENUM_ITEMS][32];
    uint32_t          pcm_slot_enum_count;
    char              pcm_slot_enum_names[A2H_ALSA_MAX_ENUM_ITEMS][32];
    bool              cs35_all_present;
    alsa_cached_ctl_t cs35_ctls[A2H_CS35L43_CHECK_COUNT];
    uint32_t          cs35_enum_count[A2H_CS35_ENUM_COUNT];
    char              cs35_enum_names[A2H_CS35_ENUM_COUNT][A2H_ALSA_MAX_ENUM_ITEMS][24];
} alsa_cache_t;

static alsa_cache_t g_alsa_cache;

static bool query_ctl_info_by_name(int fd, const char *name, struct snd_ctl_elem_info *info) {
    a2h_memset(info, 0, sizeof(*info));
    info->id.iface = SNDRV_CTL_ELEM_IFACE_MIXER;
    a2h_strlcpy((char *)info->id.name, name, sizeof(info->id.name));
    return ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, info) == 0;
}

static bool read_enum_item_name(int fd, const struct snd_ctl_elem_id *id,
                                unsigned int item_idx, char *out, size_t cap) {
    struct snd_ctl_elem_info q;
    a2h_memset(&q, 0, sizeof(q));
    q.id = *id;
    q.value.enumerated.item = item_idx;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &q) != 0) return false;
    a2h_strlcpy(out, q.value.enumerated.name, cap);
    return true;
}

static bool read_ctl_value_fast(int fd, const alsa_cached_ctl_t *ctl,
                                struct snd_ctl_elem_value *val) {
    a2h_memset(val, 0, sizeof(*val));
    val->id = ctl->id;
    return ioctl(fd, SNDRV_CTL_IOCTL_ELEM_READ, val) == 0;
}

static void cache_reset(void) {
    if (g_alsa_cache.fd_plus1 > 0) {
        close(g_alsa_cache.fd_plus1 - 1);
    }
    a2h_memset(&g_alsa_cache, 0, sizeof(g_alsa_cache));
    g_f0_cached = false;
}

static bool resolve_card_into_cache(int card_idx) {
    char dev_path[64];
    snprintf(dev_path, sizeof(dev_path), "/dev/snd/controlC%d", card_idx);
    int fd = open(dev_path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;

    struct snd_ctl_elem_info info;
    if (!query_ctl_info_by_name(fd, k_ctl_names[CTL_HAPTICS_SOURCE], &info)) {
        close(fd);
        return false;
    }

    cache_reset();
    g_alsa_cache.fd_plus1        = fd + 1;
    g_alsa_cache.card_idx        = card_idx;
    g_alsa_cache.haptics_a2h_idx = -1;
    g_alsa_cache.ctls[CTL_HAPTICS_SOURCE].present = true;
    g_alsa_cache.ctls[CTL_HAPTICS_SOURCE].id      = info.id;
    g_alsa_cache.ctls[CTL_HAPTICS_SOURCE].type    = (int)info.type;

    if ((int)info.type == SNDRV_CTL_ELEM_TYPE_ENUMERATED) {
        unsigned int items = info.value.enumerated.items;
        if (items > A2H_ALSA_MAX_ENUM_SCAN) items = A2H_ALSA_MAX_ENUM_SCAN;
        for (unsigned int i = 0; i < items; i++) {
            char ename[64] = {0};
            if (read_enum_item_name(fd, &info.id, i, ename, sizeof(ename))) {
                if (i < A2H_ALSA_MAX_ENUM_ITEMS) {
                    a2h_strlcpy(g_alsa_cache.haptics_enum_names[i], ename,
                                sizeof(g_alsa_cache.haptics_enum_names[i]));
                    g_alsa_cache.haptics_enum_count = i + 1u;
                }
                if (a2h_strcmp(ename, "A2H") == 0) {
                    g_alsa_cache.haptics_has_a2h = true;
                    g_alsa_cache.haptics_a2h_idx = (int32_t)i;
                }
            }
        }
    }

    for (int idx = CTL_ASP_A2H_SLOT; idx < CTL_COUNT; idx++) {
        if (query_ctl_info_by_name(fd, k_ctl_names[idx], &info)) {
            g_alsa_cache.ctls[idx].present = true;
            g_alsa_cache.ctls[idx].id      = info.id;
            g_alsa_cache.ctls[idx].type    = (int)info.type;

            if (idx == CTL_ASP_A2H_SLOT && (int)info.type == SNDRV_CTL_ELEM_TYPE_ENUMERATED) {
                unsigned int items = info.value.enumerated.items;
                if (items > A2H_ALSA_MAX_ENUM_ITEMS) items = A2H_ALSA_MAX_ENUM_ITEMS;
                for (unsigned int i = 0; i < items; i++) {
                    if (read_enum_item_name(fd, &info.id, i,
                                            g_alsa_cache.a2h_slot_enum_names[i],
                                            sizeof(g_alsa_cache.a2h_slot_enum_names[i]))) {
                        g_alsa_cache.a2h_slot_enum_count = i + 1u;
                    }
                }
            } else if (idx == CTL_ASP_PCM_SLOT && (int)info.type == SNDRV_CTL_ELEM_TYPE_ENUMERATED) {
                unsigned int items = info.value.enumerated.items;
                if (items > A2H_ALSA_MAX_ENUM_ITEMS) items = A2H_ALSA_MAX_ENUM_ITEMS;
                for (unsigned int i = 0; i < items; i++) {
                    if (read_enum_item_name(fd, &info.id, i,
                                            g_alsa_cache.pcm_slot_enum_names[i],
                                            sizeof(g_alsa_cache.pcm_slot_enum_names[i]))) {
                        g_alsa_cache.pcm_slot_enum_count = i + 1u;
                    }
                }
            }
        }
    }

    /* Resolve and cache 12 CS35L43 isolation controls strictly read-only (zero ELEM_LOCK, zero writes!) */
    bool all_cs35 = true;
    for (uint32_t ci = 0; ci < A2H_CS35L43_CHECK_COUNT; ci++) {
        if (!query_ctl_info_by_name(fd, k_cs35_names[ci], &info) || info.count != 1) {
            all_cs35 = false;
            continue;
        }
        g_alsa_cache.cs35_ctls[ci].present = true;
        g_alsa_cache.cs35_ctls[ci].id      = info.id;
        g_alsa_cache.cs35_ctls[ci].type    = (int)info.type;
        if (ci < 2u) {
            if ((int)info.type != SNDRV_CTL_ELEM_TYPE_INTEGER) all_cs35 = false;
        } else {
            if ((int)info.type != SNDRV_CTL_ELEM_TYPE_ENUMERATED) {
                all_cs35 = false;
                continue;
            }
            uint32_t ei = ci - 2u;
            unsigned int items = info.value.enumerated.items;
            if (items > A2H_ALSA_MAX_ENUM_ITEMS) items = A2H_ALSA_MAX_ENUM_ITEMS;
            for (unsigned int i = 0; i < items; i++) {
                if (read_enum_item_name(fd, &info.id, i,
                                        g_alsa_cache.cs35_enum_names[ei][i],
                                        sizeof(g_alsa_cache.cs35_enum_names[ei][i]))) {
                    g_alsa_cache.cs35_enum_count[ei] = i + 1u;
                }
            }
        }
    }
    g_alsa_cache.cs35_all_present = all_cs35;

    g_alsa_cache.resolved = true;
    return true;
}

static bool resolve_any_card(void) {
    for (int card = 0; card < A2H_ALSA_MAX_CARDS; card++) {
        if (resolve_card_into_cache(card)) return true;
    }
    return false;
}

static void read_slot_str(int fd, const alsa_cached_ctl_t *ctl,
                          const char (*enum_names)[32], uint32_t enum_count,
                          char *out, size_t cap) {
    struct snd_ctl_elem_value val;
    if (!ctl->present || !read_ctl_value_fast(fd, ctl, &val)) return;
    if (ctl->type == SNDRV_CTL_ELEM_TYPE_ENUMERATED) {
        unsigned int cur = val.value.enumerated.item[0];
        if (cur < enum_count && enum_names[cur][0] != '\0') {
            a2h_strlcpy(out, enum_names[cur], cap);
        } else if (!read_enum_item_name(fd, &ctl->id, cur, out, cap)) {
            snprintf(out, cap, "%u", cur);
        }
    } else {
        snprintf(out, cap, "%ld", val.value.integer.value[0]);
    }
}

static bool read_from_cache(a2h_alsa_telemetry_t *out) {
    if (!g_alsa_cache.resolved || g_alsa_cache.fd_plus1 <= 0) return false;

    int fd = g_alsa_cache.fd_plus1 - 1;
    struct snd_ctl_elem_value val;

    const alsa_cached_ctl_t *c_hap = &g_alsa_cache.ctls[CTL_HAPTICS_SOURCE];
    if (!read_ctl_value_fast(fd, c_hap, &val)) {
        return false;
    }

    out->available              = true;
    out->card_index             = g_alsa_cache.card_idx;
    out->haptics_source_has_a2h = g_alsa_cache.haptics_has_a2h;
    out->lra_f0_hz              = a2h_read_lra_f0_hz();

    if (c_hap->type == SNDRV_CTL_ELEM_TYPE_ENUMERATED) {
        unsigned int cur = val.value.enumerated.item[0];
        if (cur < g_alsa_cache.haptics_enum_count &&
            g_alsa_cache.haptics_enum_names[cur][0] != '\0') {
            a2h_strlcpy(out->haptics_source, g_alsa_cache.haptics_enum_names[cur],
                        sizeof(out->haptics_source));
        } else if (!read_enum_item_name(fd, &c_hap->id, cur,
                                        out->haptics_source, sizeof(out->haptics_source))) {
            snprintf(out->haptics_source, sizeof(out->haptics_source), "%u", cur);
        }
    } else {
        snprintf(out->haptics_source, sizeof(out->haptics_source), "%ld", val.value.integer.value[0]);
    }

    read_slot_str(fd, &g_alsa_cache.ctls[CTL_ASP_A2H_SLOT],
                  g_alsa_cache.a2h_slot_enum_names, g_alsa_cache.a2h_slot_enum_count,
                  out->asp_a2h_slot, sizeof(out->asp_a2h_slot));
    read_slot_str(fd, &g_alsa_cache.ctls[CTL_ASP_PCM_SLOT],
                  g_alsa_cache.pcm_slot_enum_names, g_alsa_cache.pcm_slot_enum_count,
                  out->asp_pcm_slot, sizeof(out->asp_pcm_slot));

    const alsa_cached_ctl_t *c_lvl = &g_alsa_cache.ctls[CTL_A2H_LEVEL];
    if (c_lvl->present && read_ctl_value_fast(fd, c_lvl, &val)) {
        out->a2h_level = (int32_t)val.value.integer.value[0];
    }

    const alsa_cached_ctl_t *c_dly = &g_alsa_cache.ctls[CTL_A2H_DELAY];
    if (c_dly->present && read_ctl_value_fast(fd, c_dly, &val)) {
        out->a2h_delay = (int32_t)val.value.integer.value[0];
    }

    const alsa_cached_ctl_t *c_byp = &g_alsa_cache.ctls[CTL_DSP_BYPASS];
    if (c_byp->present && read_ctl_value_fast(fd, c_byp, &val)) {
        out->dsp_bypass = (val.value.integer.value[0] != 0);
    }

    const alsa_cached_ctl_t *c_dvl = &g_alsa_cache.ctls[CTL_DVL_ALGO];
    if (c_dvl->present && read_ctl_value_fast(fd, c_dvl, &val)) {
        out->dvl_algo_enable = (val.value.integer.value[0] != 0);
    }

    const alsa_cached_ctl_t *c_svc = &g_alsa_cache.ctls[CTL_SVC_ALGO];
    if (c_svc->present && read_ctl_value_fast(fd, c_svc, &val)) {
        out->svc_algo_enable = (val.value.integer.value[0] != 0);
    }

    const alsa_cached_ctl_t *c_dl3_3 = &g_alsa_cache.ctls[CTL_DL3_CH3];
    if (c_dl3_3->present && read_ctl_value_fast(fd, c_dl3_3, &val)) {
        out->dl3_ch3_on = (val.value.integer.value[0] != 0);
    }

    const alsa_cached_ctl_t *c_dl3_4 = &g_alsa_cache.ctls[CTL_DL3_CH4];
    if (c_dl3_4->present && read_ctl_value_fast(fd, c_dl3_4, &val)) {
        out->dl3_ch4_on = (val.value.integer.value[0] != 0);
    }

    /* Fast read-only 12-control CS35L43 SmartPA isolation verification (zero ELEM_LOCK, zero writes!) */
    out->cs35l43_checks_total = A2H_CS35L43_CHECK_COUNT;
    if (g_alsa_cache.cs35_all_present) {
        uint32_t passed = 0;
        bool read_ok = true;
        char first_fail[40] = {0};
        for (uint32_t ci = 0; ci < A2H_CS35L43_CHECK_COUNT; ci++) {
            const alsa_cached_ctl_t *cc = &g_alsa_cache.cs35_ctls[ci];
            if (!cc->present || !read_ctl_value_fast(fd, cc, &val)) {
                read_ok = false;
                break;
            }
            bool ok = false;
            if (ci == 0u) {
                ok = (val.value.integer.value[0] == 1);
            } else if (ci == 1u) {
                ok = (val.value.integer.value[0] == 0);
            } else {
                uint32_t ei = ci - 2u;
                unsigned int cur = val.value.enumerated.item[0];
                char label[24] = {0};
                if (cur < g_alsa_cache.cs35_enum_count[ei] &&
                    g_alsa_cache.cs35_enum_names[ei][cur][0] != '\0') {
                    a2h_strlcpy(label, g_alsa_cache.cs35_enum_names[ei][cur], sizeof(label));
                } else if (!read_enum_item_name(fd, &cc->id, cur, label, sizeof(label))) {
                    read_ok = false;
                    break;
                }
                if (ci >= 2u && ci <= 5u) {
                    ok = (a2h_strcmp(label, "ASPRX1") == 0);
                } else if (ci == 6u || ci == 7u) {
                    ok = (a2h_strcmp(label, "VBSTMON") == 0);
                } else if (ci == 8u || ci == 9u) {
                    ok = (a2h_strcmp(label, "DSP") == 0 || a2h_strcmp(label, "Zero") == 0);
                } else {
                    ok = (a2h_strcmp(label, "DSP FS2") == 0);
                }
            }
            if (ok) {
                passed++;
            } else if (first_fail[0] == '\0') {
                a2h_strlcpy(first_fail, k_cs35_names[ci], sizeof(first_fail));
            }
        }
        if (read_ok) {
            out->cs35l43_checked       = true;
            out->cs35l43_checks_passed = passed;
            out->cs35l43_isolation_ok  = (passed == A2H_CS35L43_CHECK_COUNT);
            a2h_strlcpy(out->cs35l43_failed_control, first_fail, sizeof(out->cs35l43_failed_control));
        }
    }

    return true;
}

#endif /* __linux__ */

void a2h_alsa_cache_invalidate(void) {
#ifdef __linux__
    cache_reset();
#endif
}

void a2h_alsa_cache_close(void) {
#ifdef __linux__
    cache_reset();
#endif
}

bool a2h_alsa_read_telemetry(a2h_alsa_telemetry_t *out) {
    if (!out) return false;
    a2h_memset(out, 0, sizeof(*out));
    out->card_index = -1;
    out->lra_f0_hz  = a2h_read_lra_f0_hz();
    out->cs35l43_checks_total = A2H_CS35L43_CHECK_COUNT;
    a2h_strlcpy(out->haptics_source, "Unknown", sizeof(out->haptics_source));
    a2h_strlcpy(out->asp_a2h_slot, "0", sizeof(out->asp_a2h_slot));
    a2h_strlcpy(out->asp_pcm_slot, "0", sizeof(out->asp_pcm_slot));
#ifdef __linux__
    if (g_alsa_cache.resolved) {
        if (read_from_cache(out)) return true;
        cache_reset();
    }
    if (resolve_any_card()) {
        return read_from_cache(out);
    }
#endif
    return false;
}
