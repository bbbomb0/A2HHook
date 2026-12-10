#include "a2h/state.h"
#include "a2h/json.h"
#include "a2h/util.h"

#ifndef A2H_FREESTANDING
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif
#endif

static void emit_routes_status(a2h_jbuf_t *jb, const a2h_route_status_t routes[A2H_ROUTE_COUNT]) {
    static const char *const keys[A2H_ROUTE_COUNT] = {
        "speaker", "background", "bluetooth", "usb"
    };
    a2h_jbuf_ch(jb, '{');
    for (int i = 0; i < A2H_ROUTE_COUNT; i++) {
        const a2h_route_status_t *r = &routes[i];
        a2h_jbuf_key(jb, keys[i], i > 0);
        a2h_jbuf_ch(jb, '{');
        a2h_jbuf_key(jb, "capability", false); a2h_jbuf_str(jb, a2h_cap_state_json_str(r->cap));
        a2h_jbuf_key(jb, "active", true);      a2h_jbuf_bool(jb, r->active);
        a2h_jbuf_key(jb, "verified", true);    a2h_jbuf_bool(jb, r->verified);
        a2h_jbuf_key(jb, "backend", true);     a2h_jbuf_str(jb, r->backend);
        a2h_jbuf_key(jb, "latency_ms", true);  a2h_jbuf_i64(jb, r->latency_ms);
        a2h_jbuf_key(jb, "code", true);        a2h_jbuf_str(jb, r->code);
        a2h_jbuf_key(jb, "detail", true);      a2h_jbuf_str(jb, r->detail);
        a2h_jbuf_ch(jb, '}');
    }
    a2h_jbuf_ch(jb, '}');
}

static void emit_hal_obj(a2h_jbuf_t *jb, const a2h_hal_ctx_t *hal,
                         bool rollback_armed, uint32_t restarts_recovered) {
    const char *tier = "none";
    if (hal->tier0.valid && hal->tier1.valid)      tier = "tier0_tier1_dynamic";
    else if (hal->tier0.valid)                     tier = "tier0_dynamic";
    else if (hal->tier1.valid)                     tier = "tier1_only";

    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "process", false);           a2h_jbuf_str(jb, hal->process_name);
    a2h_jbuf_key(jb, "pid", true);                a2h_jbuf_i64(jb, hal->pid);
    a2h_jbuf_key(jb, "target_elf", true);         a2h_jbuf_str(jb, hal->target_elf);
    a2h_jbuf_key(jb, "elf_sha256", true);         a2h_jbuf_str(jb, hal->elf_sha256);
    a2h_jbuf_key(jb, "build_id", true);           a2h_jbuf_str(jb, hal->build_id);
    a2h_jbuf_key(jb, "page_size", true);          a2h_jbuf_u64(jb, hal->page_size ? hal->page_size : 4096u);
    a2h_jbuf_key(jb, "resolver_tier", true);      a2h_jbuf_str(jb, tier);
    a2h_jbuf_key(jb, "is_a2h_app_va", true);      a2h_jbuf_hex_u64(jb, hal->tier0.is_a2h_app_va);
    a2h_jbuf_key(jb, "rw_pool_va", true);         a2h_jbuf_hex_u64(jb, hal->tier0.rw_pool_va);
    a2h_jbuf_key(jb, "rw_tail_bytes", true);      a2h_jbuf_u64(jb, hal->tier0.rw_tail_bytes);
    a2h_jbuf_key(jb, "tier1_offsets_ok", true);   a2h_jbuf_bool(jb, hal->tier1.valid);

    a2h_jbuf_key(jb, "struct_offsets", true);
    if (hal->tier1.valid) {
        a2h_jbuf_ch(jb, '{');
        a2h_jbuf_key(jb, "a2h_support", false);     a2h_jbuf_hex_u64(jb, hal->tier1.a2h_support);
        a2h_jbuf_key(jb, "a2h_ui_enable", true);    a2h_jbuf_hex_u64(jb, hal->tier1.a2h_ui_enable);
        a2h_jbuf_key(jb, "a2h_mode", true);         a2h_jbuf_hex_u64(jb, hal->tier1.a2h_mode);
        a2h_jbuf_key(jb, "a2h_level", true);        a2h_jbuf_hex_u64(jb, hal->tier1.a2h_level);
        a2h_jbuf_key(jb, "vibrator_status", true);  a2h_jbuf_hex_u64(jb, hal->tier1.vibrator_status);
        a2h_jbuf_key(jb, "app_map", true);          a2h_jbuf_hex_u64(jb, hal->tier1.app_map);
        a2h_jbuf_key(jb, "app_map_head", true);     a2h_jbuf_hex_u64(jb, hal->tier1.app_map_head);
        a2h_jbuf_key(jb, "app_map_size", true);     a2h_jbuf_hex_u64(jb, hal->tier1.app_map_size);
        a2h_jbuf_ch(jb, '}');
    } else {
        a2h_jbuf_raw(jb, "null");
    }

    a2h_jbuf_key(jb, "rollback_armed", true);     a2h_jbuf_bool(jb, rollback_armed);
    a2h_jbuf_key(jb, "restarts_recovered", true); a2h_jbuf_u64(jb, restarts_recovered);
    a2h_jbuf_ch(jb, '}');
}

static void emit_hardware_obj(a2h_jbuf_t *jb, const a2h_hal_ctx_t *hal, bool sys_haptic_en) {
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "a2h_prop", false);                    a2h_jbuf_i64(jb, hal->a2h_prop);
    a2h_jbuf_key(jb, "system_haptic_media_enabled", true);  a2h_jbuf_bool(jb, sys_haptic_en);
    a2h_jbuf_key(jb, "haptics_source", true);               a2h_jbuf_str(jb, hal->alsa.haptics_source);
    a2h_jbuf_key(jb, "haptics_source_has_a2h", true);       a2h_jbuf_bool(jb, hal->alsa.haptics_source_has_a2h);
    a2h_jbuf_key(jb, "asp_a2h_slot", true);                 a2h_jbuf_str(jb, hal->alsa.asp_a2h_slot);
    a2h_jbuf_key(jb, "a2h_level", true);                    a2h_jbuf_i64(jb, hal->alsa.a2h_level);
    a2h_jbuf_key(jb, "dvl_algo_enable", true);              a2h_jbuf_bool(jb, hal->alsa.dvl_algo_enable);
    a2h_jbuf_key(jb, "svc_algo_enable", true);              a2h_jbuf_bool(jb, hal->alsa.svc_algo_enable);
    a2h_jbuf_ch(jb, '}');
}

int a2h_state_to_json(const a2h_state_t *st, char *buf, size_t cap, size_t *out_len) {
    if (!st || !buf || cap < 256u) return A2H_RC_INVALID;

    a2h_jbuf_t jb;
    a2h_jbuf_init(&jb, buf, cap);
    a2h_jbuf_ch(&jb, '{');

    a2h_jbuf_key(&jb, "schema", false);            a2h_jbuf_u64(&jb, A2H_SCHEMA_VERSION);
    a2h_jbuf_key(&jb, "daemon_version", true);     a2h_jbuf_str(&jb, A2H_VERSION_STR);
    a2h_jbuf_key(&jb, "daemon_pid", true);         a2h_jbuf_i64(&jb, st->daemon_pid);
    a2h_jbuf_key(&jb, "updated_at_ms", true);      a2h_jbuf_i64(&jb, st->updated_at_ms);
    a2h_jbuf_key(&jb, "sync_state", true);         a2h_jbuf_str(&jb, a2h_sync_state_str(st->sync_state));
    a2h_jbuf_key(&jb, "desired_revision", true);   a2h_jbuf_u64(&jb, st->desired_revision);
    a2h_jbuf_key(&jb, "applied_revision", true);   a2h_jbuf_u64(&jb, st->applied_revision);
    a2h_jbuf_key(&jb, "verified_revision", true);  a2h_jbuf_u64(&jb, st->verified_revision);

    /* Direct inline emission: zero 16KB intermediate stack buffer & zero double-copy */
    a2h_jbuf_key(&jb, "config", true);
    a2h_config_emit_json(&st->config, &jb);

    a2h_jbuf_key(&jb, "pool", true);
    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "active_count", false);    a2h_jbuf_u64(&jb, st->pool_active_count);
    a2h_jbuf_key(&jb, "total_count", true);      a2h_jbuf_u64(&jb, st->pool_total_count);
    a2h_jbuf_key(&jb, "bytes_used", true);       a2h_jbuf_u64(&jb, st->pool_bytes_used);
    a2h_jbuf_key(&jb, "bytes_max", true);        a2h_jbuf_u64(&jb, st->pool_bytes_max);
    a2h_jbuf_key(&jb, "double_buffered", true);  a2h_jbuf_bool(&jb, st->pool_double_buffered);
    a2h_jbuf_ch(&jb, '}');

    a2h_jbuf_key(&jb, "hal", true);
    emit_hal_obj(&jb, &st->hal, st->rollback_armed, st->restarts_recovered);

    a2h_jbuf_key(&jb, "hardware", true);
    bool sys_haptic = st->playback.has_haptic_setting
                    ? st->playback.system_haptic_media_enabled
                    : (st->hal.a2h_prop == 2);
    emit_hardware_obj(&jb, &st->hal, sys_haptic);

    a2h_jbuf_key(&jb, "playback", true);
    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "helper_connected", false); a2h_jbuf_bool(&jb, st->playback.helper_connected);
    a2h_jbuf_key(&jb, "active_route", true);      a2h_jbuf_str(&jb, st->playback.active_route[0] ? st->playback.active_route : "idle");
    a2h_jbuf_key(&jb, "audio_mode", true);        a2h_jbuf_i64(&jb, st->playback.audio_mode);
    a2h_jbuf_key(&jb, "playing", true);           a2h_jbuf_bool(&jb, st->playback.playing);
    a2h_jbuf_key(&jb, "active_players", true);    a2h_jbuf_i64(&jb, st->playback.active_players);
    a2h_jbuf_key(&jb, "observed_at_ms", true);    a2h_jbuf_i64(&jb, st->playback.observed_at_ms);
    a2h_jbuf_ch(&jb, '}');

    a2h_jbuf_key(&jb, "routes", true);
    emit_routes_status(&jb, st->routes);

    a2h_jbuf_key(&jb, "last_error", true);
    if (st->last_error.has_error) {
        a2h_jbuf_ch(&jb, '{');
        a2h_jbuf_key(&jb, "code", false);    a2h_jbuf_str(&jb, st->last_error.code);
        a2h_jbuf_key(&jb, "message", true);  a2h_jbuf_str(&jb, st->last_error.message);
        a2h_jbuf_ch(&jb, '}');
    } else {
        a2h_jbuf_raw(&jb, "null");
    }

    a2h_jbuf_ch(&jb, '}');
    if (jb.overflow) return A2H_RC_IO;
    if (out_len) *out_len = jb.len;
    return A2H_RC_OK;
}

int a2h_probe_to_json(const a2h_hal_ctx_t *hal, const a2h_route_status_t routes[A2H_ROUTE_COUNT],
                      char *buf, size_t cap, size_t *out_len) {
    if (!hal || !buf || cap < 256u) return A2H_RC_INVALID;
    a2h_jbuf_t jb;
    a2h_jbuf_init(&jb, buf, cap);

    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "schema", false);     a2h_jbuf_u64(&jb, A2H_SCHEMA_VERSION);
    a2h_jbuf_key(&jb, "version", true);     a2h_jbuf_str(&jb, A2H_VERSION_STR);
    a2h_jbuf_key(&jb, "hal", true);         emit_hal_obj(&jb, hal, false, 0);
    a2h_jbuf_key(&jb, "hardware", true);    emit_hardware_obj(&jb, hal, hal->a2h_prop == 2);
    a2h_jbuf_key(&jb, "pool", true);
    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "bytes_max", false);       a2h_jbuf_u64(&jb, hal->tier0.buf_stride ? hal->tier0.buf_stride : A2H_DEFAULT_POOL_MAX);
    a2h_jbuf_key(&jb, "rw_tail_bytes", true);    a2h_jbuf_u64(&jb, hal->tier0.rw_tail_bytes);
    a2h_jbuf_key(&jb, "double_buffered", true);  a2h_jbuf_bool(&jb, true);
    a2h_jbuf_ch(&jb, '}');
    a2h_jbuf_key(&jb, "routes", true);      emit_routes_status(&jb, routes);
    a2h_jbuf_ch(&jb, '}');

    if (jb.overflow) return A2H_RC_IO;
    if (out_len) *out_len = jb.len;
    return A2H_RC_OK;
}

int a2h_version_to_json(char *buf, size_t cap, size_t *out_len) {
    if (!buf || cap < 128u) return A2H_RC_INVALID;
    a2h_jbuf_t jb;
    a2h_jbuf_init(&jb, buf, cap);
    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "schema", false);       a2h_jbuf_u64(&jb, A2H_SCHEMA_VERSION);
    a2h_jbuf_key(&jb, "version", true);       a2h_jbuf_str(&jb, A2H_VERSION_STR);
    a2h_jbuf_key(&jb, "version_code", true);  a2h_jbuf_u64(&jb, A2H_VERSION_CODE);
    a2h_jbuf_key(&jb, "build_id", true);      a2h_jbuf_str(&jb, A2H_BUILD_ID_STR);
    a2h_jbuf_ch(&jb, '}');
    if (jb.overflow) return A2H_RC_IO;
    if (out_len) *out_len = jb.len;
    return A2H_RC_OK;
}

#ifndef A2H_FREESTANDING

void a2h_probe_all_routes(const a2h_hal_ctx_t *hal, a2h_route_status_t out_routes[A2H_ROUTE_COUNT]) {
    for (int i = 0; i < A2H_ROUTE_COUNT; i++) {
        const char *impl_name = "";
        a2h_route_probe_t p;
        a2h_backend_probe_route((a2h_route_id_t)i, hal, &p, &impl_name);
        a2h_route_status_t *rs = &out_routes[i];
        rs->cap        = p.cap;
        rs->latency_ms = p.latency_ms;
        a2h_strlcpy(rs->backend, impl_name, sizeof(rs->backend));
        a2h_strlcpy(rs->code, p.code, sizeof(rs->code));
        a2h_strlcpy(rs->detail, p.detail, sizeof(rs->detail));
        if (i != A2H_ROUTE_SPEAKER) {
            rs->active   = false;
            rs->verified = false;
        }
    }
}

static void read_logs_tail_impl(const char *log_path, int max_lines, bool raw,
                                char *out, size_t cap) {
    if (max_lines <= 0) max_lines = 120;
    if (max_lines > 500) max_lines = 500;

    char **ring = (char **)calloc((size_t)max_lines, sizeof(char *));
    int idx = 0, total = 0;
    FILE *fp = log_path ? fopen(log_path, "re") : NULL;
    if (fp && ring) {
        char line[512];
        while (fgets(line, sizeof(line), fp)) {
            size_t l = strlen(line);
            while (l > 0 && (line[l - 1u] == '\n' || line[l - 1u] == '\r')) line[--l] = '\0';
            free(ring[idx]);
            ring[idx] = strdup(line);
            idx = (idx + 1) % max_lines;
            total++;
        }
    }
    if (fp) fclose(fp);

    int count = (total < max_lines) ? total : max_lines;
    int start = (total < max_lines) ? 0 : idx;
    if (raw) {
        for (int i = 0; i < count; i++) {
            const char *s = ring ? ring[(start + i) % max_lines] : "";
            puts(s ? s : "");
        }
    } else if (out && cap > 0) {
        a2h_jbuf_t jb;
        a2h_jbuf_init(&jb, out, cap);
        a2h_jbuf_raw(&jb, "{\"lines\":[");
        for (int i = 0; i < count; i++) {
            const char *s = ring ? ring[(start + i) % max_lines] : "";
            if (i > 0) a2h_jbuf_ch(&jb, ',');
            a2h_jbuf_str(&jb, s ? s : "");
        }
        a2h_jbuf_raw(&jb, "]}");
    }

    if (ring) {
        for (int i = 0; i < max_lines; i++) free(ring[i]);
        free(ring);
    }
}

void a2h_logs_read_tail_json(const char *log_path, int max_lines, char *out, size_t cap) {
    read_logs_tail_impl(log_path, max_lines, false, out, cap);
}

void a2h_logs_dump_tail_raw(const char *log_path, int max_lines) {
    read_logs_tail_impl(log_path, max_lines, true, NULL, 0);
}

int a2h_diag_format_json(const char *state_json, const char *probe_json,
                         const char *logs_json, char *out, size_t cap) {
    if (!out || cap < 256u) return A2H_RC_INVALID;

    char dev_model[96] = "unknown", dev_name[96] = "unknown", rom_inc[128] = "unknown";
#ifdef __ANDROID__
    __system_property_get("ro.product.model", dev_model);
    __system_property_get("ro.product.device", dev_name);
    __system_property_get("ro.build.version.incremental", rom_inc);
#endif
    a2h_jbuf_t jb;
    a2h_jbuf_init(&jb, out, cap);
    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "schema", false);     a2h_jbuf_u64(&jb, A2H_SCHEMA_VERSION);
    a2h_jbuf_key(&jb, "version", true);     a2h_jbuf_str(&jb, A2H_VERSION_STR);
    a2h_jbuf_key(&jb, "build_id", true);    a2h_jbuf_str(&jb, A2H_BUILD_ID_STR);
    a2h_jbuf_key(&jb, "device", true);
    a2h_jbuf_ch(&jb, '{');
    a2h_jbuf_key(&jb, "model", false);      a2h_jbuf_str(&jb, dev_model);
    a2h_jbuf_key(&jb, "device", true);      a2h_jbuf_str(&jb, dev_name);
    a2h_jbuf_key(&jb, "incremental", true); a2h_jbuf_str(&jb, rom_inc);
    a2h_jbuf_ch(&jb, '}');
    a2h_jbuf_key(&jb, "state", true);       a2h_jbuf_raw(&jb, (state_json && state_json[0]) ? state_json : "null");
    a2h_jbuf_key(&jb, "probe", true);       a2h_jbuf_raw(&jb, (probe_json && probe_json[0]) ? probe_json : "{}");
    a2h_jbuf_key(&jb, "logs", true);        a2h_jbuf_raw(&jb, (logs_json && logs_json[0]) ? logs_json : "{\"lines\":[]}");
    a2h_jbuf_ch(&jb, '}');
    return jb.overflow ? A2H_RC_IO : A2H_RC_OK;
}

#endif /* !A2H_FREESTANDING */
