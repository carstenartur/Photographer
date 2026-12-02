// SPDX-License-Identifier: MIT
#ifndef PHOTOGRAPHER_PCE_BYTES_H
#define PHOTOGRAPHER_PCE_BYTES_H
#include "pce.h"

static inline uint32_t pce_get32(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | p[3];
}
static inline void pce_put32(uint8_t *p, uint32_t value) {
    p[0] = (uint8_t)(value >> 24);
    p[1] = (uint8_t)(value >> 16);
    p[2] = (uint8_t)(value >> 8);
    p[3] = (uint8_t)value;
}
static inline void pce_copy(uint8_t *to, const uint8_t *from, size_t count) {
    for (size_t i = 0; i < count; ++i) to[i] = from[i];
}
static inline bool pce_equal(const uint8_t *a, const uint8_t *b, size_t count) {
    uint8_t difference = 0;
    for (size_t i = 0; i < count; ++i) difference |= a[i] ^ b[i];
    return difference == 0;
}
#endif
