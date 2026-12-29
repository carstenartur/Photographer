// Canon inverse 5/3 lifts and native Bayer output. The decoder restricts all
// inputs so even the intermediate sums fit Int32. See swift/Reference/CR3.md.
#include "CPhotographerSIMD.h"

#if defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

#if defined(__ARM_NEON) || defined(__SSE2__)
// Four signed lanes per vector. memcpy permits unaligned reads without aliasing.
typedef int32_t lanes __attribute__((ext_vector_type(4)));
static inline lanes load4(const int32_t *p) {
    lanes value;
    __builtin_memcpy(&value, p, sizeof(value));
    return value;
}
static inline void store4(int32_t *p, lanes value) {
    __builtin_memcpy(p, &value, sizeof(value));
}
static inline lanes update(lanes low, lanes a, lanes b) {
    return low - ((a + b + 2) >> 2);
}
#endif

void photo_vertical(const int32_t *even, int32_t *restrict next, const int32_t *detail,
                    const int32_t *below, int32_t *restrict dst, size_t n) {
    size_t i = 0;
#if defined(__ARM_NEON) || defined(__SSE2__)
    for (; i + 4 <= n; i += 4) {
        lanes d = load4(detail + i);
        lanes value = update(load4(next + i), d, load4(below + i));
        store4(next + i, value);
        store4(dst + i, d + ((load4(even + i) + value) >> 1));
    }
#endif
    for (; i < n; ++i) {
        next[i] -= (detail[i] + below[i] + 2) >> 2;
        dst[i] = detail[i] + ((even[i] + next[i]) >> 1);
    }
}

void photo_horizontal(const int32_t *low, size_t lowCount, const int32_t *high,
                      size_t highCount, size_t origin, int32_t *restrict dst, size_t n) {
    // At a tile seam, lowCount includes the right overlap for odd prediction.
    // origin skips the left ghost used only in the first even update.
    int32_t right = high[origin];
    int32_t even = low[0] - ((high[0] + right + 2) >> 2);
    dst[0] = even;
    size_t i = 1;
#if defined(__ARM_NEON) || defined(__SSE2__)
    for (; 2 * (i + 3) < n && i + 4 <= lowCount && origin + i + 4 <= highCount; i += 4) {
        lanes d = load4(high + origin + i - 1);
        lanes values = update(load4(low + i), d, load4(high + origin + i));
        lanes prior = {even, values[0], values[1], values[2]};
        lanes odd = d + ((prior + values) >> 1);
#if defined(__ARM_NEON)
        int32x4x2_t pairs = {{odd, values}};
        vst2q_s32(dst + 2 * i - 1, pairs);
#else
        store4(dst + 2 * i - 1, __builtin_shufflevector(odd, values, 0, 4, 1, 5));
        store4(dst + 2 * i + 3, __builtin_shufflevector(odd, values, 2, 6, 3, 7));
#endif
        even = values[3];
    }
#endif
    for (; 2 * i - 1 < n; ++i) {
        size_t left = origin + i - 1;
        size_t r = left + 1 < highCount ? left + 1 : highCount - 1;
        right = high[left];
        int32_t next = i < lowCount ? low[i] - ((right + high[r] + 2) >> 2) : even;
        dst[2 * i - 1] = right + ((even + next) >> 1);
        if (2 * i < n) dst[2 * i] = next;
        even = next;
    }
}

static inline uint16_t sensor(int32_t value) {
    return value < 0 ? 0 : value > 16383 ? 16383 : (uint16_t)value;
}

void photo_interleave(const int32_t *left, const int32_t *right, uint16_t *restrict dst, size_t n) {
    size_t i = 0;
#if defined(__ARM_NEON)
    uint16x4_t ceiling = vdup_n_u16(16383);
    for (; i + 4 <= n; i += 4) {
        uint16x4x2_t pixels = {{
            vmin_u16(vqmovun_s32(vld1q_s32(left + i)), ceiling),
            vmin_u16(vqmovun_s32(vld1q_s32(right + i)), ceiling)
        }};
        vst2_u16(dst + 2 * i, pixels);
    }
#elif defined(__SSE2__)
    for (; i + 4 <= n; i += 4) {
        __m128i a = _mm_loadu_si128((const __m128i *)(left + i));
        __m128i b = _mm_loadu_si128((const __m128i *)(right + i));
        __m128i packed = _mm_packs_epi32(_mm_unpacklo_epi32(a,b), _mm_unpackhi_epi32(a,b));
        packed = _mm_min_epi16(_mm_max_epi16(packed, _mm_setzero_si128()), _mm_set1_epi16(16383));
        _mm_storeu_si128((__m128i *)(dst + 2 * i), packed);
    }
#endif
    for (; i < n; ++i) {
        dst[2*i] = sensor(left[i]);
        dst[2*i+1] = sensor(right[i]);
    }
}

// Separate the narrowing and the interleave when producers run in parallel.
// Non-overlapping, unit-stride inputs allow Clang to vectorize both loops.
void photo_pack(const int32_t *src, uint16_t *restrict dst, size_t n) {
    for (size_t i = 0; i < n; ++i) dst[i] = sensor(src[i]);
}

void photo_weave(const uint16_t *left, const uint16_t *right, uint16_t *restrict dst, size_t n) {
    for (size_t i = 0; i < n; ++i) {
        dst[2*i] = left[i];
        dst[2*i+1] = right[i];
    }
}
