/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_TYPES_H
#define A2H_TYPES_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define A2H_SCHEMA_VERSION      3u
#define A2H_SCHEMA_V2           2u
#define A2H_VERSION_STR         "3.0.0"
#define A2H_VERSION_CODE        3000u
#define A2H_BUILD_ID_STR        "3000-v3-hybrid-dsp"

#define A2H_DEFAULT_MODULE_DIR  "/data/adb/modules/a2h_hook"
#define A2H_DEFAULT_RUNTIME_DIR "/data/local/tmp/a2h_v2"

/* Unified exit codes (CONTRACT_V3_FULL §3.2) */
#define A2H_RC_OK               0
#define A2H_RC_INVALID          2
#define A2H_RC_CONFLICT         73
#define A2H_RC_IO               74
#define A2H_RC_UNAVAILABLE      75
#define A2H_RC_UNSUPPORTED      78
#define A2H_RC_CAPACITY         79

/* Lockless RW .bss pool header (16 bytes, aligned 16, Lite-compatible ABI) */
#define A2H_POOL_MAGIC          0x32483241u /* "A2H2" little-endian */
#define A2H_MODE_OFF            0u
#define A2H_MODE_GLOBAL         1u
#define A2H_MODE_WHITELIST      2u

#define A2H_MAX_WHITELIST       64u
#define A2H_MAX_PKG_LEN         255u
#define A2H_MAX_DEVICE_OFFSETS  16u
#define A2H_MAX_DEVICE_KEY_LEN  63u
#define A2H_MAX_STREAMS         18u
#define A2H_MAX_POLICY_UIDS     18u
#define A2H_DEFAULT_POOL_MAX    624u
#define A2H_MIN_CAVE_AVAIL      512u
#define A2H_TARGET_POOL_TOTAL   1280u
#define A2H_MAX_STOCK_FUNC_SZ   256u

#define A2H_BT_DELAY_MAX_MS     500
#define A2H_USB_DELAY_MAX_MS    200
#define A2H_GAIN_MIN_MILLI      250
#define A2H_GAIN_MAX_MILLI      2000
#define A2H_GAIN_DEFAULT_MILLI  1000

typedef struct __attribute__((packed, aligned(16))) {
    uint32_t magic;       /* +0x00: 0x32483241 ('A2H2') */
    uint8_t  mode;        /* +0x04: 0=off, 1=global, 2=whitelist */
    uint8_t  active_buf;  /* +0x05: 0 or 1 */
    uint16_t revision;    /* +0x06: desired_revision & 0xFFFF */
    uint32_t buf_stride;  /* +0x08: per-buffer capacity in bytes (624 on dali) */
    uint32_t flags;       /* +0x0c: reserved (0) */
} a2h_pool_header_t;

_Static_assert(sizeof(a2h_pool_header_t) == 16, "a2h_pool_header_t must be 16 bytes");
_Static_assert(offsetof(a2h_pool_header_t, mode) == 4, "mode must be at +0x04");
_Static_assert(offsetof(a2h_pool_header_t, active_buf) == 5, "active_buf must be at +0x05");
_Static_assert(offsetof(a2h_pool_header_t, revision) == 6, "revision must be at +0x06");
_Static_assert(offsetof(a2h_pool_header_t, buf_stride) == 8, "buf_stride must be at +0x08");

/* Single 4-byte-aligned atomic control word at offset +0x04 (mode | active_buf<<8 | rev<<16) */
static inline uint32_t a2h_pool_pack_ctrl(uint8_t mode, uint8_t active_buf, uint16_t revision) {
    return (uint32_t)mode | ((uint32_t)active_buf << 8) | ((uint32_t)revision << 16);
}

typedef enum {
    A2H_SYNC_BOOTSTRAPPING   = 0,
    A2H_SYNC_VERIFIED_ACTIVE = 1,
    A2H_SYNC_READY_IDLE      = 2,
    A2H_SYNC_APPLYING        = 3,
    A2H_SYNC_RESYNCING       = 4,
    A2H_SYNC_UNSUPPORTED     = 5,
    A2H_SYNC_ERROR           = 6
} a2h_sync_state_t;

static inline const char *a2h_sync_state_str(a2h_sync_state_t s) {
    switch (s) {
        case A2H_SYNC_BOOTSTRAPPING:   return "bootstrapping";
        case A2H_SYNC_VERIFIED_ACTIVE: return "verified_active";
        case A2H_SYNC_READY_IDLE:      return "ready_idle";
        case A2H_SYNC_APPLYING:        return "applying";
        case A2H_SYNC_RESYNCING:       return "resyncing";
        case A2H_SYNC_UNSUPPORTED:     return "unsupported";
        case A2H_SYNC_ERROR:           return "error";
    }
    return "error";
}

static inline const char *a2h_mode_str(uint8_t mode) {
    switch (mode) {
        case A2H_MODE_OFF:       return "off";
        case A2H_MODE_GLOBAL:    return "global";
        case A2H_MODE_WHITELIST: return "whitelist";
        default:                 return "off";
    }
}

#endif /* A2H_TYPES_H */
