#include "a2h/hal_ctx.h"
#include "a2h/util.h"

#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#ifdef __linux__
#include <sound/asound.h>
#endif

#ifdef __linux__

#define A2H_ALSA_MAX_CARDS      4
#define A2H_ALSA_MAX_ENUM_ITEMS 16u
#define A2H_ALSA_MAX_ENUM_SCAN  64u

typedef enum {
    CTL_HAPTICS_SOURCE = 0,
    CTL_ASP_A2H_SLOT   = 1,
    CTL_A2H_LEVEL      = 2,
    CTL_DVL_ALGO       = 3,
    CTL_SVC_ALGO       = 4,
    CTL_COUNT          = 5
} alsa_ctl_idx_t;

static const char *const k_ctl_names[CTL_COUNT] = {
    "Haptics Source",
    "ASP A2H Slot",
    "A2H Level",
    "DVL Algo Enable",
    "SVC Algo Enable"
};

typedef struct {
    bool                   present;
    struct snd_ctl_elem_id id;   /* numid != 0 -> O(1) kernel snd_ctl_find_numid() */
    int                    type;
} alsa_cached_ctl_t;

typedef struct {
    bool              resolved;
    int               fd_plus1;        /* 0 = closed; >0 = open fd + 1 (keeps struct in .bss!) */
    int32_t           card_idx;
    alsa_cached_ctl_t ctls[CTL_COUNT];
    bool              haptics_has_a2h;
    int32_t           haptics_a2h_idx;
    uint32_t          haptics_enum_count;
    char              haptics_enum_names[A2H_ALSA_MAX_ENUM_ITEMS][64];
    uint32_t          slot_enum_count;
    char              slot_enum_names[A2H_ALSA_MAX_ENUM_ITEMS][32];
} alsa_cache_t;

/* Zero-initialized -> lives in .bss (0 bytes on disk in ELF!) */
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
                                            g_alsa_cache.slot_enum_names[i],
                                            sizeof(g_alsa_cache.slot_enum_names[i]))) {
                        g_alsa_cache.slot_enum_count = i + 1u;
                    }
                }
            }
        }
    }

    g_alsa_cache.resolved = true;
    return true;
}

static bool resolve_any_card(void) {
    for (int card = 0; card < A2H_ALSA_MAX_CARDS; card++) {
        if (resolve_card_into_cache(card)) return true;
    }
    return false;
}

/* Fast path: 5 direct SNDRV_CTL_IOCTL_ELEM_READ ioctls by cached numid (0 scans, 0 open/close) */
static bool read_from_cache(a2h_alsa_telemetry_t *out) {
    if (!g_alsa_cache.resolved || g_alsa_cache.fd_plus1 <= 0) return false;

    int fd = g_alsa_cache.fd_plus1 - 1;
    struct snd_ctl_elem_value val;

    /* 1. Haptics Source (anchor control; failure triggers auto-reopen) */
    const alsa_cached_ctl_t *c_hap = &g_alsa_cache.ctls[CTL_HAPTICS_SOURCE];
    if (!read_ctl_value_fast(fd, c_hap, &val)) {
        return false;
    }

    out->available              = true;
    out->card_index             = g_alsa_cache.card_idx;
    out->haptics_source_has_a2h = g_alsa_cache.haptics_has_a2h;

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

    /* 2. ASP A2H Slot */
    const alsa_cached_ctl_t *c_slot = &g_alsa_cache.ctls[CTL_ASP_A2H_SLOT];
    if (c_slot->present && read_ctl_value_fast(fd, c_slot, &val)) {
        if (c_slot->type == SNDRV_CTL_ELEM_TYPE_ENUMERATED) {
            unsigned int cur = val.value.enumerated.item[0];
            if (cur < g_alsa_cache.slot_enum_count &&
                g_alsa_cache.slot_enum_names[cur][0] != '\0') {
                a2h_strlcpy(out->asp_a2h_slot, g_alsa_cache.slot_enum_names[cur],
                            sizeof(out->asp_a2h_slot));
            } else if (!read_enum_item_name(fd, &c_slot->id, cur,
                                            out->asp_a2h_slot, sizeof(out->asp_a2h_slot))) {
                snprintf(out->asp_a2h_slot, sizeof(out->asp_a2h_slot), "%u", cur);
            }
        } else {
            snprintf(out->asp_a2h_slot, sizeof(out->asp_a2h_slot), "%ld", val.value.integer.value[0]);
        }
    }

    /* 3. A2H Level */
    const alsa_cached_ctl_t *c_lvl = &g_alsa_cache.ctls[CTL_A2H_LEVEL];
    if (c_lvl->present && read_ctl_value_fast(fd, c_lvl, &val)) {
        out->a2h_level = (int32_t)val.value.integer.value[0];
    }

    /* 4. DVL Algo Enable */
    const alsa_cached_ctl_t *c_dvl = &g_alsa_cache.ctls[CTL_DVL_ALGO];
    if (c_dvl->present && read_ctl_value_fast(fd, c_dvl, &val)) {
        out->dvl_algo_enable = (val.value.integer.value[0] != 0);
    }

    /* 5. SVC Algo Enable */
    const alsa_cached_ctl_t *c_svc = &g_alsa_cache.ctls[CTL_SVC_ALGO];
    if (c_svc->present && read_ctl_value_fast(fd, c_svc, &val)) {
        out->svc_algo_enable = (val.value.integer.value[0] != 0);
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
    a2h_strlcpy(out->haptics_source, "Unknown", sizeof(out->haptics_source));
    a2h_strlcpy(out->asp_a2h_slot, "0", sizeof(out->asp_a2h_slot));
#ifdef __linux__
    if (g_alsa_cache.resolved) {
        if (read_from_cache(out)) return true;
        /* Auto-reopen on ENODEV / EBADF / card rebind */
        cache_reset();
    }
    if (resolve_any_card()) {
        return read_from_cache(out);
    }
#endif
    return false;
}
