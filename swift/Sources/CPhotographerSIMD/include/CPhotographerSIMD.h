#ifndef PHOTOGRAPHER_SIMD_H
#define PHOTOGRAPHER_SIMD_H
#include <stdint.h>
#include <stddef.h>

// Internal kernels for the validated CRX shapes and coefficient bounds.
// n is the output width for lifting, and the number of pixel pairs for interleave.
void photo_horizontal(const int32_t *low, size_t lowCount, const int32_t *high,
                      size_t highCount, size_t origin, int32_t *dst, size_t n);
void photo_vertical(const int32_t *even, int32_t *next, const int32_t *detail,
                    const int32_t *below, int32_t *dst, size_t n);
void photo_interleave(const int32_t *left, const int32_t *right, uint16_t *dst, size_t n);
// Prefetch stores only final sensor values. n is the plane width in sites.
void photo_pack(const int32_t *src, uint16_t *dst, size_t n);
void photo_weave(const uint16_t *left, const uint16_t *right, uint16_t *dst, size_t n);
#endif
