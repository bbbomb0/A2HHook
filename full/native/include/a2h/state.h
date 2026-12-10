/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_STATE_H
#define A2H_STATE_H

#include "a2h/backend.h"
#include "a2h/config.h"
#include "a2h/hal_ctx.h"
#include "a2h/policy.h"
#include "a2h/sink.h"

typedef struct {
    a2h_cap_state_t cap;
    bool            active;
    bool            verified;
    char            backend[64];
    int32_t         latency_ms;
    char            code[64];
    char            detail[192];
} a2h_route_status_t;

typedef struct {
    bool has_error;
    char code[64];
    char message[256];
} a2h_error_info_t;

/* 4-Layer Honest Diagnostics (CONTRACT_V3_FULL §3.6) */
typedef struct {
    char     pool_magic[8];
    uint8_t  pool_mode_effective;
    bool     stock_suppressed_for_path2;
    uint32_t pool_bytes_used;
    uint32_t pool_bytes_max;
    bool     rollback_verified_against_disk;
} a2h_diag_l1_t;

typedef struct {
    a2h_active_path_t active_path;
    char              block_reason[64];
    bool              call_blocked;
    uint32_t          mute_haptic_ignored_count;
    uint64_t          scope_generation;
    uint32_t          authorized_uid_count;
    int32_t           authorized_uids[A2H_MAX_POLICY_UIDS];
    uint32_t          blocked_uid_count;
    int32_t           blocked_uids[A2H_MAX_POLICY_UIDS];
    char              capture_state[32]; /* "idle" | "capturing" | "draining" | "paused" | "error" */
    uint32_t          capture_rate_hz;
    uint32_t          capture_channels;
    bool              capture_clock_stable;
    uint32_t          raw_zero_windows;
} a2h_diag_l2_t;

typedef struct {
    bool     dsp_connected;
    int32_t  dsp_pid;
    int32_t  guardian_pid;
    bool     lease_held;
    char     lease_owner[16];            /* "none" | "self" | "foreign" */
    uint64_t lease_generation;
    bool     busy_foreign;
    char     haptics_source[32];
    char     asp_a2h_slot[16];
    char     asp_pcm_slot[16];
    bool     dl3_ch3_on;
    bool     dl3_ch4_on;
    bool     cs35l43_checked;
    bool     cs35l43_isolation_ok;
    char     cs35l43_state[16];          /* "pass" | "standby" | "fail" */
    uint32_t cs35l43_checks_passed;
    uint32_t cs35l43_checks_total;
    char     cs35l43_failed_control[40];
} a2h_diag_l3_t;

typedef struct {
    char     active_sink[32];            /* "none"|"stock_speaker_a2h"|"tdm_a2h_slot23"|"fallback_asp_pcm"|"fallback_owt_pwle" */
    bool     fallback_active;
    char     fallback_reason[128];
    char     pcm_device[64];
    char     pcm_state[16];              /* "STOPPED"|"SETUP"|"PREPARED"|"RUNNING"|"XRUN"|"YIELDED"|"FAULT" */
    uint64_t appl_ptr;
    uint64_t hw_ptr;
    uint64_t submitted_frames;
    uint64_t played_frames;
    uint32_t queued_frames;
    uint32_t xrun_count;
    uint32_t delay_comp_ms;
    int32_t  vibe_state;                 /* -1=unavail, 0=STOPPED, 1=HAPTIC, 2=ASP */
    int64_t  observed_at_ms;
} a2h_diag_l4_t;

typedef struct {
    a2h_diag_l1_t l1;
    a2h_diag_l2_t l2;
    a2h_diag_l3_t l3;
    a2h_diag_l4_t l4;
} a2h_diagnostics_t;

typedef struct {
    int32_t              daemon_pid;
    int64_t              updated_at_ms;
    a2h_sync_state_t     sync_state;
    uint64_t             desired_revision;
    uint64_t             applied_revision;
    uint64_t             verified_revision;
    a2h_config_t         config;
    uint32_t             pool_active_count;
    uint32_t             pool_total_count;
    uint32_t             pool_bytes_used;
    uint32_t             pool_bytes_max;
    bool                 pool_double_buffered;
    a2h_hal_ctx_t        hal;
    bool                 rollback_armed;
    uint32_t             restarts_recovered;
    a2h_playback_state_t playback;
    a2h_route_status_t   routes[A2H_ROUTE_COUNT];
    a2h_diagnostics_t    diag;
    a2h_error_info_t     last_error;
} a2h_state_t;

const char *a2h_l3_cs35l43_state_str(const a2h_diag_l3_t *l3);
int a2h_state_to_json(const a2h_state_t *st, char *buf, size_t cap, size_t *out_len);
int a2h_probe_to_json(const a2h_hal_ctx_t *hal, const a2h_route_status_t routes[A2H_ROUTE_COUNT],
                      const char *dsp_probe_raw_json, char *buf, size_t cap, size_t *out_len);
int a2h_version_to_json(char *buf, size_t cap, size_t *out_len);

#ifndef A2H_FREESTANDING
void a2h_probe_all_routes(const a2h_hal_ctx_t *hal, a2h_route_status_t out_routes[A2H_ROUTE_COUNT]);
void a2h_logs_read_tail_json(const char *log_path, int max_lines, char *out, size_t cap);
void a2h_logs_dump_tail_raw(const char *log_path, int max_lines);
int  a2h_diag_format_json(const char *state_json, const char *probe_json,
                          const char *logs_json, char *out, size_t cap);
#endif

#endif /* A2H_STATE_H */
