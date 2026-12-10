/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_LRA_F0_H
#define A2H_LRA_F0_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifndef A2H_LRA_F0_MIN_HZ
#define A2H_LRA_F0_MIN_HZ     50.0
#endif
#ifndef A2H_LRA_F0_MAX_HZ
#define A2H_LRA_F0_MAX_HZ     300.0
#endif
#ifndef A2H_LRA_F0_DEFAULT_HZ
#define A2H_LRA_F0_DEFAULT_HZ 150.0
#endif

static inline bool a2h_decode_f0_q9_14_inline(const char *hex_str, double *out_hz) {
    if (!out_hz) return false;
    *out_hz = A2H_LRA_F0_DEFAULT_HZ;
    if (!hex_str) return false;

    const char *p = hex_str;
    while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
    if (p[0] == '0' && (p[1] == 'x' || p[1] == 'X')) p += 2;

    uint64_t val = 0;
    uint32_t digits = 0;
    while (*p != '\0') {
        char c = *p;
        uint32_t d;
        if (c >= '0' && c <= '9') d = (uint32_t)(c - '0');
        else if (c >= 'a' && c <= 'f') d = 10u + (uint32_t)(c - 'a');
        else if (c >= 'A' && c <= 'F') d = 10u + (uint32_t)(c - 'A');
        else if (c == '\r' || c == '\n' || c == ' ' || c == '\t') break;
        else return false;
        if (digits >= 8u) return false;
        val = (val << 4) | d;
        digits++;
        p++;
    }
    if (digits == 0u || val == 0u) return false;

    double hz = (double)val / 16384.0;
    if (hz < A2H_LRA_F0_MIN_HZ || hz > A2H_LRA_F0_MAX_HZ) {
        return false;
    }
    *out_hz = hz;
    return true;
}

#if !defined(A2H_FREESTANDING) && defined(__linux__)
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

static inline bool a2h_parse_lra_f0_file(const char *path, double *out_hz) {
    if (!path || !path[0] || !out_hz) return false;
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    char buf[64];
    ssize_t n = read(fd, buf, sizeof(buf) - 1u);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';

    if (a2h_decode_f0_q9_14_inline(buf, out_hz)) {
        return true;
    }

    const char *p = buf;
    while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
    if (!*p) return false;
    char *end = NULL;
    unsigned long long raw = strtoull(p, &end, 10);
    if (end && end != p && raw >= 50ULL && raw <= 300ULL) {
        *out_hz = (double)raw;
        return true;
    }
    return false;
}

static inline double a2h_read_lra_f0_hz_uncached(void) {
    double hz = A2H_LRA_F0_DEFAULT_HZ;
#ifdef __ANDROID__
    char prop_path[PROP_VALUE_MAX] = {0};
    if (__system_property_get("ro.odm.mm.vibrator.cs_sys_f0_path", prop_path) > 0 && prop_path[0] != '\0') {
        if (prop_path[0] == '/') {
            if (a2h_parse_lra_f0_file(prop_path, &hz)) return hz;
        } else {
            char abs_path[PROP_VALUE_MAX + 4];
            snprintf(abs_path, sizeof(abs_path), "/%s", prop_path);
            if (a2h_parse_lra_f0_file(abs_path, &hz)) return hz;
        }
    }
#endif
    static const char *const k_candidates[] = {
        "/sys/bus/i2c/drivers/cs40l26/1-0043/input/input3/calibration/f0_stored",
        "/sys/bus/i2c/devices/1-0043/input/input3/calibration/f0_stored",
        "/sys/devices/platform/soc/13930000.i2c/i2c-1/1-0043/input/input3/calibration/f0_stored",
        "/sys/bus/i2c/devices/1-0043/input/input2/calibration/f0_stored",
        "/sys/bus/i2c/devices/1-0043/input/input4/calibration/f0_stored",
        "/sys/bus/i2c/devices/1-0043/input/input1/calibration/f0_stored",
        "/sys/bus/i2c/devices/1-0043/input/input0/calibration/f0_stored",
        "/sys/class/input/input3/calibration/f0_stored"
    };
    for (size_t i = 0; i < sizeof(k_candidates) / sizeof(k_candidates[0]); i++) {
        if (a2h_parse_lra_f0_file(k_candidates[i], &hz)) return hz;
    }
    return A2H_LRA_F0_DEFAULT_HZ;
}
#endif

#endif /* A2H_LRA_F0_H */
