/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/config.h"
#include "a2h/json.h"
#include "a2h/util.h"

#ifndef A2H_FREESTANDING
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

static const char *const k_default_apps[6] = {
    "com.kugou.android",
    "com.tencent.qqmusic",
    "com.netease.cloudmusic",
    "cn.kuwo.player",
    "com.miui.player",
    "com.luna.music"
};

static const char *const k_v1_legacy_files[] = {
    "committed.v1",
    "state",
    "game_auto_pause",
    "packages.txt",
    "package_states",
    "config_generation",
    "log_enabled",
    "route_options",
    "revision",
    "config_snapshot",
    ".package_baseline",
    ".normalized_fingerprint",
    "applied_identity",
    "applied_game_auto_pause",
    "applied_revision",
    "applied_snapshot",
    "last_apply_result",
    "last_apply_reason",
    "layout_rejection",
    ".runtime_state",
    ".runtime_packages"
};

static void init_default_routes(a2h_routes_cfg_t *r) {
    a2h_memset(r, 0, sizeof(*r));
    r->speaker_enabled           = true;
    r->bg_enabled                = false;
    r->bg_keep_on_screen_off     = true;
    r->bg_pause_when_silent      = true;
    r->bt_enabled                = false;
    r->bt_auto_codec_comp        = true;
    r->bt_latency_offset_ms      = 160;
    r->usb_enabled               = false;
    r->usb_preserve_hires_direct = true;
    r->usb_latency_offset_ms     = 20;
}

static void init_default_dsp(a2h_dsp_cfg_t *dsp) {
    dsp->sink_policy         = A2H_SINK_POLICY_AUTO;
    dsp->follow_media_volume = true;
    dsp->gain_scale_milli    = A2H_GAIN_DEFAULT_MILLI;
}

void a2h_config_init_default(a2h_config_t *cfg) {
    a2h_memset(cfg, 0, sizeof(*cfg));
    cfg->schema   = A2H_SCHEMA_VERSION;
    cfg->revision = 1;
    cfg->mode     = A2H_MODE_WHITELIST;
    cfg->logging  = true;
    cfg->whitelist_count = 6;
    for (uint32_t i = 0; i < 6; i++) {
        a2h_strlcpy(cfg->whitelist[i].package, k_default_apps[i], sizeof(cfg->whitelist[i].package));
        cfg->whitelist[i].enabled = true;
    }
    init_default_routes(&cfg->routes);
    init_default_dsp(&cfg->dsp);
}

static bool is_alpha(char c) {
    return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
}
static bool is_alnum_u(char c) {
    return is_alpha(c) || (c >= '0' && c <= '9') || c == '_';
}

/* Regex: ^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$, <= 255 bytes */
bool a2h_validate_package_name(const char *pkg) {
    if (!pkg) return false;
    size_t n = a2h_strlen(pkg);
    if (n < 3u || n > A2H_MAX_PKG_LEN) return false;
    if (!is_alpha(pkg[0])) return false;

    size_t i = 1u;
    while (i < n && is_alnum_u(pkg[i])) i++;
    if (i >= n || pkg[i] != '.') return false;

    uint32_t dots = 0;
    while (i < n) {
        if (pkg[i] != '.') return false;
        dots++;
        i++;
        size_t seg_start = i;
        while (i < n && is_alnum_u(pkg[i])) i++;
        if (i == seg_start) return false;
    }
    return dots >= 1u;
}

int a2h_config_validate(const a2h_config_t *cfg, size_t pool_max_bytes,
                        size_t *out_bytes_used, size_t *out_active_count) {
    if (!cfg) return A2H_RC_INVALID;
    if (pool_max_bytes == 0) pool_max_bytes = A2H_DEFAULT_POOL_MAX;
    if (cfg->schema != A2H_SCHEMA_VERSION && cfg->schema != A2H_SCHEMA_V2) return A2H_RC_INVALID;
    if (cfg->revision < 1u) return A2H_RC_INVALID;
    if (cfg->mode > A2H_MODE_WHITELIST) return A2H_RC_INVALID;
    if (cfg->whitelist_count > A2H_MAX_WHITELIST) return A2H_RC_INVALID;
    if (cfg->routes.bt_device_offset_count > A2H_MAX_DEVICE_OFFSETS) return A2H_RC_INVALID;
    if (cfg->routes.usb_device_offset_count > A2H_MAX_DEVICE_OFFSETS) return A2H_RC_INVALID;
    if (cfg->dsp.sink_policy > A2H_SINK_POLICY_INPUT_FF) return A2H_RC_INVALID;
    if (cfg->dsp.gain_scale_milli < A2H_GAIN_MIN_MILLI ||
        cfg->dsp.gain_scale_milli > A2H_GAIN_MAX_MILLI) {
        return A2H_RC_INVALID;
    }
    if (cfg->schema == A2H_SCHEMA_VERSION) {
        if (cfg->routes.bt_latency_offset_ms < 0 || cfg->routes.bt_latency_offset_ms > A2H_BT_DELAY_MAX_MS) {
            return A2H_RC_INVALID;
        }
        if (cfg->routes.usb_latency_offset_ms < 0 || cfg->routes.usb_latency_offset_ms > A2H_USB_DELAY_MAX_MS) {
            return A2H_RC_INVALID;
        }
    }

    size_t bytes_used = 0;
    size_t active_cnt = 0;
    for (uint32_t i = 0; i < cfg->whitelist_count; i++) {
        if (!a2h_validate_package_name(cfg->whitelist[i].package)) {
            return A2H_RC_INVALID;
        }
        for (uint32_t j = 0; j < i; j++) {
            if (a2h_strcmp(cfg->whitelist[i].package, cfg->whitelist[j].package) == 0) {
                return A2H_RC_INVALID;
            }
        }
        if (cfg->whitelist[i].enabled) {
            bytes_used += a2h_strlen(cfg->whitelist[i].package) + 1u;
            active_cnt++;
        }
    }

    if (out_bytes_used)   *out_bytes_used = bytes_used;
    if (out_active_count) *out_active_count = active_cnt;

    if (bytes_used + 1u > pool_max_bytes) {
        return A2H_RC_CAPACITY;
    }
    return A2H_RC_OK;
}

int a2h_config_pack_pool(const a2h_config_t *cfg, uint8_t *buf, size_t buf_cap,
                         size_t *out_bytes_used, size_t *out_active_count) {
    if (!cfg || !buf || buf_cap < 2u) return A2H_RC_INVALID;
    size_t used = 0, active = 0;
    int rc = a2h_config_validate(cfg, buf_cap, &used, &active);
    if (rc != A2H_RC_OK) return rc;

    a2h_memset(buf, 0, buf_cap);
    size_t pos = 0;
    for (uint32_t i = 0; i < cfg->whitelist_count; i++) {
        if (!cfg->whitelist[i].enabled) continue;
        size_t plen = a2h_strlen(cfg->whitelist[i].package);
        if (pos + plen + 2u > buf_cap) return A2H_RC_CAPACITY;
        a2h_memcpy(buf + pos, cfg->whitelist[i].package, plen);
        pos += plen;
        buf[pos++] = '\0';
    }
    buf[pos] = '\0'; /* Double-NUL sentinel */
    if (out_bytes_used)   *out_bytes_used = pos;
    if (out_active_count) *out_active_count = active;
    return A2H_RC_OK;
}

static bool parse_mode_string(const char *s, uint8_t *out) {
    if (a2h_strcmp(s, "off") == 0)       { *out = A2H_MODE_OFF; return true; }
    if (a2h_strcmp(s, "global") == 0)    { *out = A2H_MODE_GLOBAL; return true; }
    if (a2h_strcmp(s, "whitelist") == 0) { *out = A2H_MODE_WHITELIST; return true; }
    return false;
}

static bool parse_sink_policy_string(const char *s, uint8_t *out) {
    if (a2h_strcmp(s, "auto") == 0)     { *out = A2H_SINK_POLICY_AUTO; return true; }
    if (a2h_strcmp(s, "tdm_a2h") == 0)  { *out = A2H_SINK_POLICY_TDM_A2H; return true; }
    if (a2h_strcmp(s, "tdm_pcm") == 0)  { *out = A2H_SINK_POLICY_TDM_PCM; return true; }
    if (a2h_strcmp(s, "input_ff") == 0) { *out = A2H_SINK_POLICY_INPUT_FF; return true; }
    return false;
}

static bool parse_device_offsets_map(a2h_jscan_t *js,
                                     a2h_device_offset_t *arr,
                                     uint32_t *count_out,
                                     int32_t max_ms) {
    if (!a2h_jscan_expect(js, '{')) return false;
    *count_out = 0;
    if (a2h_jscan_expect(js, '}')) return true;
    for (;;) {
        if (*count_out >= A2H_MAX_DEVICE_OFFSETS) return false;
        char dev[A2H_MAX_DEVICE_KEY_LEN + 1];
        size_t dlen = 0;
        if (!a2h_jscan_string(js, dev, sizeof(dev), &dlen) || dlen == 0) return false;
        if (!a2h_jscan_expect(js, ':')) return false;
        int64_t ms = 0;
        if (!a2h_jscan_i64(js, &ms) || ms < 0 || ms > max_ms) return false;
        /* Deduplicate: overwrite existing device key if repeated */
        bool updated = false;
        for (uint32_t i = 0; i < *count_out; i++) {
            if (a2h_strcmp(arr[i].device, dev) == 0) {
                arr[i].offset_ms = (int32_t)ms;
                updated = true;
                break;
            }
        }
        if (!updated) {
            a2h_strlcpy(arr[*count_out].device, dev, sizeof(arr[*count_out].device));
            arr[*count_out].offset_ms = (int32_t)ms;
            (*count_out)++;
        }
        if (a2h_jscan_expect(js, ',')) continue;
        return a2h_jscan_expect(js, '}');
    }
}

static bool parse_routes_object(a2h_jscan_t *js, a2h_routes_cfg_t *r, bool allow_v2_range) {
    if (!a2h_jscan_expect(js, '{')) return false;
    if (a2h_jscan_expect(js, '}')) return true;
    int32_t bt_max  = allow_v2_range ? 1000 : A2H_BT_DELAY_MAX_MS;
    int32_t usb_max = allow_v2_range ? 1000 : A2H_USB_DELAY_MAX_MS;
    for (;;) {
        char rkey[32];
        if (!a2h_jscan_string(js, rkey, sizeof(rkey), NULL)) return false;
        if (!a2h_jscan_expect(js, ':')) return false;
        if (a2h_strcmp(rkey, "speaker") == 0 ||
            a2h_strcmp(rkey, "background") == 0 ||
            a2h_strcmp(rkey, "bluetooth") == 0 ||
            a2h_strcmp(rkey, "usb") == 0) {
            if (!a2h_jscan_expect(js, '{')) return false;
            if (!a2h_jscan_expect(js, '}')) {
                for (;;) {
                    char fkey[48];
                    if (!a2h_jscan_string(js, fkey, sizeof(fkey), NULL)) return false;
                    if (!a2h_jscan_expect(js, ':')) return false;
                    bool bval = false;
                    int64_t ival = 0;
                    if (a2h_strcmp(rkey, "speaker") == 0 && a2h_strcmp(fkey, "enabled") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->speaker_enabled = bval;
                    } else if (a2h_strcmp(rkey, "background") == 0 && a2h_strcmp(fkey, "enabled") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->bg_enabled = bval;
                    } else if (a2h_strcmp(rkey, "background") == 0 && a2h_strcmp(fkey, "keep_on_screen_off") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->bg_keep_on_screen_off = bval;
                    } else if (a2h_strcmp(rkey, "background") == 0 && a2h_strcmp(fkey, "pause_when_silent") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->bg_pause_when_silent = bval;
                    } else if (a2h_strcmp(rkey, "bluetooth") == 0 && a2h_strcmp(fkey, "enabled") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->bt_enabled = bval;
                    } else if (a2h_strcmp(rkey, "bluetooth") == 0 && a2h_strcmp(fkey, "auto_codec_compensation") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->bt_auto_codec_comp = bval;
                    } else if (a2h_strcmp(rkey, "bluetooth") == 0 && a2h_strcmp(fkey, "latency_offset_ms") == 0) {
                        if (!a2h_jscan_i64(js, &ival) || ival < 0 || ival > bt_max) return false;
                        r->bt_latency_offset_ms = (int32_t)ival;
                    } else if (a2h_strcmp(rkey, "bluetooth") == 0 && a2h_strcmp(fkey, "device_offsets") == 0) {
                        if (!parse_device_offsets_map(js, r->bt_device_offsets,
                                                      &r->bt_device_offset_count,
                                                      A2H_BT_DELAY_MAX_MS)) {
                            return false;
                        }
                    } else if (a2h_strcmp(rkey, "usb") == 0 && a2h_strcmp(fkey, "enabled") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->usb_enabled = bval;
                    } else if (a2h_strcmp(rkey, "usb") == 0 && a2h_strcmp(fkey, "preserve_hires_direct") == 0) {
                        if (!a2h_jscan_bool(js, &bval)) return false;
                        r->usb_preserve_hires_direct = bval;
                    } else if (a2h_strcmp(rkey, "usb") == 0 && a2h_strcmp(fkey, "latency_offset_ms") == 0) {
                        if (!a2h_jscan_i64(js, &ival) || ival < 0 || ival > usb_max) return false;
                        r->usb_latency_offset_ms = (int32_t)ival;
                    } else if (a2h_strcmp(rkey, "usb") == 0 && a2h_strcmp(fkey, "device_offsets") == 0) {
                        if (!parse_device_offsets_map(js, r->usb_device_offsets,
                                                      &r->usb_device_offset_count,
                                                      A2H_USB_DELAY_MAX_MS)) {
                            return false;
                        }
                    } else {
                        if (!a2h_jscan_skip_value(js, 1)) return false;
                    }
                    if (a2h_jscan_expect(js, ',')) continue;
                    if (!a2h_jscan_expect(js, '}')) return false;
                    break;
                }
            }
        } else {
            if (!a2h_jscan_skip_value(js, 1)) return false;
        }
        if (a2h_jscan_expect(js, ',')) continue;
        return a2h_jscan_expect(js, '}');
    }
}

static bool parse_dsp_object(a2h_jscan_t *js, a2h_dsp_cfg_t *dsp) {
    if (!a2h_jscan_expect(js, '{')) return false;
    if (a2h_jscan_expect(js, '}')) return true;
    for (;;) {
        char key[32];
        if (!a2h_jscan_string(js, key, sizeof(key), NULL)) return false;
        if (!a2h_jscan_expect(js, ':')) return false;
        if (a2h_strcmp(key, "sink_policy") == 0) {
            char sp[24];
            if (!a2h_jscan_string(js, sp, sizeof(sp), NULL) ||
                !parse_sink_policy_string(sp, &dsp->sink_policy)) {
                return false;
            }
        } else if (a2h_strcmp(key, "follow_media_volume") == 0) {
            if (!a2h_jscan_bool(js, &dsp->follow_media_volume)) return false;
        } else if (a2h_strcmp(key, "gain_scale") == 0) {
            double dv = 0.0;
            if (!a2h_jscan_double(js, &dv)) return false;
            if (dv < 0.249 || dv > 2.001) return false;
            int32_t milli = (int32_t)(dv * 1000.0 + 0.5);
            if (milli < A2H_GAIN_MIN_MILLI || milli > A2H_GAIN_MAX_MILLI) return false;
            dsp->gain_scale_milli = milli;
        } else {
            if (!a2h_jscan_skip_value(js, 1)) return false;
        }
        if (a2h_jscan_expect(js, ',')) continue;
        return a2h_jscan_expect(js, '}');
    }
}

static bool parse_whitelist_array(a2h_jscan_t *js, a2h_config_t *cfg) {
    if (!a2h_jscan_expect(js, '[')) return false;
    cfg->whitelist_count = 0;
    if (a2h_jscan_expect(js, ']')) return true;
    for (;;) {
        if (cfg->whitelist_count >= A2H_MAX_WHITELIST) return false;
        if (!a2h_jscan_expect(js, '{')) return false;
        a2h_whitelist_entry_t *ent = &cfg->whitelist[cfg->whitelist_count];
        a2h_memset(ent, 0, sizeof(*ent));
        bool has_pkg = false, has_en = false;
        if (!a2h_jscan_expect(js, '}')) {
            for (;;) {
                char k[32];
                if (!a2h_jscan_string(js, k, sizeof(k), NULL)) return false;
                if (!a2h_jscan_expect(js, ':')) return false;
                if (a2h_strcmp(k, "package") == 0) {
                    if (!a2h_jscan_string(js, ent->package, sizeof(ent->package), NULL)) return false;
                    has_pkg = true;
                } else if (a2h_strcmp(k, "enabled") == 0) {
                    if (!a2h_jscan_bool(js, &ent->enabled)) return false;
                    has_en = true;
                } else {
                    if (!a2h_jscan_skip_value(js, 1)) return false;
                }
                if (a2h_jscan_expect(js, ',')) continue;
                if (!a2h_jscan_expect(js, '}')) return false;
                break;
            }
        }
        if (!has_pkg || !has_en) return false;
        cfg->whitelist_count++;
        if (a2h_jscan_expect(js, ',')) continue;
        return a2h_jscan_expect(js, ']');
    }
}

int a2h_config_parse_json(const char *json, size_t len, a2h_config_t *out,
                          char *err_buf, size_t err_cap) {
    if (!json || !out || len == 0) {
        if (err_buf) a2h_strlcpy(err_buf, "empty config JSON", err_cap);
        return A2H_RC_INVALID;
    }
    a2h_config_t tmp;
    a2h_memset(&tmp, 0, sizeof(tmp));
    init_default_routes(&tmp.routes);
    init_default_dsp(&tmp.dsp);

    a2h_jscan_t js;
    a2h_jscan_init(&js, json, len);
    if (!a2h_jscan_expect(&js, '{')) {
        if (err_buf) a2h_strlcpy(err_buf, "expected JSON object", err_cap);
        return A2H_RC_INVALID;
    }

    bool has_schema = false, has_rev = false, has_mode = false, has_log = false, has_wl = false;
    if (!a2h_jscan_expect(&js, '}')) {
        for (;;) {
            char key[48];
            if (!a2h_jscan_string(&js, key, sizeof(key), NULL) || !a2h_jscan_expect(&js, ':')) {
                if (err_buf) a2h_strlcpy(err_buf, "malformed JSON key", err_cap);
                return A2H_RC_INVALID;
            }
            if (a2h_strcmp(key, "schema") == 0) {
                uint64_t v = 0;
                if (!a2h_jscan_u64(&js, &v) || (v != A2H_SCHEMA_V2 && v != A2H_SCHEMA_VERSION)) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid schema version (expected 2 or 3)", err_cap);
                    return A2H_RC_INVALID;
                }
                tmp.schema = (uint32_t)v;
                has_schema = true;
            } else if (a2h_strcmp(key, "revision") == 0) {
                if (!a2h_jscan_u64(&js, &tmp.revision) || tmp.revision < 1u) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid revision", err_cap);
                    return A2H_RC_INVALID;
                }
                has_rev = true;
            } else if (a2h_strcmp(key, "mode") == 0) {
                char mstr[24];
                if (!a2h_jscan_string(&js, mstr, sizeof(mstr), NULL) ||
                    !parse_mode_string(mstr, &tmp.mode)) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid mode", err_cap);
                    return A2H_RC_INVALID;
                }
                has_mode = true;
            } else if (a2h_strcmp(key, "logging") == 0) {
                if (!a2h_jscan_bool(&js, &tmp.logging)) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid logging flag", err_cap);
                    return A2H_RC_INVALID;
                }
                has_log = true;
            } else if (a2h_strcmp(key, "whitelist") == 0) {
                if (!parse_whitelist_array(&js, &tmp)) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid whitelist array", err_cap);
                    return A2H_RC_INVALID;
                }
                has_wl = true;
            } else if (a2h_strcmp(key, "routes") == 0) {
                /* Allow v2 range during parse; strict v3 range enforced below if schema == 3 */
                if (!parse_routes_object(&js, &tmp.routes, true)) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid routes object", err_cap);
                    return A2H_RC_INVALID;
                }
            } else if (a2h_strcmp(key, "dsp") == 0) {
                if (!parse_dsp_object(&js, &tmp.dsp)) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid dsp object", err_cap);
                    return A2H_RC_INVALID;
                }
            } else {
                if (!a2h_jscan_skip_value(&js, 1)) {
                    if (err_buf) a2h_strlcpy(err_buf, "invalid unknown value", err_cap);
                    return A2H_RC_INVALID;
                }
            }
            if (a2h_jscan_expect(&js, ',')) continue;
            if (!a2h_jscan_expect(&js, '}')) {
                if (err_buf) a2h_strlcpy(err_buf, "expected closing brace", err_cap);
                return A2H_RC_INVALID;
            }
            break;
        }
    }
    if (!a2h_jscan_eof(&js)) {
        if (err_buf) a2h_strlcpy(err_buf, "trailing garbage after JSON", err_cap);
        return A2H_RC_INVALID;
    }
    if (!has_schema || !has_rev || !has_mode || !has_log || !has_wl) {
        if (err_buf) a2h_strlcpy(err_buf, "missing required config.json fields", err_cap);
        return A2H_RC_INVALID;
    }
    int vrc = a2h_config_validate(&tmp, A2H_DEFAULT_POOL_MAX, NULL, NULL);
    if (vrc != A2H_RC_OK) {
        if (err_buf) {
            a2h_strlcpy(err_buf, vrc == A2H_RC_CAPACITY ? "whitelist exceeds pool capacity"
                                                        : "config validation failed",
                        err_cap);
        }
        return vrc;
    }
    *out = tmp;
    return A2H_RC_OK;
}

int a2h_config_apply_commit_json(const char *json, size_t len,
                                 const a2h_config_t *current,
                                 size_t pool_max_bytes,
                                 a2h_config_t *next_out,
                                 char *err_code, size_t err_code_cap,
                                 char *err_msg, size_t err_msg_cap) {
    if (!json || !current || !next_out || len == 0) {
        if (err_code) a2h_strlcpy(err_code, "invalid_payload", err_code_cap);
        if (err_msg)  a2h_strlcpy(err_msg, "empty commit payload", err_msg_cap);
        return A2H_RC_INVALID;
    }
    if (pool_max_bytes == 0) pool_max_bytes = A2H_DEFAULT_POOL_MAX;

    a2h_config_t next = *current;
    bool has_expected_rev = false;
    uint64_t expected_rev = 0;

    a2h_jscan_t js;
    a2h_jscan_init(&js, json, len);
    if (!a2h_jscan_expect(&js, '{')) {
        if (err_code) a2h_strlcpy(err_code, "invalid_json", err_code_cap);
        if (err_msg)  a2h_strlcpy(err_msg, "commit payload must be a JSON object", err_msg_cap);
        return A2H_RC_INVALID;
    }

    if (!a2h_jscan_expect(&js, '}')) {
        for (;;) {
            char key[48];
            if (!a2h_jscan_string(&js, key, sizeof(key), NULL) || !a2h_jscan_expect(&js, ':')) {
                if (err_code) a2h_strlcpy(err_code, "invalid_json", err_code_cap);
                if (err_msg)  a2h_strlcpy(err_msg, "malformed commit JSON key", err_msg_cap);
                return A2H_RC_INVALID;
            }
            if (a2h_strcmp(key, "expected_revision") == 0) {
                if (!a2h_jscan_u64(&js, &expected_rev)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_field", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "expected_revision must be unsigned integer", err_msg_cap);
                    return A2H_RC_INVALID;
                }
                has_expected_rev = true;
            } else if (a2h_strcmp(key, "schema") == 0) {
                uint64_t v = 0;
                if (!a2h_jscan_u64(&js, &v) || (v != A2H_SCHEMA_V2 && v != A2H_SCHEMA_VERSION)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_schema", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "schema must be 2 or 3", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            } else if (a2h_strcmp(key, "mode") == 0) {
                char mstr[24];
                if (!a2h_jscan_string(&js, mstr, sizeof(mstr), NULL) ||
                    !parse_mode_string(mstr, &next.mode)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_mode", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "mode must be off, global, or whitelist", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            } else if (a2h_strcmp(key, "logging") == 0) {
                if (!a2h_jscan_bool(&js, &next.logging)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_logging", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "logging must be boolean", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            } else if (a2h_strcmp(key, "whitelist") == 0) {
                if (!parse_whitelist_array(&js, &next)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_whitelist", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "whitelist array invalid or exceeds 64 entries", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            } else if (a2h_strcmp(key, "routes") == 0) {
                if (!parse_routes_object(&js, &next.routes, false)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_routes", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "routes object invalid or out of range", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            } else if (a2h_strcmp(key, "dsp") == 0) {
                if (!parse_dsp_object(&js, &next.dsp)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_dsp", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "dsp object invalid or out of range", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            } else if (a2h_strcmp(key, "revision") == 0) {
                uint64_t ignored = 0;
                if (!a2h_jscan_u64(&js, &ignored)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_field", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "revision must be integer", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            } else {
                if (!a2h_jscan_skip_value(&js, 1)) {
                    if (err_code) a2h_strlcpy(err_code, "invalid_json", err_code_cap);
                    if (err_msg)  a2h_strlcpy(err_msg, "invalid value in commit JSON", err_msg_cap);
                    return A2H_RC_INVALID;
                }
            }
            if (a2h_jscan_expect(&js, ',')) continue;
            if (!a2h_jscan_expect(&js, '}')) {
                if (err_code) a2h_strlcpy(err_code, "invalid_json", err_code_cap);
                if (err_msg)  a2h_strlcpy(err_msg, "unterminated commit JSON object", err_msg_cap);
                return A2H_RC_INVALID;
            }
            break;
        }
    }
    if (!a2h_jscan_eof(&js)) {
        if (err_code) a2h_strlcpy(err_code, "invalid_json", err_code_cap);
        if (err_msg)  a2h_strlcpy(err_msg, "trailing characters after commit JSON", err_msg_cap);
        return A2H_RC_INVALID;
    }

    if (has_expected_rev && expected_rev != current->revision) {
        if (err_code) a2h_strlcpy(err_code, "revision_conflict", err_code_cap);
        if (err_msg)  a2h_strlcpy(err_msg, "expected_revision does not match current config revision", err_msg_cap);
        return A2H_RC_CONFLICT;
    }

    next.schema   = A2H_SCHEMA_VERSION;
    next.revision = (current->revision >= 1u) ? (current->revision + 1u) : 1u;

    int vrc = a2h_config_validate(&next, pool_max_bytes, NULL, NULL);
    if (vrc != A2H_RC_OK) {
        if (vrc == A2H_RC_CAPACITY) {
            if (err_code) a2h_strlcpy(err_code, "pool_capacity_exceeded", err_code_cap);
            if (err_msg)  a2h_strlcpy(err_msg, "enabled whitelist exceeds RW pool byte capacity", err_msg_cap);
        } else {
            if (err_code) a2h_strlcpy(err_code, "validation_failed", err_code_cap);
            if (err_msg)  a2h_strlcpy(err_msg, "invalid or duplicate package in whitelist", err_msg_cap);
        }
        return vrc;
    }

    *next_out = next;
    return A2H_RC_OK;
}

static void emit_device_offsets(a2h_jbuf_t *jb, const a2h_device_offset_t *arr, uint32_t count) {
    a2h_jbuf_ch(jb, '{');
    for (uint32_t i = 0; i < count && i < A2H_MAX_DEVICE_OFFSETS; i++) {
        a2h_jbuf_key(jb, arr[i].device, i > 0);
        a2h_jbuf_i64(jb, arr[i].offset_ms);
    }
    a2h_jbuf_ch(jb, '}');
}

void a2h_config_emit_json(const a2h_config_t *cfg, a2h_jbuf_t *jb) {
    if (!cfg || !jb) return;
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "schema", false);   a2h_jbuf_u64(jb, cfg->schema);
    a2h_jbuf_key(jb, "revision", true);  a2h_jbuf_u64(jb, cfg->revision);
    a2h_jbuf_key(jb, "mode", true);      a2h_jbuf_str(jb, a2h_mode_str(cfg->mode));
    a2h_jbuf_key(jb, "logging", true);   a2h_jbuf_bool(jb, cfg->logging);

    a2h_jbuf_key(jb, "whitelist", true);
    a2h_jbuf_ch(jb, '[');
    for (uint32_t i = 0; i < cfg->whitelist_count; i++) {
        if (i > 0) a2h_jbuf_ch(jb, ',');
        a2h_jbuf_ch(jb, '{');
        a2h_jbuf_key(jb, "package", false); a2h_jbuf_str(jb, cfg->whitelist[i].package);
        a2h_jbuf_key(jb, "enabled", true);  a2h_jbuf_bool(jb, cfg->whitelist[i].enabled);
        a2h_jbuf_ch(jb, '}');
    }
    a2h_jbuf_ch(jb, ']');

    a2h_jbuf_key(jb, "routes", true);
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "speaker", false);
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "enabled", false); a2h_jbuf_bool(jb, cfg->routes.speaker_enabled);
    a2h_jbuf_ch(jb, '}');

    a2h_jbuf_key(jb, "background", true);
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "enabled", false);           a2h_jbuf_bool(jb, cfg->routes.bg_enabled);
    a2h_jbuf_key(jb, "keep_on_screen_off", true); a2h_jbuf_bool(jb, cfg->routes.bg_keep_on_screen_off);
    a2h_jbuf_key(jb, "pause_when_silent", true);  a2h_jbuf_bool(jb, cfg->routes.bg_pause_when_silent);
    a2h_jbuf_ch(jb, '}');

    a2h_jbuf_key(jb, "bluetooth", true);
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "enabled", false);                 a2h_jbuf_bool(jb, cfg->routes.bt_enabled);
    a2h_jbuf_key(jb, "auto_codec_compensation", true);  a2h_jbuf_bool(jb, cfg->routes.bt_auto_codec_comp);
    a2h_jbuf_key(jb, "latency_offset_ms", true);        a2h_jbuf_i64(jb, cfg->routes.bt_latency_offset_ms);
    a2h_jbuf_key(jb, "device_offsets", true);           emit_device_offsets(jb, cfg->routes.bt_device_offsets, cfg->routes.bt_device_offset_count);
    a2h_jbuf_ch(jb, '}');

    a2h_jbuf_key(jb, "usb", true);
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "enabled", false);               a2h_jbuf_bool(jb, cfg->routes.usb_enabled);
    a2h_jbuf_key(jb, "preserve_hires_direct", true);  a2h_jbuf_bool(jb, cfg->routes.usb_preserve_hires_direct);
    a2h_jbuf_key(jb, "latency_offset_ms", true);      a2h_jbuf_i64(jb, cfg->routes.usb_latency_offset_ms);
    a2h_jbuf_key(jb, "device_offsets", true);         emit_device_offsets(jb, cfg->routes.usb_device_offsets, cfg->routes.usb_device_offset_count);
    a2h_jbuf_ch(jb, '}');
    a2h_jbuf_ch(jb, '}');

    a2h_jbuf_key(jb, "dsp", true);
    a2h_jbuf_ch(jb, '{');
    a2h_jbuf_key(jb, "sink_policy", false);        a2h_jbuf_str(jb, a2h_sink_policy_str(cfg->dsp.sink_policy));
    a2h_jbuf_key(jb, "follow_media_volume", true); a2h_jbuf_bool(jb, cfg->dsp.follow_media_volume);
    a2h_jbuf_key(jb, "gain_scale", true);          a2h_jbuf_fixed(jb, cfg->dsp.gain_scale_milli, 1000);
    a2h_jbuf_ch(jb, '}');

    a2h_jbuf_ch(jb, '}');
}

int a2h_config_to_json(const a2h_config_t *cfg, char *buf, size_t cap, size_t *out_len) {
    if (!cfg || !buf || cap == 0) return A2H_RC_INVALID;
    a2h_jbuf_t jb;
    a2h_jbuf_init(&jb, buf, cap);
    a2h_config_emit_json(cfg, &jb);
    if (jb.overflow) return A2H_RC_IO;
    if (out_len) *out_len = jb.len;
    return A2H_RC_OK;
}

/* ---- v1.5.9.8 Migration Parsers (Pure & Freestanding-Safe) ---- */
static size_t next_line(const char *text, size_t len, size_t *pos, char *out, size_t cap) {
    if (*pos >= len) return (size_t)-1;
    size_t start = *pos;
    size_t end = start;
    while (end < len && text[end] != '\n') end++;
    *pos = (end < len && text[end] == '\n') ? (end + 1u) : end;
    while (end > start && text[end - 1u] == '\r') end--;
    size_t n = end - start;
    if (n >= cap) n = cap - 1u;
    a2h_memcpy(out, text + start, n);
    out[n] = '\0';
    return n;
}

static bool parse_u64_ascii(const char *s, uint64_t *out) {
    if (!s || !*s) return false;
    uint64_t v = 0;
    for (const char *p = s; *p; p++) {
        if (*p < '0' || *p > '9') return false;
        uint64_t d = (uint64_t)(*p - '0');
        if (v > (UINT64_MAX - d) / 10ULL) return false;
        v = v * 10ULL + d;
    }
    *out = v;
    return true;
}

static bool is_hex64(const char *s) {
    if (a2h_strlen(s) != 64u) return false;
    for (size_t i = 0; i < 64u; i++) {
        char c = s[i];
        if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
            return false;
        }
    }
    return true;
}

static void add_migrated_pkg(a2h_config_t *cfg, const char *pkg, bool enabled) {
    if (!pkg || !*pkg) return;
    if (!a2h_validate_package_name(pkg)) return;
    for (uint32_t i = 0; i < cfg->whitelist_count; i++) {
        if (a2h_strcmp(cfg->whitelist[i].package, pkg) == 0) {
            if (enabled) cfg->whitelist[i].enabled = true;
            return;
        }
    }
    if (cfg->whitelist_count >= A2H_MAX_WHITELIST) return;
    a2h_strlcpy(cfg->whitelist[cfg->whitelist_count].package, pkg,
                sizeof(cfg->whitelist[0].package));
    cfg->whitelist[cfg->whitelist_count].enabled = enabled;
    cfg->whitelist_count++;
}

int a2h_config_migrate_committed_v1(const char *text, size_t len, a2h_config_t *out) {
    if (!text || !out || len == 0) return A2H_RC_INVALID;

    size_t pos = 0;
    char line[320];
    if (next_line(text, len, &pos, line, sizeof(line)) == (size_t)-1) return A2H_RC_INVALID;
    if (a2h_strcmp(line, "A2H_CONFIG 1") != 0 &&
        a2h_strcmp(line, "A2H_CONFIG 2") != 0 &&
        a2h_strcmp(line, "A2H_CONFIG 3") != 0) {
        return A2H_RC_INVALID;
    }

    a2h_config_t cfg;
    a2h_memset(&cfg, 0, sizeof(cfg));
    cfg.schema   = A2H_SCHEMA_VERSION;
    cfg.revision = 1;
    cfg.mode     = A2H_MODE_WHITELIST;
    cfg.logging  = true;
    init_default_routes(&cfg.routes);
    init_default_dsp(&cfg.dsp);

    if (next_line(text, len, &pos, line, sizeof(line)) == (size_t)-1) return A2H_RC_INVALID;
    uint64_t rev = 0;
    if (parse_u64_ascii(line, &rev) && rev >= 1u) cfg.revision = rev;

    if (next_line(text, len, &pos, line, sizeof(line)) == (size_t)-1) return A2H_RC_INVALID;
    if (is_hex64(line)) {
        if (next_line(text, len, &pos, line, sizeof(line)) == (size_t)-1) return A2H_RC_INVALID;
    }

    if (a2h_strcmp(line, "enabled") == 0)       cfg.mode = A2H_MODE_GLOBAL;
    else if (a2h_strcmp(line, "disabled") == 0) cfg.mode = A2H_MODE_WHITELIST;
    else return A2H_RC_INVALID;

    if (next_line(text, len, &pos, line, sizeof(line)) == (size_t)-1) return A2H_RC_INVALID;
    if (next_line(text, len, &pos, line, sizeof(line)) == (size_t)-1) return A2H_RC_INVALID;
    if (next_line(text, len, &pos, line, sizeof(line)) == (size_t)-1) return A2H_RC_INVALID;
    if (a2h_strcmp(line, "enabled") == 0)       cfg.logging = true;
    else if (a2h_strcmp(line, "disabled") == 0) cfg.logging = false;

    while (next_line(text, len, &pos, line, sizeof(line)) != (size_t)-1) {
        if ((line[0] == '0' || line[0] == '1') && line[1] == '|') {
            add_migrated_pkg(&cfg, line + 2, line[0] == '1');
        }
    }

    int vrc = a2h_config_validate(&cfg, A2H_DEFAULT_POOL_MAX, NULL, NULL);
    if (vrc != A2H_RC_OK) return vrc;
    *out = cfg;
    return A2H_RC_OK;
}

static void trim_ws(char *s) {
    size_t n = a2h_strlen(s);
    while (n > 0 && (s[n - 1u] == '\n' || s[n - 1u] == '\r' || s[n - 1u] == ' ' || s[n - 1u] == '\t')) {
        s[--n] = '\0';
    }
}

int a2h_config_migrate_legacy_buffers(const char *state_txt,
                                      const char *packages_txt,
                                      const char *pkg_states_txt,
                                      const char *revision_txt,
                                      const char *log_enabled_txt,
                                      a2h_config_t *out) {
    if (!state_txt || !out) return A2H_RC_INVALID;
    a2h_config_t cfg;
    a2h_config_init_default(&cfg);

    char tmp[64];
    a2h_strlcpy(tmp, state_txt, sizeof(tmp));
    trim_ws(tmp);
    if (a2h_strcmp(tmp, "enabled") == 0 || a2h_strcmp(tmp, "global") == 0) {
        cfg.mode = A2H_MODE_GLOBAL;
    } else if (a2h_strcmp(tmp, "disabled") == 0 || a2h_strcmp(tmp, "whitelist") == 0) {
        cfg.mode = A2H_MODE_WHITELIST;
    } else if (a2h_strcmp(tmp, "off") == 0) {
        cfg.mode = A2H_MODE_OFF;
    } else {
        return A2H_RC_INVALID;
    }

    if (revision_txt) {
        a2h_strlcpy(tmp, revision_txt, sizeof(tmp));
        trim_ws(tmp);
        uint64_t r = 0;
        if (parse_u64_ascii(tmp, &r) && r >= 1u) cfg.revision = r;
    }

    if (log_enabled_txt) {
        a2h_strlcpy(tmp, log_enabled_txt, sizeof(tmp));
        trim_ws(tmp);
        if (a2h_strcmp(tmp, "disabled") == 0 || a2h_strcmp(tmp, "0") == 0 || a2h_strcmp(tmp, "false") == 0) {
            cfg.logging = false;
        } else {
            cfg.logging = true;
        }
    }

    if (packages_txt) {
        cfg.whitelist_count = 0;
        size_t p_pos = 0, p_len = a2h_strlen(packages_txt);
        size_t s_pos = 0, s_len = pkg_states_txt ? a2h_strlen(pkg_states_txt) : 0;
        char pline[320], sline[32];
        while (next_line(packages_txt, p_len, &p_pos, pline, sizeof(pline)) != (size_t)-1) {
            bool en = true;
            if (pkg_states_txt && next_line(pkg_states_txt, s_len, &s_pos, sline, sizeof(sline)) != (size_t)-1) {
                trim_ws(sline);
                en = (a2h_strcmp(sline, "1") == 0);
            }
            trim_ws(pline);
            add_migrated_pkg(&cfg, pline, en);
        }
    }

    int vrc = a2h_config_validate(&cfg, A2H_DEFAULT_POOL_MAX, NULL, NULL);
    if (vrc != A2H_RC_OK) return vrc;
    *out = cfg;
    return A2H_RC_OK;
}

int a2h_config_save_vfs(const a2h_config_fs_t *fs, const a2h_config_t *cfg) {
    if (!fs || !fs->write_atomic || !cfg) return A2H_RC_INVALID;
    char buf[20480];
    size_t len = 0;
    int rc = a2h_config_to_json(cfg, buf, sizeof(buf) - 1u, &len);
    if (rc != A2H_RC_OK) return rc;
    buf[len++] = '\n';
    buf[len]   = '\0';
    return fs->write_atomic(fs->ctx, "config.json", buf, len, 0644);
}

int a2h_config_load_or_migrate_vfs(const a2h_config_fs_t *fs, a2h_config_t *out, bool *migrated) {
    if (!fs || !out) return A2H_RC_INVALID;
    if (migrated) *migrated = false;

    char buf[20480];
    size_t n = 0;

    /* 1. If config.json already exists, parse it; auto-migrate Schema v2 -> v3 losslessly */
    if (fs->file_exists(fs->ctx, "config.json")) {
        if (fs->read_file(fs->ctx, "config.json", buf, sizeof(buf) - 1u, &n) != A2H_RC_OK) {
            return A2H_RC_IO;
        }
        buf[n] = '\0';
        a2h_config_t parsed;
        int prc = a2h_config_parse_json(buf, n, &parsed, NULL, 0);
        if (prc != A2H_RC_OK) return prc;

        if (parsed.schema == A2H_SCHEMA_V2) {
            /* Lossless v2 -> v3 upgrade (CONTRACT_V3_FULL §3.3):
             *  1. Atomically back up raw v2 JSON if backup not yet present.
             *  2. Upgrade schema=3, preserve exact revision (>=1), mode, logging, whitelist[], routes.*.
             *  3. Clamp BT offset 0..500, USB offset 0..200.
             *  4. Save upgraded config.json atomically. */
            if (fs->backup_v2) {
                int brc = fs->backup_v2(fs->ctx, buf, n);
                if (brc != A2H_RC_OK) return brc;
            }
            parsed.schema   = A2H_SCHEMA_VERSION;
            parsed.revision = (parsed.revision >= 1u) ? parsed.revision : 1u;
            parsed.routes.bt_latency_offset_ms =
                a2h_clamp_i32(parsed.routes.bt_latency_offset_ms, 0, A2H_BT_DELAY_MAX_MS);
            parsed.routes.usb_latency_offset_ms =
                a2h_clamp_i32(parsed.routes.usb_latency_offset_ms, 0, A2H_USB_DELAY_MAX_MS);
            int src = a2h_config_save_vfs(fs, &parsed);
            if (src != A2H_RC_OK) return src;
            *out = parsed;
            if (migrated) *migrated = true;
            return A2H_RC_OK;
        }

        *out = parsed;
        return A2H_RC_OK;
    }

    /* 2. Try automatic v1.5.9.8 migration if committed.v1 or state exists */
    bool has_committed = fs->file_exists(fs->ctx, "committed.v1") != 0;
    bool has_state     = fs->file_exists(fs->ctx, "state") != 0;
    bool did_migrate   = false;
    a2h_config_t cfg;

    if (has_committed) {
        if (fs->read_file(fs->ctx, "committed.v1", buf, sizeof(buf) - 1u, &n) == A2H_RC_OK) {
            buf[n] = '\0';
            if (a2h_config_migrate_committed_v1(buf, n, &cfg) == A2H_RC_OK) {
                did_migrate = true;
            }
        }
    }

    if (!did_migrate && has_state) {
        char st_buf[128] = {0}, pk_buf[4096] = {0}, ps_buf[512] = {0}, rv_buf[64] = {0}, lg_buf[64] = {0};
        size_t rn = 0;
        const char *st_p = NULL, *pk_p = NULL, *ps_p = NULL, *rv_p = NULL, *lg_p = NULL;
        if (fs->read_file(fs->ctx, "state", st_buf, sizeof(st_buf) - 1u, &rn) == A2H_RC_OK) {
            st_buf[rn] = '\0'; st_p = st_buf;
        }
        if (fs->read_file(fs->ctx, "packages.txt", pk_buf, sizeof(pk_buf) - 1u, &rn) == A2H_RC_OK) {
            pk_buf[rn] = '\0'; pk_p = pk_buf;
        }
        if (fs->read_file(fs->ctx, "package_states", ps_buf, sizeof(ps_buf) - 1u, &rn) == A2H_RC_OK) {
            ps_buf[rn] = '\0'; ps_p = ps_buf;
        }
        if (fs->read_file(fs->ctx, "revision", rv_buf, sizeof(rv_buf) - 1u, &rn) == A2H_RC_OK) {
            rv_buf[rn] = '\0'; rv_p = rv_buf;
        }
        if (fs->read_file(fs->ctx, "log_enabled", lg_buf, sizeof(lg_buf) - 1u, &rn) == A2H_RC_OK) {
            lg_buf[rn] = '\0'; lg_p = lg_buf;
        }
        if (st_p && a2h_config_migrate_legacy_buffers(st_p, pk_p, ps_p, rv_p, lg_p, &cfg) == A2H_RC_OK) {
            did_migrate = true;
        }
    }

    if (!did_migrate) {
        a2h_config_init_default(&cfg);
    }

    int src = a2h_config_save_vfs(fs, &cfg);
    if (src != A2H_RC_OK) return src;

    if (did_migrate && fs->backup_move) {
        size_t cnt = sizeof(k_v1_legacy_files) / sizeof(k_v1_legacy_files[0]);
        for (size_t i = 0; i < cnt; i++) {
            if (fs->file_exists(fs->ctx, k_v1_legacy_files[i])) {
                (void)fs->backup_move(fs->ctx, k_v1_legacy_files[i]);
            }
        }
    }

    *out = cfg;
    if (migrated) *migrated = did_migrate;
    return A2H_RC_OK;
}

#ifndef A2H_FREESTANDING

int a2h_write_file_atomic(const char *dir_path, const char *file_name,
                          const void *data, size_t len, uint32_t mode) {
    if (!dir_path || !file_name || (!data && len > 0)) return A2H_RC_INVALID;
    int dfd = open(dir_path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (dfd < 0) return A2H_RC_IO;

    struct stat st;
    if (fstatat(dfd, file_name, &st, AT_SYMLINK_NOFOLLOW) == 0 && !S_ISREG(st.st_mode)) {
        close(dfd);
        return A2H_RC_IO;
    }

    static uint32_t seq = 0;
    char tmp[160];
    snprintf(tmp, sizeof(tmp), ".%s.tmp.%ld.%u", file_name, (long)getpid(), ++seq);

    int fd = openat(dfd, tmp, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, (mode_t)mode);
    if (fd < 0) {
        close(dfd);
        return A2H_RC_IO;
    }

    const uint8_t *p = (const uint8_t *)data;
    size_t done = 0;
    int rc = A2H_RC_OK;
    while (done < len) {
        ssize_t w = write(fd, p + done, len - done);
        if (w < 0 && errno == EINTR) continue;
        if (w <= 0) { rc = A2H_RC_IO; break; }
        done += (size_t)w;
    }
    if (rc == A2H_RC_OK && (fchmod(fd, (mode_t)mode) != 0 || fsync(fd) != 0)) {
        rc = A2H_RC_IO;
    }
    if (close(fd) != 0) rc = A2H_RC_IO;
    if (rc == A2H_RC_OK && renameat(dfd, tmp, dfd, file_name) != 0) {
        rc = A2H_RC_IO;
    }
    if (rc != A2H_RC_OK) {
        unlinkat(dfd, tmp, 0);
    } else {
        (void)fsync(dfd);
    }
    close(dfd);
    return rc;
}

static int posix_read_file(void *ctx, const char *name, char *buf, size_t cap, size_t *out_len) {
    const char *dir = (const char *)ctx;
    int dfd = open(dir, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (dfd < 0) return A2H_RC_IO;
    int fd = openat(dfd, name, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    close(dfd);
    if (fd < 0) return A2H_RC_IO;
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size < 0 || (size_t)st.st_size >= cap) {
        close(fd);
        return A2H_RC_IO;
    }
    size_t n = 0;
    while (n < cap - 1u) {
        ssize_t r = read(fd, buf + n, cap - 1u - n);
        if (r < 0 && errno == EINTR) continue;
        if (r < 0) { close(fd); return A2H_RC_IO; }
        if (r == 0) break;
        n += (size_t)r;
    }
    close(fd);
    buf[n] = '\0';
    if (out_len) *out_len = n;
    return A2H_RC_OK;
}

static int posix_write_atomic(void *ctx, const char *name, const char *data, size_t len, uint32_t mode) {
    return a2h_write_file_atomic((const char *)ctx, name, data, len, mode);
}

static int posix_file_exists(void *ctx, const char *name) {
    const char *dir = (const char *)ctx;
    int dfd = open(dir, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (dfd < 0) return 0;
    struct stat st;
    int ok = (fstatat(dfd, name, &st, AT_SYMLINK_NOFOLLOW) == 0 && S_ISREG(st.st_mode)) ? 1 : 0;
    close(dfd);
    return ok;
}

static int posix_backup_move(void *ctx, const char *name) {
    const char *dir = (const char *)ctx;
    int dfd = open(dir, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (dfd < 0) return A2H_RC_IO;
    if (mkdirat(dfd, ".v1_backup", 0700) != 0 && errno != EEXIST) {
        close(dfd);
        return A2H_RC_IO;
    }
    int bfd = openat(dfd, ".v1_backup", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (bfd < 0) {
        close(dfd);
        return A2H_RC_IO;
    }
    int r = renameat(dfd, name, bfd, name);
    (void)fsync(bfd);
    (void)fsync(dfd);
    close(bfd);
    close(dfd);
    return (r == 0) ? A2H_RC_OK : A2H_RC_IO;
}

static int posix_backup_v2(void *ctx, const char *data, size_t len) {
    const char *dir = (const char *)ctx;
    char bdir[320];
    snprintf(bdir, sizeof(bdir), "%s/.v2_backup", dir);

    int dfd = open(dir, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (dfd < 0) return A2H_RC_IO;
    if (mkdirat(dfd, ".v2_backup", 0700) != 0 && errno != EEXIST) {
        close(dfd);
        return A2H_RC_IO;
    }
    struct stat st;
    bool has_bak_dir_file = (fstatat(dfd, ".v2_backup/config.json", &st, AT_SYMLINK_NOFOLLOW) == 0);
    bool has_bak_flat     = (fstatat(dfd, "config.v2.bak.json", &st, AT_SYMLINK_NOFOLLOW) == 0);
    close(dfd);

    if (!has_bak_dir_file) {
        int rc = a2h_write_file_atomic(bdir, "config.json", data, len, 0644);
        if (rc != A2H_RC_OK) return rc;
    }
    if (!has_bak_flat) {
        int rc = a2h_write_file_atomic(dir, "config.v2.bak.json", data, len, 0644);
        if (rc != A2H_RC_OK) return rc;
    }
    return A2H_RC_OK;
}

int a2h_config_load_or_migrate(const char *config_dir, a2h_config_t *out, bool *migrated) {
    if (!config_dir || !out) return A2H_RC_INVALID;
    (void)mkdir(config_dir, 0755);
    a2h_config_fs_t fs = {
        .ctx          = (void *)config_dir,
        .read_file    = posix_read_file,
        .write_atomic = posix_write_atomic,
        .file_exists  = posix_file_exists,
        .backup_move  = posix_backup_move,
        .backup_v2    = posix_backup_v2
    };
    return a2h_config_load_or_migrate_vfs(&fs, out, migrated);
}

int a2h_config_save_atomic(const char *config_dir, const a2h_config_t *cfg) {
    if (!config_dir || !cfg) return A2H_RC_INVALID;
    (void)mkdir(config_dir, 0755);
    a2h_config_fs_t fs = {
        .ctx          = (void *)config_dir,
        .read_file    = posix_read_file,
        .write_atomic = posix_write_atomic,
        .file_exists  = posix_file_exists,
        .backup_move  = posix_backup_move,
        .backup_v2    = posix_backup_v2
    };
    return a2h_config_save_vfs(&fs, cfg);
}

#endif /* !A2H_FREESTANDING */
