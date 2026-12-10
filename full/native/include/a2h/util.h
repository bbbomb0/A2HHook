/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_UTIL_H
#define A2H_UTIL_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifndef A2H_FREESTANDING
#include <string.h>

static inline void *a2h_memcpy(void *dst, const void *src, size_t n) {
    return n ? memcpy(dst, src, n) : dst;
}

static inline void *a2h_memset(void *dst, int v, size_t n) {
    return n ? memset(dst, v, n) : dst;
}

static inline int a2h_memcmp(const void *a, const void *b, size_t n) {
    return n ? memcmp(a, b, n) : 0;
}

static inline size_t a2h_strlen(const char *s) {
    return s ? strlen(s) : 0u;
}

static inline int a2h_strcmp(const char *a, const char *b) {
    return strcmp(a, b);
}

static inline int a2h_strncmp(const char *a, const char *b, size_t n) {
    return strncmp(a, b, n);
}
#else
static inline void *a2h_memcpy(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    for (size_t i = 0; i < n; i++) d[i] = s[i];
    return dst;
}

static inline void *a2h_memset(void *dst, int v, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    for (size_t i = 0; i < n; i++) d[i] = (uint8_t)v;
    return dst;
}

static inline int a2h_memcmp(const void *a, const void *b, size_t n) {
    const uint8_t *pa = (const uint8_t *)a;
    const uint8_t *pb = (const uint8_t *)b;
    for (size_t i = 0; i < n; i++) {
        if (pa[i] != pb[i]) return (int)pa[i] - (int)pb[i];
    }
    return 0;
}

static inline size_t a2h_strlen(const char *s) {
    size_t n = 0;
    while (s && s[n]) n++;
    return n;
}

static inline int a2h_strcmp(const char *a, const char *b) {
    while (*a && *a == *b) { a++; b++; }
    return (int)(unsigned char)*a - (int)(unsigned char)*b;
}

static inline int a2h_strncmp(const char *a, const char *b, size_t n) {
    for (size_t i = 0; i < n; i++) {
        if (a[i] != b[i] || a[i] == '\0')
            return (int)(unsigned char)a[i] - (int)(unsigned char)b[i];
    }
    return 0;
}
#endif

static inline unsigned char a2h_tolower_ascii(unsigned char c) {
    return (c >= 'A' && c <= 'Z') ? (unsigned char)(c + ('a' - 'A')) : c;
}

static inline int a2h_strcasecmp(const char *a, const char *b) {
    if (!a) a = "";
    if (!b) b = "";
    while (*a && *b) {
        unsigned char ca = a2h_tolower_ascii((unsigned char)*a);
        unsigned char cb = a2h_tolower_ascii((unsigned char)*b);
        if (ca != cb) return (int)ca - (int)cb;
        a++;
        b++;
    }
    return (int)a2h_tolower_ascii((unsigned char)*a) - (int)a2h_tolower_ascii((unsigned char)*b);
}

static inline size_t a2h_strlcpy(char *dst, const char *src, size_t cap) {
    size_t slen = a2h_strlen(src);
    if (cap == 0) return slen;
    size_t copy = (slen < cap - 1u) ? slen : (cap - 1u);
    if (copy > 0) a2h_memcpy(dst, src, copy);
    dst[copy] = '\0';
    return slen;
}

static inline uint16_t a2h_rd16_le(const uint8_t *p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static inline uint32_t a2h_rd32_le(const uint8_t *p) {
    return (uint32_t)p[0]
         | ((uint32_t)p[1] << 8)
         | ((uint32_t)p[2] << 16)
         | ((uint32_t)p[3] << 24);
}

static inline uint64_t a2h_rd64_le(const uint8_t *p) {
    return (uint64_t)a2h_rd32_le(p) | ((uint64_t)a2h_rd32_le(p + 4) << 32);
}

static inline void a2h_wr32_le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xffu);
    p[1] = (uint8_t)((v >> 8) & 0xffu);
    p[2] = (uint8_t)((v >> 16) & 0xffu);
    p[3] = (uint8_t)((v >> 24) & 0xffu);
}

static inline uint64_t a2h_align_up(uint64_t v, uint64_t align) {
    if (align == 0) return v;
    return (v + align - 1u) & ~(align - 1u);
}

static inline int64_t a2h_sext(uint64_t val, unsigned bits) {
    uint64_t mask = 1ULL << (bits - 1u);
    return (int64_t)((val ^ mask) - mask);
}

static inline int32_t a2h_clamp_i32(int32_t v, int32_t lo, int32_t hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

static inline float a2h_clamp_f32(float v, float lo, float hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

static inline int16_t a2h_clamp_i16_round(float x) {
    if (x >= 32767.0f) return 32767;
    if (x <= -32768.0f) return -32768;
    return (int16_t)(x >= 0.0f ? (x + 0.5f) : (x - 0.5f));
}

#if !defined(A2H_FREESTANDING) && defined(__linux__)
#include <time.h>

static inline uint64_t a2h_monotonic_ns(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0u;
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static inline uint64_t a2h_monotonic_ms(void) {
    return a2h_monotonic_ns() / 1000000ULL;
}
#endif

#endif /* A2H_UTIL_H */
