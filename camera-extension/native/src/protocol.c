// SPDX-License-Identifier: MIT
#include "bytes.h"

enum operation { HELLO = 1, BEGIN, WRITE, COMMIT, START, STOP, STATUS, ABORT };

static bool canonical(const uint8_t *field, size_t width) {
    size_t i = 0;
    for (; i < width && field[i] != 0; ++i) {
        uint8_t c = field[i];
        if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
              (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_')) return false;
    }
    if (i == 0 || i == width) return false;
    for (; i < width; ++i) if (field[i] != 0) return false;
    return true;
}

bool pce_init(struct pce_runtime *runtime, const struct pce_platform *platform,
              const uint8_t key[32], uint8_t *storage, size_t capacity) {
    if (!runtime || !platform || !key || !storage || capacity == 0 || capacity > PCE_MAX_IMAGE ||
        !platform->nonce || !platform->start || !platform->stop ||
        (platform->kind != 1 && platform->kind != 2) ||
        !canonical((const uint8_t *)platform->model, 32) ||
        !canonical((const uint8_t *)platform->firmware, 32) ||
        !canonical((const uint8_t *)platform->architecture, 16)) return false;
    *runtime = (struct pce_runtime){.platform = *platform, .image = storage, .capacity = capacity};
    pce_copy(runtime->key, key, 32);
    return true;
}

static void discard_image(struct pce_runtime *runtime) {
    pce_wipe(runtime->image, runtime->received);
    pce_wipe(runtime->manifest, sizeof runtime->manifest);
    runtime->declared = 0;
    runtime->received = 0;
    runtime->state = PCE_EMPTY;
}

void pce_open(struct pce_session *session, struct pce_runtime *runtime) {
    *session = (struct pce_session){.runtime = runtime};
}

void pce_close(struct pce_session *session) {
    if (session->runtime && session->runtime->state == PCE_RECEIVING) discard_image(session->runtime);
    pce_wipe(session, sizeof *session);
}

size_t pce_request_size(const uint8_t header[PCE_HEADER]) {
    if (!pce_equal(header, (const uint8_t *)"PCE1", 4) || header[4] != 1 || header[5] != 0) return 0;
    uint32_t length = pce_get32(header + 12);
    if (length > PCE_MAX_PAYLOAD) return 0;
    return PCE_HEADER + length + PCE_TAG;
}

static enum pce_result begin(struct pce_runtime *runtime, const uint8_t *manifest) {
    if (runtime->state != PCE_EMPTY && runtime->state != PCE_READY) return PCE_INVALID_STATE;
    uint32_t declared = pce_get32(manifest + 8);
    if (!pce_equal(manifest, (const uint8_t *)"PCM1\0\1", 6) ||
        pce_get32(manifest + 12) != 0 || declared == 0 ||
        !canonical(manifest + 16, 32) || !canonical(manifest + 48, 32) ||
        !canonical(manifest + 80, 16) || !canonical(manifest + 96, 32)) return PCE_BAD_MANIFEST;
    if (declared > runtime->capacity) return PCE_TOO_LARGE;
    if (manifest[6] != 0 || manifest[7] != 1 ||
        !pce_equal(manifest + 16, (const uint8_t *)runtime->platform.model, 32) ||
        !pce_equal(manifest + 48, (const uint8_t *)runtime->platform.firmware, 32) ||
        !pce_equal(manifest + 80, (const uint8_t *)runtime->platform.architecture, 16)) return PCE_WRONG_TARGET;
    discard_image(runtime);
    pce_copy(runtime->manifest, manifest, PCE_MANIFEST);
    runtime->declared = declared;
    runtime->state = PCE_RECEIVING;
    return PCE_OK;
}

static enum pce_result commit(struct pce_runtime *runtime) {
    if (runtime->state != PCE_RECEIVING) return PCE_INVALID_STATE;
    if (runtime->received != runtime->declared) return PCE_BAD_OFFSET;
    uint8_t digest[32];
    pce_sha256(runtime->image, runtime->received, digest);
    if (!pce_equal(digest, runtime->manifest + 128, sizeof digest)) {
        discard_image(runtime);
        return PCE_BAD_DIGEST;
    }
    runtime->state = PCE_READY;
    return PCE_OK;
}

static enum pce_result start_module(struct pce_runtime *runtime) {
    if (runtime->state != PCE_READY) return PCE_INVALID_STATE;
    bool started = runtime->platform.start(runtime->platform.context, runtime->image,
                                            runtime->received, &runtime->handle, &runtime->last_result);
    if (!runtime->handle) return PCE_PLATFORM_ERROR;
    runtime->state = started ? PCE_ACTIVE : PCE_FAULT;
    return started ? PCE_OK : PCE_PLATFORM_ERROR;
}

static enum pce_result stop_module(struct pce_runtime *runtime) {
    if (runtime->state == PCE_RECEIVING) return PCE_INVALID_STATE;
    if (runtime->state == PCE_EMPTY || runtime->state == PCE_READY) return PCE_OK;
    if (!runtime->platform.stop(runtime->platform.context, runtime->handle, &runtime->last_result)) {
        runtime->state = PCE_FAULT;
        return PCE_PLATFORM_ERROR;
    }
    runtime->handle = NULL;
    runtime->state = PCE_READY;
    return PCE_OK;
}

static bool valid_length(unsigned op, size_t length) {
    switch (op) {
        case HELLO: return length == 32;
        case BEGIN: return length == PCE_MANIFEST;
        case WRITE: return length > 4 && length <= 4 + PCE_MAX_CHUNK;
        case COMMIT: case START: case STOP: case STATUS: case ABORT: return length == 0;
        default: return true;
    }
}

static enum pce_result apply(struct pce_runtime *runtime, unsigned op, const uint8_t *data, size_t length) {
    switch (op) {
        case BEGIN: return begin(runtime, data);
        case WRITE: {
            if (runtime->state != PCE_RECEIVING) return PCE_INVALID_STATE;
            size_t count = length - 4;
            if (pce_get32(data) != runtime->received ||
                count > runtime->declared - runtime->received) return PCE_BAD_OFFSET;
            pce_copy(runtime->image + runtime->received, data + 4, count);
            runtime->received += (uint32_t)count;
            return PCE_OK;
        }
        case COMMIT: return commit(runtime);
        case START: return start_module(runtime);
        case STOP: return stop_module(runtime);
        case STATUS: return PCE_OK;
        case ABORT:
            if (runtime->state == PCE_ACTIVE || runtime->state == PCE_FAULT) return PCE_INVALID_STATE;
            discard_image(runtime);
            return PCE_OK;
        default: return PCE_UNSUPPORTED;
    }
}

static void runtime_info(const struct pce_runtime *runtime, uint8_t *info) {
    pce_put32(info, (uint32_t)runtime->capacity);
    pce_put32(info + 4, PCE_MAX_CHUNK);
    pce_put32(info + 8, runtime->state);
    pce_put32(info + 12, runtime->platform.kind);
    pce_put32(info + 16, 0x00010000);
    pce_copy(info + 20, (const uint8_t *)runtime->platform.model, 32);
    pce_copy(info + 52, (const uint8_t *)runtime->platform.firmware, 32);
    pce_copy(info + 84, (const uint8_t *)runtime->platform.architecture, 16);
    pce_copy(info + 100, runtime->manifest + 96, 32);
    pce_put32(info + 132, runtime->received);
    pce_put32(info + 136, runtime->declared);
    pce_put32(info + 140, runtime->last_result);
    pce_copy(info + 144, runtime->manifest + 128, 32);
}

static bool establish(struct pce_session *session, const uint8_t *client_nonce) {
    static const char label[] = "PhotographerExtension/v1/session";
    uint8_t material[sizeof label - 1 + 64];
    uint8_t *server_nonce = session->response + PCE_HEADER + 4;
    struct pce_runtime *runtime = session->runtime;
    if (!runtime->platform.nonce(runtime->platform.context, server_nonce)) return false;
    pce_copy(material, (const uint8_t *)label, sizeof label - 1);
    pce_copy(material + sizeof label - 1, client_nonce, 32);
    pce_copy(material + sizeof label - 1 + 32, server_nonce, 32);
    pce_hmac(runtime->key, 32, material, sizeof material, session->key);
    pce_wipe(material, sizeof material);
    session->established = true;
    return true;
}

static bool authenticated(struct pce_session *session, const uint8_t *request, size_t size) {
    if (!session->runtime || size < PCE_HEADER || pce_request_size(request) != size) return false;
    const uint8_t *key = session->established ? session->key : session->runtime->key;
    uint8_t tag[32];
    pce_hmac(key, 32, request, size - PCE_TAG, tag);
    return pce_equal(tag, request + size - PCE_TAG, PCE_TAG);
}

size_t pce_exchange(struct pce_session *session, const uint8_t *frame, size_t size) {
    if (!authenticated(session, frame, size)) goto fatal;
    unsigned op = ((unsigned)frame[6] << 8) | frame[7];
    uint32_t sequence = pce_get32(frame + 8), length = pce_get32(frame + 12);
    const uint8_t *data = frame + PCE_HEADER, *tag = data + length;
    if (!valid_length(op, length)) goto fatal;

    uint32_t response_length = 180;
    enum pce_result result = PCE_OK;
    if (!session->established) {
        if (op != HELLO || sequence != 0 || !establish(session, data)) goto fatal;
        response_length += 32;
    } else {
        if (op == HELLO) goto fatal;
        if (sequence == session->sequence && sequence != 0) {
            // The verified tag commits to the complete header and payload.
            if (!pce_equal(session->cached_tag, tag, PCE_TAG)) goto fatal;
            return session->response_size;
        }
        if (session->sequence == UINT32_MAX || sequence != session->sequence + 1) goto fatal;
        result = apply(session->runtime, op, data, length);
    }
    session->sequence = sequence;
    pce_copy(session->cached_tag, tag, PCE_TAG);
    pce_copy(session->response, frame, PCE_HEADER);
    session->response[5] = 1;
    pce_put32(session->response + 12, response_length);
    pce_put32(session->response + PCE_HEADER, result);
    runtime_info(session->runtime, session->response + PCE_HEADER + response_length - 176);
    size_t signed_size = PCE_HEADER + response_length;
    pce_hmac(session->key, 32, session->response, signed_size, session->response + signed_size);
    session->response_size = signed_size + PCE_TAG;
    return session->response_size;
fatal:
    pce_close(session);
    return 0;
}
