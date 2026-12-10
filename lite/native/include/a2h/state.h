#ifndef A2H_STATE_H
#define A2H_STATE_H

#include "a2h/backend.h"
#include "a2h/config.h"
#include "a2h/hal_ctx.h"

typedef struct {
    bool     helper_connected;
    char     active_route[32];
    int32_t  audio_mode;
    bool     playing;
    int32_t  active_players;
    int64_t  observed_at_ms;
    bool     has_haptic_setting;
    bool     system_haptic_media_enabled;
} a2h_playback_state_t;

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
    a2h_error_info_t     last_error;
} a2h_state_t;

int a2h_state_to_json(const a2h_state_t *st, char *buf, size_t cap, size_t *out_len);
int a2h_probe_to_json(const a2h_hal_ctx_t *hal, const a2h_route_status_t routes[A2H_ROUTE_COUNT],
                      char *buf, size_t cap, size_t *out_len);
int a2h_version_to_json(char *buf, size_t cap, size_t *out_len);

#ifndef A2H_FREESTANDING
void a2h_probe_all_routes(const a2h_hal_ctx_t *hal, a2h_route_status_t out_routes[A2H_ROUTE_COUNT]);
void a2h_logs_read_tail_json(const char *log_path, int max_lines, char *out, size_t cap);
void a2h_logs_dump_tail_raw(const char *log_path, int max_lines);
int  a2h_diag_format_json(const char *state_json, const char *probe_json,
                          const char *logs_json, char *out, size_t cap);
#endif

#endif /* A2H_STATE_H */
