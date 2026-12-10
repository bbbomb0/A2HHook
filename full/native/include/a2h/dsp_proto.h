/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_DSP_PROTO_H
#define A2H_DSP_PROTO_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* =========================================================================
 * Anonymous pipefs Binary Framing Protocol (AudioWatchEvents -> a2h_dsp)
 * Every packet <= 1984 B <= PIPE_BUF (4096 B) for atomic single-write().
 * ========================================================================= */

#define A2FP_MAGIC            0x50463241u /* "A2FP" little-endian */
#define A2FP_VERSION          1u
#define A2FP_HEADER_BYTES     64u
#define A2FP_MAX_PCM_FRAMES   480u /* 30 ms @ 16k mono (960 B) or 10 ms @ 48k stereo (1920 B) */
#define A2FP_MAX_PAYLOAD_BYTES (A2FP_MAX_PCM_FRAMES * 4u)
#define A2FP_MAX_PACKET_BYTES  (A2FP_HEADER_BYTES + A2FP_MAX_PAYLOAD_BYTES) /* 1984 B */

#define A2FP_FLAG_RAW_ZERO     (1u << 0)
#define A2FP_FLAG_CLOCK_STABLE (1u << 1)

#ifndef A2H_PIPEFS_MAGIC
#define A2H_PIPEFS_MAGIC 0x50495045UL /* Linux PIPEFS_MAGIC ("PIPE") */
#endif

#define A2H_DSP_CAPTURE_RATE_HZ  16000u
#define A2H_DSP_OUTPUT_RATE_HZ   48000u
#define A2H_DSP_PERIOD_FRAMES    240u   /* 5 ms @ 48 kHz */
#define A2H_DSP_BUFFER_FRAMES    1920u  /* 40 ms @ 48 kHz */
#define A2H_DSP_PREROLL_FRAMES   1440u  /* 30 ms @ 48 kHz */
#define A2H_DSP_MAX_DELAY_MS     600u   /* 28,800 stereo frames @ 48 kHz */
#define A2H_DSP_MAX_DELAY_FRAMES (A2H_DSP_MAX_DELAY_MS * (A2H_DSP_OUTPUT_RATE_HZ / 1000u))

typedef enum {
    A2FP_KIND_PCM        = 1,
    A2FP_KIND_BOUNDARY   = 2, /* Pause/rearm boundary -> flush delay ring & park */
    A2FP_KIND_SCOPE_MARK = 3, /* Pre-updateMixingRules -> DROP+close PCM, ACK via stdout */
    A2FP_KIND_SCOPE_DONE = 4, /* Post-updateMixingRules -> fence_ns in hw_ns */
    A2FP_KIND_EOF        = 5  /* Clean capture stop */
} a2fp_kind_t;

typedef struct __attribute__((packed)) {
    uint32_t magic;       /* +0x00: 0x50463241 ("A2FP") */
    uint16_t version;     /* +0x04: 1 */
    uint16_t hdr_bytes;   /* +0x06: 64 */
    uint16_t kind;        /* +0x08: a2fp_kind_t */
    uint16_t channels;    /* +0x0A: 1 (mono) or 2 (stereo) */
    uint32_t sample_rate; /* +0x0C: 16000 or 48000 */
    uint16_t frames;      /* +0x10: <= 480 (0 for non-PCM control packets) */
    uint16_t gain_q16;    /* +0x12: linear media volume Q0.16 (65535 = 1.0, 0 = mute) */
    uint32_t flags;       /* +0x14: bit0=raw_zero, bit1=clock_stable */
    uint64_t seq;         /* +0x18: monotonic packet sequence */
    uint64_t scope_gen;   /* +0x20: active scope generation */
    uint64_t hw_frame;    /* +0x28: AudioTimestamp framePosition */
    uint64_t hw_ns;       /* +0x30: AudioTimestamp nanoTime (or fence_ns for SCOPE_DONE) */
    uint64_t conv_ns;     /* +0x38: CLOCK_MONOTONIC capture timestamp */
} a2fp_header_t;          /* sizeof == 64 bytes */

_Static_assert(sizeof(a2fp_header_t) == 64, "a2fp_header_t must be 64 bytes");

/* =========================================================================
 * Persistent ALSA Hardware Lease Record (/data/local/tmp/a2h_v2/dsp_lease.lock)
 * Root 0600, O_NOFOLLOW, st_nlink == 1, flock(LOCK_EX|LOCK_NB).
 * ========================================================================= */

#define A2H_DSP_LEASE_MAGIC   0x4C443241u /* "A2DL" little-endian */
#define A2H_DSP_LEASE_VERSION 1u

#define A2H_LEASE_ACTIVE_SOURCE_LOCKED (1u << 0)
#define A2H_LEASE_ACTIVE_SLOTS_LOCKED  (1u << 1)
#define A2H_LEASE_ACTIVE_CARRIERS_ON   (1u << 2)
#define A2H_LEASE_ACTIVE_SOURCE_A2H    (1u << 3)
#define A2H_LEASE_ACTIVE_SOURCE_PCM    (1u << 4)
#define A2H_LEASE_ACTIVE_INPUT_FF      (1u << 5)

typedef struct __attribute__((packed)) {
    uint32_t magic;            /* +0x00: 0x4C443241 ("A2DL") */
    uint16_t version;          /* +0x04: 1 */
    uint16_t size;             /* +0x06: sizeof(a2h_dsp_lease_record_t) */
    uint8_t  owner_token[16];  /* +0x08: CSPRNG unique owner token */
    uint64_t generation;       /* +0x18: monotonic lease generation */
    char     boot_id[37];      /* +0x20: /proc/sys/kernel/random/boot_id + NUL */
    uint8_t  pad0[3];          /* +0x45: alignment padding (zeroed) */
    int32_t  pid;              /* +0x48: holder PID */
    uint64_t starttime;        /* +0x4C: /proc/<pid>/stat field 22 */
    int32_t  guardian_pid;     /* +0x54: independent guardian PID */
    uint64_t guardian_start;   /* +0x58: guardian starttime */
    uint64_t acquired_mono_ns; /* +0x60: CLOCK_MONOTONIC */
    uint32_t baseline_source;  /* +0x68: original Haptics Source (must be 0="Off") */
    uint32_t baseline_slot;    /* +0x6C: original ASP A2H Slot (must be 0="0") */
    uint32_t baseline_ch3_dl3; /* +0x70: original I2SOUT4_CH3 DL3_CH1 (must be 0) */
    uint32_t baseline_ch4_dl3; /* +0x74: original I2SOUT4_CH4 DL3_CH2 (must be 0) */
    uint32_t baseline_dvl;     /* +0x78: read-only recorded DVL Algo Enable */
    uint32_t baseline_svc;     /* +0x7C: read-only recorded SVC Algo Enable */
    uint32_t active_mask;      /* +0x80: A2H_LEASE_ACTIVE_* */
    uint32_t reserved;         /* +0x84: 0 */
    uint8_t  sha256[32];       /* +0x88: SHA-256 over bytes [0x00 .. 0x87] */
} a2h_dsp_lease_record_t;      /* sizeof == 168 bytes */

_Static_assert(sizeof(a2h_dsp_lease_record_t) == 168, "a2h_dsp_lease_record_t must be 168 bytes");

/* =========================================================================
 * Inline / Freestanding Header Validation Helpers
 * ========================================================================= */

static inline bool a2fp_header_is_valid(const a2fp_header_t *h) {
    if (!h) return false;
    if (h->magic != A2FP_MAGIC) return false;
    if (h->version != A2FP_VERSION) return false;
    if (h->hdr_bytes != A2FP_HEADER_BYTES) return false;
    switch (h->kind) {
        case A2FP_KIND_PCM:
            if (h->channels != 1u && h->channels != 2u) return false;
            if (h->sample_rate != A2H_DSP_CAPTURE_RATE_HZ &&
                h->sample_rate != A2H_DSP_OUTPUT_RATE_HZ) return false;
            if (h->frames == 0u || h->frames > A2FP_MAX_PCM_FRAMES) return false;
            return true;
        case A2FP_KIND_BOUNDARY:
        case A2FP_KIND_SCOPE_MARK:
        case A2FP_KIND_SCOPE_DONE:
        case A2FP_KIND_EOF:
            return h->frames == 0u;
        default:
            return false;
    }
}

static inline size_t a2fp_header_payload_bytes(const a2fp_header_t *h) {
    if (!h || h->kind != A2FP_KIND_PCM) return 0u;
    return (size_t)h->frames * (size_t)h->channels * sizeof(int16_t);
}

/* Scope generation & fence filter: drops stale-generation or pre-fence PCM */
static inline bool a2fp_pcm_passes_scope_fence(const a2fp_header_t *h,
                                               uint64_t active_scope_gen,
                                               uint64_t scope_fence_ns) {
    if (!h || h->kind != A2FP_KIND_PCM) return false;
    if (active_scope_gen != 0u && h->scope_gen != active_scope_gen) return false;
    if (scope_fence_ns != 0u && h->hw_ns < scope_fence_ns) return false;
    return true;
}

#ifdef __cplusplus
}
#endif

#endif /* A2H_DSP_PROTO_H */
