#ifndef A2H_CONFIG_H
#define A2H_CONFIG_H

#include "a2h/json.h"
#include "a2h/types.h"

typedef struct {
    char package[A2H_MAX_PKG_LEN + 1];
    bool enabled;
} a2h_whitelist_entry_t;

typedef struct {
    bool    speaker_enabled;
    bool    bg_enabled;
    bool    bg_keep_on_screen_off;
    bool    bg_pause_when_silent;
    bool    bt_enabled;
    bool    bt_auto_codec_comp;
    int32_t bt_latency_offset_ms;
    bool    usb_enabled;
    bool    usb_preserve_hires_direct;
    int32_t usb_latency_offset_ms;
} a2h_routes_cfg_t;

typedef struct {
    uint32_t schema;
    uint64_t revision;
    uint8_t  mode; /* A2H_MODE_OFF | A2H_MODE_GLOBAL | A2H_MODE_WHITELIST */
    bool     logging;
    uint32_t whitelist_count;
    a2h_whitelist_entry_t whitelist[A2H_MAX_WHITELIST];
    a2h_routes_cfg_t routes;
} a2h_config_t;

/* Pure freestanding-safe config operations */
void a2h_config_init_default(a2h_config_t *cfg);
bool a2h_validate_package_name(const char *pkg);
int  a2h_config_validate(const a2h_config_t *cfg, size_t pool_max_bytes,
                         size_t *out_bytes_used, size_t *out_active_count);
int  a2h_config_pack_pool(const a2h_config_t *cfg, uint8_t *buf, size_t buf_cap,
                          size_t *out_bytes_used, size_t *out_active_count);

int  a2h_config_parse_json(const char *json, size_t len, a2h_config_t *out,
                           char *err_buf, size_t err_cap);
int  a2h_config_apply_commit_json(const char *json, size_t len,
                                  const a2h_config_t *current,
                                  size_t pool_max_bytes,
                                  a2h_config_t *next_out,
                                  char *err_code, size_t err_code_cap,
                                  char *err_msg, size_t err_msg_cap);
void a2h_config_emit_json(const a2h_config_t *cfg, a2h_jbuf_t *jb);
int  a2h_config_to_json(const a2h_config_t *cfg, char *buf, size_t cap, size_t *out_len);

/* Pure v1.5.9.8 buffer migration parsers */
int  a2h_config_migrate_committed_v1(const char *text, size_t len, a2h_config_t *out);
int  a2h_config_migrate_legacy_buffers(const char *state_txt,
                                       const char *packages_txt,
                                       const char *pkg_states_txt,
                                       const char *revision_txt,
                                       const char *log_enabled_txt,
                                       a2h_config_t *out);

/* Virtual filesystem hook so host tests can exercise directory migration cleanly */
typedef struct {
    void *ctx;
    int (*read_file)(void *ctx, const char *name, char *buf, size_t cap, size_t *out_len);
    int (*write_atomic)(void *ctx, const char *name, const char *data, size_t len, uint32_t mode);
    int (*file_exists)(void *ctx, const char *name);
    int (*backup_move)(void *ctx, const char *name);
} a2h_config_fs_t;

int a2h_config_load_or_migrate_vfs(const a2h_config_fs_t *fs, a2h_config_t *out, bool *migrated);
int a2h_config_save_vfs(const a2h_config_fs_t *fs, const a2h_config_t *cfg);

#ifndef A2H_FREESTANDING
int a2h_config_load_or_migrate(const char *config_dir, a2h_config_t *out, bool *migrated);
int a2h_config_save_atomic(const char *config_dir, const a2h_config_t *cfg);
int a2h_write_file_atomic(const char *dir_path, const char *file_name,
                          const void *data, size_t len, uint32_t mode);
#endif

#endif /* A2H_CONFIG_H */
