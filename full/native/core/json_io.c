/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/json.h"
#include "a2h/util.h"

/* ---- JSON Builder ---- */
void a2h_jbuf_init(a2h_jbuf_t *jb, char *buf, size_t cap) {
    jb->buf = buf;
    jb->cap = cap;
    jb->len = 0;
    jb->overflow = (buf == NULL || cap == 0);
    if (!jb->overflow) jb->buf[0] = '\0';
}

void a2h_jbuf_ch(a2h_jbuf_t *jb, char c) {
    if (jb->overflow) return;
    if (jb->len + 1u >= jb->cap) {
        jb->overflow = true;
        return;
    }
    jb->buf[jb->len++] = c;
    jb->buf[jb->len] = '\0';
}

void a2h_jbuf_raw(a2h_jbuf_t *jb, const char *s) {
    if (!s || jb->overflow) return;
    size_t n = a2h_strlen(s);
    if (n == 0) return;
    if (n >= jb->cap - jb->len) {
        jb->overflow = true;
        return;
    }
    a2h_memcpy(jb->buf + jb->len, s, n);
    jb->len += n;
    jb->buf[jb->len] = '\0';
}

void a2h_jbuf_str(a2h_jbuf_t *jb, const char *s) {
    static const char hex[] = "0123456789abcdef";
    a2h_jbuf_ch(jb, '"');
    if (s) {
        for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
            unsigned char c = *p;
            switch (c) {
                case '"':  a2h_jbuf_raw(jb, "\\\""); break;
                case '\\': a2h_jbuf_raw(jb, "\\\\"); break;
                case '\b': a2h_jbuf_raw(jb, "\\b"); break;
                case '\f': a2h_jbuf_raw(jb, "\\f"); break;
                case '\n': a2h_jbuf_raw(jb, "\\n"); break;
                case '\r': a2h_jbuf_raw(jb, "\\r"); break;
                case '\t': a2h_jbuf_raw(jb, "\\t"); break;
                default:
                    if (c < 0x20u) {
                        char esc[7] = { '\\', 'u', '0', '0', hex[c >> 4], hex[c & 0xfu], '\0' };
                        a2h_jbuf_raw(jb, esc);
                    } else {
                        a2h_jbuf_ch(jb, (char)c);
                    }
                    break;
            }
        }
    }
    a2h_jbuf_ch(jb, '"');
}

void a2h_jbuf_key(a2h_jbuf_t *jb, const char *key, bool comma) {
    if (comma) a2h_jbuf_ch(jb, ',');
    a2h_jbuf_str(jb, key);
    a2h_jbuf_ch(jb, ':');
}

void a2h_jbuf_bool(a2h_jbuf_t *jb, bool v) {
    a2h_jbuf_raw(jb, v ? "true" : "false");
}

void a2h_jbuf_u64(a2h_jbuf_t *jb, uint64_t v) {
    char tmp[32];
    size_t n = 0;
    if (v == 0) {
        a2h_jbuf_ch(jb, '0');
        return;
    }
    while (v > 0 && n < sizeof(tmp)) {
        tmp[n++] = (char)('0' + (v % 10u));
        v /= 10u;
    }
    while (n > 0) a2h_jbuf_ch(jb, tmp[--n]);
}

void a2h_jbuf_i64(a2h_jbuf_t *jb, int64_t v) {
    if (v < 0) {
        a2h_jbuf_ch(jb, '-');
        uint64_t uv = (uint64_t)(-(v + 1)) + 1ULL;
        a2h_jbuf_u64(jb, uv);
    } else {
        a2h_jbuf_u64(jb, (uint64_t)v);
    }
}

void a2h_jbuf_hex_u64(a2h_jbuf_t *jb, uint64_t v) {
    static const char hex[] = "0123456789abcdef";
    char tmp[20];
    size_t n = 0;
    a2h_jbuf_raw(jb, "\"0x");
    if (v == 0) {
        a2h_jbuf_ch(jb, '0');
    } else {
        while (v > 0 && n < sizeof(tmp)) {
            tmp[n++] = hex[v & 0xfu];
            v >>= 4;
        }
        while (n > 0) a2h_jbuf_ch(jb, tmp[--n]);
    }
    a2h_jbuf_ch(jb, '"');
}

void a2h_jbuf_fixed(a2h_jbuf_t *jb, int64_t scaled, int32_t scale) {
    if (scale <= 1) {
        a2h_jbuf_i64(jb, scaled);
        return;
    }
    if (scaled < 0) {
        a2h_jbuf_ch(jb, '-');
        scaled = -scaled;
    }
    uint64_t us = (uint64_t)scaled;
    uint64_t div = (uint64_t)scale;
    uint64_t whole = us / div;
    uint64_t frac  = us % div;
    a2h_jbuf_u64(jb, whole);
    a2h_jbuf_ch(jb, '.');

    /* Determine width from scale (10 -> 1, 100 -> 2, 1000 -> 3) */
    char fbuf[12];
    int digits = 0;
    uint64_t s = div;
    while (s > 1u && digits < 9) {
        s /= 10u;
        digits++;
    }
    if (digits == 0) digits = 1;
    for (int i = digits - 1; i >= 0; i--) {
        fbuf[i] = (char)('0' + (frac % 10u));
        frac /= 10u;
    }
    /* Trim trailing zeros down to at least 1 fractional digit (e.g. 1.0, 1.25) */
    int emit = digits;
    while (emit > 1 && fbuf[emit - 1] == '0') emit--;
    for (int i = 0; i < emit; i++) {
        a2h_jbuf_ch(jb, fbuf[i]);
    }
}

void a2h_jbuf_double(a2h_jbuf_t *jb, double v, int decimals) {
    if (v != v) { /* NaN guard */
        a2h_jbuf_raw(jb, "0.0");
        return;
    }
    if (v > 1e12 || v < -1e12) {
        a2h_jbuf_raw(jb, "0.0");
        return;
    }
    if (decimals < 1) decimals = 1;
    if (decimals > 3) decimals = 3;
    int32_t scale = 10;
    if (decimals == 2) scale = 100;
    else if (decimals == 3) scale = 1000;
    double scaled_d = v * (double)scale;
    int64_t rounded = (scaled_d >= 0.0) ? (int64_t)(scaled_d + 0.5) : (int64_t)(scaled_d - 0.5);
    a2h_jbuf_fixed(jb, rounded, scale);
}

/* ---- Strict Zero-Malloc JSON Scanner ---- */
void a2h_jscan_init(a2h_jscan_t *js, const char *src, size_t len) {
    js->src = src;
    js->len = len;
    js->pos = 0;
}

void a2h_jscan_ws(a2h_jscan_t *js) {
    while (js->pos < js->len) {
        char c = js->src[js->pos];
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n') js->pos++;
        else break;
    }
}

bool a2h_jscan_eof(a2h_jscan_t *js) {
    a2h_jscan_ws(js);
    return js->pos >= js->len;
}

bool a2h_jscan_peek(a2h_jscan_t *js, char *out) {
    a2h_jscan_ws(js);
    if (js->pos >= js->len) return false;
    *out = js->src[js->pos];
    return true;
}

bool a2h_jscan_expect(a2h_jscan_t *js, char c) {
    a2h_jscan_ws(js);
    if (js->pos >= js->len || js->src[js->pos] != c) return false;
    js->pos++;
    return true;
}

static int hex_val(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

bool a2h_jscan_string(a2h_jscan_t *js, char *out, size_t cap, size_t *out_len) {
    if (!a2h_jscan_expect(js, '"')) return false;
    size_t n = 0;
    while (js->pos < js->len) {
        unsigned char c = (unsigned char)js->src[js->pos++];
        if (c == '"') {
            if (out && cap > 0) {
                if (n >= cap) return false;
                out[n] = '\0';
            }
            if (out_len) *out_len = n;
            return true;
        }
        if (c < 0x20u) return false; /* unescaped control char invalid in JSON */
        if (c == '\\') {
            if (js->pos >= js->len) return false;
            char esc = js->src[js->pos++];
            char decoded = 0;
            switch (esc) {
                case '"':  decoded = '"'; break;
                case '\\': decoded = '\\'; break;
                case '/':  decoded = '/'; break;
                case 'b':  decoded = '\b'; break;
                case 'f':  decoded = '\f'; break;
                case 'n':  decoded = '\n'; break;
                case 'r':  decoded = '\r'; break;
                case 't':  decoded = '\t'; break;
                case 'u': {
                    if (js->pos + 4u > js->len) return false;
                    int h0 = hex_val(js->src[js->pos]);
                    int h1 = hex_val(js->src[js->pos + 1u]);
                    int h2 = hex_val(js->src[js->pos + 2u]);
                    int h3 = hex_val(js->src[js->pos + 3u]);
                    if (h0 < 0 || h1 < 0 || h2 < 0 || h3 < 0) return false;
                    js->pos += 4u;
                    uint32_t cp = (uint32_t)((h0 << 12) | (h1 << 8) | (h2 << 4) | h3);
                    if (cp < 0x80u) {
                        decoded = (char)cp;
                    } else if (cp < 0x800u) {
                        if (out) {
                            if (n + 2u >= cap) return false;
                            out[n] = (char)(0xc0u | (cp >> 6));
                            out[n + 1u] = (char)(0x80u | (cp & 0x3fu));
                        }
                        n += 2u;
                        continue;
                    } else {
                        if (out) {
                            if (n + 3u >= cap) return false;
                            out[n] = (char)(0xe0u | (cp >> 12));
                            out[n + 1u] = (char)(0x80u | ((cp >> 6) & 0x3fu));
                            out[n + 2u] = (char)(0x80u | (cp & 0x3fu));
                        }
                        n += 3u;
                        continue;
                    }
                    break;
                }
                default: return false;
            }
            if (out) {
                if (n + 1u >= cap) return false;
                out[n] = decoded;
            }
            n++;
        } else {
            if (out) {
                if (n + 1u >= cap) return false;
                out[n] = (char)c;
            }
            n++;
        }
    }
    return false;
}

bool a2h_jscan_bool(a2h_jscan_t *js, bool *out) {
    a2h_jscan_ws(js);
    if (js->pos + 4u <= js->len && a2h_memcmp(js->src + js->pos, "true", 4u) == 0) {
        js->pos += 4u;
        if (out) *out = true;
        return true;
    }
    if (js->pos + 5u <= js->len && a2h_memcmp(js->src + js->pos, "false", 5u) == 0) {
        js->pos += 5u;
        if (out) *out = false;
        return true;
    }
    return false;
}

bool a2h_jscan_null(a2h_jscan_t *js) {
    a2h_jscan_ws(js);
    if (js->pos + 4u <= js->len && a2h_memcmp(js->src + js->pos, "null", 4u) == 0) {
        js->pos += 4u;
        return true;
    }
    return false;
}

bool a2h_jscan_u64(a2h_jscan_t *js, uint64_t *out) {
    a2h_jscan_ws(js);
    if (js->pos >= js->len) return false;
    char c = js->src[js->pos];
    if (c < '0' || c > '9') return false;
    uint64_t val = 0;
    size_t start = js->pos;
    if (c == '0') {
        js->pos++;
        if (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') return false;
    } else {
        while (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') {
            uint64_t d = (uint64_t)(js->src[js->pos] - '0');
            if (val > (UINT64_MAX - d) / 10ULL) return false;
            val = val * 10ULL + d;
            js->pos++;
        }
    }
    if (js->pos == start) return false;
    /* Reject fractional/exponent numbers for integer fields */
    if (js->pos < js->len && (js->src[js->pos] == '.' || js->src[js->pos] == 'e' || js->src[js->pos] == 'E')) {
        return false;
    }
    if (out) *out = val;
    return true;
}

bool a2h_jscan_i64(a2h_jscan_t *js, int64_t *out) {
    a2h_jscan_ws(js);
    if (js->pos >= js->len) return false;
    bool neg = false;
    if (js->src[js->pos] == '-') {
        neg = true;
        js->pos++;
    }
    uint64_t uv = 0;
    if (!a2h_jscan_u64(js, &uv)) return false;
    if (neg) {
        if (uv > (uint64_t)INT64_MAX + 1ULL) return false;
        if (out) *out = (uv == (uint64_t)INT64_MAX + 1ULL) ? INT64_MIN : -(int64_t)uv;
    } else {
        if (uv > (uint64_t)INT64_MAX) return false;
        if (out) *out = (int64_t)uv;
    }
    return true;
}

bool a2h_jscan_double(a2h_jscan_t *js, double *out) {
    a2h_jscan_ws(js);
    if (js->pos >= js->len) return false;
    bool neg = false;
    if (js->src[js->pos] == '-') {
        neg = true;
        js->pos++;
    }
    if (js->pos >= js->len || js->src[js->pos] < '0' || js->src[js->pos] > '9') return false;
    double val = 0.0;
    if (js->src[js->pos] == '0') {
        js->pos++;
        if (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') return false;
    } else {
        while (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') {
            val = val * 10.0 + (double)(js->src[js->pos] - '0');
            js->pos++;
        }
    }
    if (js->pos < js->len && js->src[js->pos] == '.') {
        js->pos++;
        if (js->pos >= js->len || js->src[js->pos] < '0' || js->src[js->pos] > '9') return false;
        double place = 0.1;
        while (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') {
            val += (double)(js->src[js->pos] - '0') * place;
            place *= 0.1;
            js->pos++;
        }
    }
    if (js->pos < js->len && (js->src[js->pos] == 'e' || js->src[js->pos] == 'E')) {
        js->pos++;
        bool eneg = false;
        if (js->pos < js->len && (js->src[js->pos] == '+' || js->src[js->pos] == '-')) {
            eneg = (js->src[js->pos] == '-');
            js->pos++;
        }
        if (js->pos >= js->len || js->src[js->pos] < '0' || js->src[js->pos] > '9') return false;
        int exp = 0;
        while (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') {
            if (exp < 100) exp = exp * 10 + (js->src[js->pos] - '0');
            js->pos++;
        }
        for (int i = 0; i < exp; i++) {
            val = eneg ? (val * 0.1) : (val * 10.0);
        }
    }
    if (out) *out = neg ? -val : val;
    return true;
}

static bool skip_number(a2h_jscan_t *js) {
    a2h_jscan_ws(js);
    size_t start = js->pos;
    if (js->pos < js->len && js->src[js->pos] == '-') js->pos++;
    if (js->pos >= js->len || js->src[js->pos] < '0' || js->src[js->pos] > '9') return false;
    while (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') js->pos++;
    if (js->pos < js->len && js->src[js->pos] == '.') {
        js->pos++;
        if (js->pos >= js->len || js->src[js->pos] < '0' || js->src[js->pos] > '9') return false;
        while (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') js->pos++;
    }
    if (js->pos < js->len && (js->src[js->pos] == 'e' || js->src[js->pos] == 'E')) {
        js->pos++;
        if (js->pos < js->len && (js->src[js->pos] == '+' || js->src[js->pos] == '-')) js->pos++;
        if (js->pos >= js->len || js->src[js->pos] < '0' || js->src[js->pos] > '9') return false;
        while (js->pos < js->len && js->src[js->pos] >= '0' && js->src[js->pos] <= '9') js->pos++;
    }
    return js->pos > start;
}

bool a2h_jscan_skip_value(a2h_jscan_t *js, int depth) {
    if (depth > 16) return false;
    char c = 0;
    if (!a2h_jscan_peek(js, &c)) return false;
    if (c == '"') return a2h_jscan_string(js, NULL, 0, NULL);
    if (c == 't' || c == 'f') return a2h_jscan_bool(js, NULL);
    if (c == 'n') return a2h_jscan_null(js);
    if (c == '-' || (c >= '0' && c <= '9')) return skip_number(js);
    if (c == '[') {
        js->pos++;
        if (a2h_jscan_expect(js, ']')) return true;
        for (;;) {
            if (!a2h_jscan_skip_value(js, depth + 1)) return false;
            if (a2h_jscan_expect(js, ',')) continue;
            return a2h_jscan_expect(js, ']');
        }
    }
    if (c == '{') {
        js->pos++;
        if (a2h_jscan_expect(js, '}')) return true;
        for (;;) {
            if (!a2h_jscan_string(js, NULL, 0, NULL)) return false;
            if (!a2h_jscan_expect(js, ':')) return false;
            if (!a2h_jscan_skip_value(js, depth + 1)) return false;
            if (a2h_jscan_expect(js, ',')) continue;
            return a2h_jscan_expect(js, '}');
        }
    }
    return false;
}

bool a2h_jscan_capture_raw(a2h_jscan_t *js, const char **out_ptr, size_t *out_len) {
    a2h_jscan_ws(js);
    size_t start = js->pos;
    if (!a2h_jscan_skip_value(js, 0)) return false;
    if (out_ptr) *out_ptr = js->src + start;
    if (out_len) *out_len = js->pos - start;
    return true;
}
