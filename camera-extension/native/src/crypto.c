// SPDX-License-Identifier: MIT
// Independently implemented from FIPS 180-4, sections 4–6 and RFC 2104, section 2.
#include "bytes.h"

struct hash {
    uint32_t words[8];
    uint64_t length;
    uint8_t block[64];
    size_t used;
};

void pce_wipe(void *bytes, size_t size) {
    volatile uint8_t *p = bytes;
    while (size-- != 0) *p++ = 0;
}

static uint32_t rotate_right(uint32_t value, unsigned count) {
    return (value >> count) | (value << (32 - count));
}

static void compress(struct hash *hash) {
    static const uint32_t constants[64] = {
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
        0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
        0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
        0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
        0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
    };
    uint32_t w[64];
    for (unsigned i = 0; i < 16; ++i) w[i] = pce_get32(hash->block + 4*i);
    for (unsigned i = 16; i < 64; ++i) {
        uint32_t x = w[i-15], y = w[i-2];
        uint32_t low = rotate_right(x, 7) ^ rotate_right(x, 18) ^ (x >> 3);
        uint32_t high = rotate_right(y, 17) ^ rotate_right(y, 19) ^ (y >> 10);
        w[i] = w[i-16] + low + w[i-7] + high;
    }
    uint32_t a = hash->words[0], b = hash->words[1], c = hash->words[2], d = hash->words[3];
    uint32_t e = hash->words[4], f = hash->words[5], g = hash->words[6], h = hash->words[7];
    for (unsigned i = 0; i < 64; ++i) {
        uint32_t s1 = rotate_right(e, 6) ^ rotate_right(e, 11) ^ rotate_right(e, 25);
        uint32_t s0 = rotate_right(a, 2) ^ rotate_right(a, 13) ^ rotate_right(a, 22);
        uint32_t t1 = h + s1 + ((e & f) ^ (~e & g)) + constants[i] + w[i];
        uint32_t t2 = s0 + ((a & b) ^ (a & c) ^ (b & c));
        h = g; g = f; f = e; e = d + t1;
        d = c; c = b; b = a; a = t1 + t2;
    }
    hash->words[0] += a; hash->words[1] += b; hash->words[2] += c; hash->words[3] += d;
    hash->words[4] += e; hash->words[5] += f; hash->words[6] += g; hash->words[7] += h;
    pce_wipe(w, sizeof w);
}

static struct hash initial_hash(void) {
    return (struct hash){{0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,
                          0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19},0,{0},0};
}

static void append(struct hash *hash, const uint8_t *input, size_t length) {
    hash->length += length;
    while (length != 0) {
        size_t space = sizeof hash->block - hash->used;
        size_t count = length < space ? length : space;
        pce_copy(hash->block + hash->used, input, count);
        hash->used += count;
        input += count;
        length -= count;
        if (hash->used == sizeof hash->block) {
            compress(hash);
            hash->used = 0;
        }
    }
}

static void finish(struct hash *hash, uint8_t digest[32]) {
    uint64_t bits = hash->length << 3;
    hash->block[hash->used++] = 0x80;
    if (hash->used > 56) {
        pce_wipe(hash->block + hash->used, 64 - hash->used);
        compress(hash);
        hash->used = 0;
    }
    pce_wipe(hash->block + hash->used, 56 - hash->used);
    pce_put32(hash->block + 56, (uint32_t)(bits >> 32));
    pce_put32(hash->block + 60, (uint32_t)bits);
    compress(hash);
    for (unsigned i = 0; i < 8; ++i) pce_put32(digest + 4*i, hash->words[i]);
    pce_wipe(hash, sizeof *hash);
}

void pce_sha256(const uint8_t *bytes, size_t size, uint8_t digest[32]) {
    struct hash hash = initial_hash();
    append(&hash, bytes, size);
    finish(&hash, digest);
}

void pce_hmac(const uint8_t *key, size_t key_size, const uint8_t *bytes, size_t size,
              uint8_t digest[32]) {
    uint8_t pad[64] = {0}, inner[32];
    if (key_size > sizeof pad) pce_sha256(key, key_size, pad);
    else pce_copy(pad, key, key_size);
    for (unsigned i = 0; i < sizeof pad; ++i) pad[i] ^= 0x36;
    struct hash hash = initial_hash();
    append(&hash, pad, sizeof pad);
    append(&hash, bytes, size);
    finish(&hash, inner);
    for (unsigned i = 0; i < sizeof pad; ++i) pad[i] ^= 0x36 ^ 0x5c;
    hash = initial_hash();
    append(&hash, pad, sizeof pad);
    append(&hash, inner, sizeof inner);
    finish(&hash, digest);
    pce_wipe(pad, sizeof pad);
    pce_wipe(inner, sizeof inner);
}
