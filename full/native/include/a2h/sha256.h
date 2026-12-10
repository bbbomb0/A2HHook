/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_SHA256_H
#define A2H_SHA256_H

#include "a2h/util.h"

#include <stddef.h>
#include <stdint.h>

static inline uint32_t a2h_sha256_rotr32(uint32_t x, unsigned n) {
    return (x >> n) | (x << (32u - n));
}

static inline void a2h_sha256_compress(uint32_t state[8], const uint8_t block[64]) {
    static const uint32_t k[64] = {
        0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u,
        0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
        0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u,
        0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
        0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu,
        0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
        0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u,
        0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
        0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u,
        0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
        0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u,
        0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
        0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u,
        0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
        0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u,
        0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
    };
    uint32_t w[64];
    for (unsigned i = 0; i < 16u; i++) {
        w[i] = ((uint32_t)block[4u * i] << 24)
             | ((uint32_t)block[4u * i + 1u] << 16)
             | ((uint32_t)block[4u * i + 2u] << 8)
             | ((uint32_t)block[4u * i + 3u]);
    }
    for (unsigned i = 16u; i < 64u; i++) {
        uint32_t x = w[i - 15u];
        uint32_t y = w[i - 2u];
        w[i] = w[i - 16u]
             + (a2h_sha256_rotr32(x, 7u) ^ a2h_sha256_rotr32(x, 18u) ^ (x >> 3))
             + w[i - 7u]
             + (a2h_sha256_rotr32(y, 17u) ^ a2h_sha256_rotr32(y, 19u) ^ (y >> 10));
    }
    uint32_t a = state[0], b = state[1], c = state[2], d = state[3];
    uint32_t e = state[4], f = state[5], g = state[6], h = state[7];
    for (unsigned i = 0; i < 64u; i++) {
        uint32_t t1 = h
                    + (a2h_sha256_rotr32(e, 6u) ^ a2h_sha256_rotr32(e, 11u) ^ a2h_sha256_rotr32(e, 25u))
                    + ((e & f) ^ ((~e) & g))
                    + k[i] + w[i];
        uint32_t t2 = (a2h_sha256_rotr32(a, 2u) ^ a2h_sha256_rotr32(a, 13u) ^ a2h_sha256_rotr32(a, 22u))
                    + ((a & b) ^ (a & c) ^ (b & c));
        h = g; g = f; f = e; e = d + t1;
        d = c; c = b; b = a; a = t1 + t2;
    }
    state[0] += a; state[1] += b; state[2] += c; state[3] += d;
    state[4] += e; state[5] += f; state[6] += g; state[7] += h;
}

static inline void a2h_sha256_raw(const uint8_t *data, size_t len, uint8_t out[32]) {
    uint32_t state[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u
    };
    uint8_t block[64];
    size_t pos = 0;
    while (len - pos >= 64u) {
        a2h_sha256_compress(state, data + pos);
        pos += 64u;
    }
    size_t rem = len - pos;
    a2h_memset(block, 0, sizeof(block));
    if (rem > 0u) a2h_memcpy(block, data + pos, rem);
    block[rem] = 0x80u;
    if (rem >= 56u) {
        a2h_sha256_compress(state, block);
        a2h_memset(block, 0, sizeof(block));
    }
    uint64_t bit_len = (uint64_t)len * 8ULL;
    for (unsigned i = 0; i < 8u; i++) {
        block[63u - i] = (uint8_t)(bit_len >> (i * 8u));
    }
    a2h_sha256_compress(state, block);
    for (unsigned i = 0; i < 8u; i++) {
        out[i * 4u]      = (uint8_t)(state[i] >> 24);
        out[i * 4u + 1u] = (uint8_t)(state[i] >> 16);
        out[i * 4u + 2u] = (uint8_t)(state[i] >> 8);
        out[i * 4u + 3u] = (uint8_t)(state[i]);
    }
}

static inline void a2h_bytes_to_hex(const uint8_t *src, size_t len, char *out_hex) {
    static const char hex[] = "0123456789abcdef";
    for (size_t i = 0; i < len; i++) {
        uint8_t v = src[i];
        out_hex[i * 2u]      = hex[v >> 4];
        out_hex[i * 2u + 1u] = hex[v & 0xfu];
    }
    out_hex[len * 2u] = '\0';
}

#endif /* A2H_SHA256_H */
