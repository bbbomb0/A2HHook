/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_JSON_H
#define A2H_JSON_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef struct {
    char  *buf;
    size_t cap;
    size_t len;
    bool   overflow;
} a2h_jbuf_t;

void a2h_jbuf_init(a2h_jbuf_t *jb, char *buf, size_t cap);
void a2h_jbuf_raw(a2h_jbuf_t *jb, const char *s);
void a2h_jbuf_ch(a2h_jbuf_t *jb, char c);
void a2h_jbuf_str(a2h_jbuf_t *jb, const char *s);
void a2h_jbuf_key(a2h_jbuf_t *jb, const char *key, bool comma);
void a2h_jbuf_bool(a2h_jbuf_t *jb, bool v);
void a2h_jbuf_i64(a2h_jbuf_t *jb, int64_t v);
void a2h_jbuf_u64(a2h_jbuf_t *jb, uint64_t v);
void a2h_jbuf_hex_u64(a2h_jbuf_t *jb, uint64_t v);
void a2h_jbuf_fixed(a2h_jbuf_t *jb, int64_t scaled, int32_t scale); /* e.g. scale=1000: 1000->1.0, 1250->1.25 */
void a2h_jbuf_double(a2h_jbuf_t *jb, double v, int decimals);

/* Minimal strict JSON scanner (zero heap allocation, freestanding-safe) */
typedef struct {
    const char *src;
    size_t      len;
    size_t      pos;
} a2h_jscan_t;

void a2h_jscan_init(a2h_jscan_t *js, const char *src, size_t len);
void a2h_jscan_ws(a2h_jscan_t *js);
bool a2h_jscan_eof(a2h_jscan_t *js);
bool a2h_jscan_expect(a2h_jscan_t *js, char c);
bool a2h_jscan_peek(a2h_jscan_t *js, char *out);
bool a2h_jscan_string(a2h_jscan_t *js, char *out, size_t cap, size_t *out_len);
bool a2h_jscan_bool(a2h_jscan_t *js, bool *out);
bool a2h_jscan_i64(a2h_jscan_t *js, int64_t *out);
bool a2h_jscan_u64(a2h_jscan_t *js, uint64_t *out);
bool a2h_jscan_double(a2h_jscan_t *js, double *out);
bool a2h_jscan_null(a2h_jscan_t *js);
bool a2h_jscan_skip_value(a2h_jscan_t *js, int depth);
bool a2h_jscan_capture_raw(a2h_jscan_t *js, const char **out_ptr, size_t *out_len);

#endif /* A2H_JSON_H */
