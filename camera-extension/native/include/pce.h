// SPDX-License-Identifier: MIT
#ifndef PHOTOGRAPHER_PCE_H
#define PHOTOGRAPHER_PCE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

enum {
    PCE_HEADER = 16, PCE_TAG = 32, PCE_MAX_PAYLOAD = 4096,
    PCE_MAX_FRAME = PCE_HEADER + PCE_MAX_PAYLOAD + PCE_TAG,
    PCE_MAX_RESPONSE = PCE_HEADER + 212 + PCE_TAG,
    PCE_MAX_IMAGE = 1048576, PCE_MAX_CHUNK = 1024, PCE_MANIFEST = 160
};
enum pce_state { PCE_EMPTY, PCE_RECEIVING, PCE_READY, PCE_ACTIVE, PCE_FAULT };
enum pce_result {
    PCE_OK, PCE_UNSUPPORTED, PCE_INVALID_STATE, PCE_BAD_MANIFEST,
    PCE_WRONG_TARGET, PCE_TOO_LARGE, PCE_BAD_OFFSET, PCE_BAD_DIGEST, PCE_PLATFORM_ERROR
};

/* Fixed-width canonical protocol strings; unused bytes must be zero.
 * A platform owns all native handles. Failed start with a non-null handle
 * retains ownership. Successful stop guarantees quiescence and release.
 * Boolean hook returns indicate success; result is an independent diagnostic.
 * During start the image is read-only and stays alive through successful stop. */
struct pce_platform {
    char model[32], firmware[32], architecture[16];
    uint32_t kind;
    void *context;
    bool (*nonce)(void *context, uint8_t bytes[32]);
    bool (*start)(void *context, const uint8_t *image, size_t size, void **handle, uint32_t *result);
    bool (*stop)(void *context, void *handle, uint32_t *result);
};

/* Caller provides storage and one serialized connection at a time. Do not
 * reinitialize or release an active/faulted runtime or its image buffer. */
struct pce_runtime {
    struct pce_platform platform;
    uint8_t key[32], manifest[PCE_MANIFEST], *image;
    size_t capacity;
    uint32_t received, declared, last_result;
    enum pce_state state;
    void *handle;
};

struct pce_session {
    struct pce_runtime *runtime;
    uint8_t key[32], cached_tag[32], response[PCE_MAX_RESPONSE];
    size_t response_size;
    uint32_t sequence;
    bool established;
};

bool pce_init(struct pce_runtime *runtime, const struct pce_platform *platform,
              const uint8_t key[32], uint8_t *storage, size_t capacity);
void pce_open(struct pce_session *session, struct pce_runtime *runtime);
void pce_close(struct pce_session *session);
/* Header-only bounds check before reading a body. Returns zero on error. */
size_t pce_request_size(const uint8_t header[PCE_HEADER]);
/* Returns response size; copy from session->response before processing
 * another request. Zero is fatal and closes the session without a reply. */
size_t pce_exchange(struct pce_session *session, const uint8_t *frame, size_t size);
void pce_sha256(const uint8_t *bytes, size_t size, uint8_t digest[32]);
void pce_hmac(const uint8_t *key, size_t key_size, const uint8_t *bytes,
              size_t size, uint8_t digest[32]);
void pce_wipe(void *bytes, size_t size);
#endif
