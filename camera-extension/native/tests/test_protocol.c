// SPDX-License-Identifier: MIT
#include "pce.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(condition) do { if (!(condition)) { \
    fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #condition); exit(1); } } while (0)

static struct pce_runtime runtime;
static struct pce_session session;
static uint8_t storage[1024], key[32], session_key[32], frame[PCE_MAX_FRAME], manifest[160];
static uint32_t seq;
static size_t last_frame;
static int starts, stops;
static bool refuse_stop, partial_start, refuse_nonce, omit_handle;
static const uint8_t image[] = { 'a', 'b', 'c' };

static void be32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v >> 24); p[1] = (uint8_t)(v >> 16);
    p[2] = (uint8_t)(v >> 8); p[3] = (uint8_t)v;
}
static uint32_t number(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | p[3];
}
static void expect_digest(const uint8_t hash[32], const char *hex) {
    char out[65];
    for (size_t i = 0; i < 32; ++i) snprintf(out + 2*i, 3, "%02x", (unsigned)hash[i]);
    CHECK(strcmp(out, hex) == 0);
}
static void known_answers(void) {
    uint8_t hash[32], hkey[20];
    pce_sha256(image, sizeof image, hash);
    expect_digest(hash, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    const char boundary[] = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq";
    pce_sha256((const uint8_t *)boundary, sizeof boundary - 1, hash);
    expect_digest(hash, "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1");
    memset(hkey, 0x0b, sizeof hkey);
    pce_hmac(hkey, sizeof hkey, (const uint8_t *)"Hi There", 8, hash);
    expect_digest(hash, "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7");
    uint8_t long_key[131];
    memset(long_key, 0xaa, sizeof long_key);
    const char text[] = "Test Using Larger Than Block-Size Key - Hash Key First";
    pce_hmac(long_key, sizeof long_key, (const uint8_t *)text, sizeof text - 1, hash);
    expect_digest(hash, "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54");
}
static bool nonce(void *ctx, uint8_t n[32]) {
    (void)ctx;
    memset(n, 0x35, 32);
    return !refuse_nonce;
}
static bool start(void *ctx, const uint8_t *data, size_t len, void **handle, uint32_t *result) {
    CHECK(ctx == &starts && len == sizeof image && memcmp(data, image, len) == 0);
    ++starts;
    *handle = omit_handle ? NULL : &starts;
    *result = partial_start ? 29 : 4242;
    return !partial_start;
}
static bool stop(void *ctx, void *handle, uint32_t *result) {
    CHECK(ctx == handle && handle == &starts);
    ++stops;
    *result = refuse_stop ? 17 : 0;
    return !refuse_stop;
}
static size_t request(unsigned op, uint32_t sequence, const uint8_t *p, size_t len, const uint8_t *secret) {
    memcpy(frame, "PCE1\1\0", 6);
    frame[6] = (uint8_t)(op >> 8); frame[7] = (uint8_t)op;
    be32(frame + 8, sequence); be32(frame + 12, (uint32_t)len);
    if (len) memcpy(frame + 16, p, len);
    pce_hmac(secret, 32, frame, 16 + len, frame + 16 + len);
    last_frame = len + 48;
    return last_frame;
}
static void hello(void) {
    uint8_t client[32] = {23}, material[96], tag[32];
    pce_open(&session, &runtime);
    request(1, 0, client, 32, key);
    CHECK(pce_exchange(&session, frame, last_frame) == 260);
    CHECK(number(session.response + 16) == 0 && session.response[5] == 1);
    memcpy(material, "PhotographerExtension/v1/session", 32);
    memcpy(material + 32, client, 32); memcpy(material + 64, session.response + 20, 32);
    pce_hmac(key, 32, material, sizeof material, session_key);
    pce_hmac(session_key, 32, session.response, 228, tag);
    CHECK(memcmp(tag, session.response + 228, 32) == 0);
    seq = 0;
}
static void command(unsigned op, const uint8_t *payload, size_t len, uint32_t result, uint32_t state) {
    uint8_t tag[32];
    request(op, ++seq, payload, len, session_key);
    CHECK(pce_exchange(&session, frame, last_frame) == 228);
    CHECK(number(session.response + 16) == result && number(session.response + 28) == state);
    CHECK(number(session.response + 8) == seq && session.response[5] == 1 && session.response[7] == op);
    pce_hmac(session_key, 32, session.response, 196, tag);
    CHECK(memcmp(tag, session.response + 196, 32) == 0);
}
static void initialize(void) {
    struct pce_platform platform = {"Camera", "Build", "Format", 1, &starts, nonce, start, stop};
    CHECK(pce_init(&runtime, &platform, key, storage, sizeof storage));
    memcpy(manifest, "PCM1\0\1\0\1", 8);
    be32(manifest + 8, sizeof image);
    memcpy(manifest + 16, "Camera", 7); memcpy(manifest + 48, "Build", 6);
    memcpy(manifest + 80, "Format", 7); memcpy(manifest + 96, "Sample", 7);
    pce_sha256(image, sizeof image, manifest + 128);
}
static void upload(void) {
    const uint8_t chunk[] = {0, 0, 0, 0, 'a', 'b', 'c'};
    command(2, manifest, 160, PCE_OK, PCE_RECEIVING);
    command(3, chunk, sizeof chunk, PCE_OK, PCE_RECEIVING);
    command(4, NULL, 0, PCE_OK, PCE_READY);
}
static void lifecycle(void) {
    hello();
    uint8_t chunk[] = {0xff, 0xff, 0xff, 0xff, 'a'};
    command(2, manifest, 160, PCE_OK, PCE_RECEIVING);
    command(3, chunk, sizeof chunk, PCE_BAD_OFFSET, PCE_RECEIVING);
    chunk[0] = chunk[1] = chunk[2] = chunk[3] = 0;
    command(3, chunk, sizeof chunk, PCE_OK, PCE_RECEIVING);
    pce_close(&session);
    CHECK(runtime.state == PCE_EMPTY && storage[0] == 0);
    hello(); upload();
    CHECK(memcmp(session.response + 164, manifest + 128, 32) == 0);
    be32(manifest + 8, 1025);
    command(2, manifest, 160, PCE_TOO_LARGE, PCE_READY);
    be32(manifest + 8, 3);
    manifest[47] = 'x'; command(2, manifest, 160, PCE_BAD_MANIFEST, PCE_READY); manifest[47] = 0;
    manifest[48] = 'X'; command(2, manifest, 160, PCE_WRONG_TARGET, PCE_READY); manifest[48] = 'B';
    command(5, NULL, 0, PCE_OK, PCE_ACTIVE);
    uint8_t reply[228]; memcpy(reply, session.response, sizeof reply);
    CHECK(pce_exchange(&session, frame, last_frame) == sizeof reply);
    CHECK(memcmp(reply, session.response, sizeof reply) == 0 && starts == 1);
    command(5, NULL, 0, PCE_INVALID_STATE, PCE_ACTIVE);
    pce_close(&session); hello();
    command(7, NULL, 0, PCE_OK, PCE_ACTIVE);
    CHECK(number(session.response + 160) == 4242);
    refuse_stop = true;
    command(6, NULL, 0, PCE_PLATFORM_ERROR, PCE_FAULT);
    command(8, NULL, 0, PCE_INVALID_STATE, PCE_FAULT);
    pce_close(&session); hello();
    command(7, NULL, 0, PCE_OK, PCE_FAULT);
    CHECK(runtime.handle == &starts && memcmp(storage, image, sizeof image) == 0);
    refuse_stop = false; command(6, NULL, 0, PCE_OK, PCE_READY);
    partial_start = true;
    command(5, NULL, 0, PCE_PLATFORM_ERROR, PCE_FAULT);
    CHECK(runtime.handle == &starts && starts == 2);
    command(6, NULL, 0, PCE_OK, PCE_READY);
    command(8, NULL, 0, PCE_OK, PCE_EMPTY);
    CHECK(runtime.handle == NULL && storage[0] == 0 && stops == 3);
    manifest[128] ^= 1;
    command(2, manifest, 160, PCE_OK, PCE_RECEIVING);
    const uint8_t full[] = {0, 0, 0, 0, 'a', 'b', 'c'};
    command(3, full, sizeof full, PCE_OK, PCE_RECEIVING);
    command(4, NULL, 0, PCE_BAD_DIGEST, PCE_EMPTY);
    CHECK(storage[0] == 0);
    manifest[128] ^= 1; pce_close(&session);
}
static void failed_start_without_handle(void) {
    hello(); upload();
    omit_handle = true;
    partial_start = false;
    command(5, NULL, 0, PCE_PLATFORM_ERROR, PCE_READY);
    partial_start = true;
    command(5, NULL, 0, PCE_PLATFORM_ERROR, PCE_READY);
    command(8, NULL, 0, PCE_OK, PCE_EMPTY);
    pce_close(&session);
}
static void invalid_frames(void) {
    uint8_t client[32] = {0}, wrong[32] = {1};
    pce_open(&session, &runtime); request(1, 0, client, 32, wrong);
    CHECK(pce_exchange(&session, frame, last_frame) == 0);
    refuse_nonce = true; pce_open(&session, &runtime); request(1, 0, client, 32, key);
    CHECK(pce_exchange(&session, frame, last_frame) == 0); refuse_nonce = false;
    hello(); command(7, NULL, 0, 0, 0);
    request(6, seq, NULL, 0, session_key);
    CHECK(pce_exchange(&session, frame, last_frame) == 0);
    hello(); frame[5] = 1;
    CHECK(pce_request_size(frame) == 0 && pce_exchange(&session, frame, last_frame) == 0);
    hello(); request(7, 1, NULL, 0, session_key);
    CHECK(pce_exchange(&session, frame, last_frame - 1) == 0);
    hello(); request(7, 1, NULL, 0, session_key); be32(frame + 12, UINT32_MAX);
    CHECK(pce_request_size(frame) == 0 && pce_exchange(&session, frame, last_frame) == 0);
    hello(); request(2, 1, manifest, sizeof manifest - 1, session_key);
    CHECK(pce_exchange(&session, frame, last_frame) == 0 && runtime.state == PCE_EMPTY);
    hello(); command(9, NULL, 0, PCE_UNSUPPORTED, PCE_EMPTY);
    // Seed the last two sequence values to avoid four billion exchanges.
    session.sequence = UINT32_MAX - 1;
    seq = UINT32_MAX - 1;
    command(7, NULL, 0, PCE_OK, PCE_EMPTY);
    request(7, 0, NULL, 0, session_key);
    CHECK(pce_exchange(&session, frame, last_frame) == 0);
    hello(); command(7, NULL, 0, 0, 0); command(7, NULL, 0, 0, 0);
    request(7, 1, NULL, 0, session_key);
    CHECK(pce_exchange(&session, frame, last_frame) == 0);
}
int main(void) {
    known_answers(); initialize(); lifecycle(); failed_start_without_handle(); invalid_frames();
    puts("Native cryptography, protocol and lifetime checks passed.");
    return 0;
}
