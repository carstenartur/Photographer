// SPDX-License-Identifier: MIT
#define _POSIX_C_SOURCE 200809L
#include "pce_reference.h"
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

struct loaded {
    void *library;
    const struct pce_reference_module *module;
    bool started, unload_uncertain;
};

#define FILE_ERROR UINT32_C(0x80000001)
#define LINK_ERROR UINT32_C(0x80000002)
#define ABI_ERROR UINT32_C(0x80000003)
#define UNLOAD_ERROR UINT32_C(0x80000004)

static bool nonce(void *context, uint8_t bytes[32]) {
    (void)context;
    int fd = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    size_t used = 0;
    while (used < 32) {
        ssize_t n = read(fd, bytes + used, 32 - used);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        used += (size_t)n;
    }
    return close(fd) == 0 && used == 32;
}

static bool write_image(int fd, const uint8_t *image, size_t size) {
    while (size != 0) {
        ssize_t count = write(fd, image, size);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        size -= (size_t)count;
        image += (size_t)count;
    }
    return true;
}

static bool stage_and_link(struct loaded *loaded, const uint8_t *image, size_t size, uint32_t *result) {
    char directory[] = "/tmp/pce-reference-XXXXXX";
    char path[sizeof directory + sizeof "/module.so"];
    *result = FILE_ERROR;
    if (!mkdtemp(directory)) return false;
    (void)snprintf(path, sizeof path, "%s/module.so", directory);
    int fd = open(path, O_WRONLY | O_CLOEXEC | O_CREAT | O_EXCL, 0600);
    bool ok = false;
    if (fd >= 0) {
        ok = write_image(fd, image, size);
        if (close(fd) != 0) ok = false;
        if (ok) {
            loaded->library = dlopen(path, RTLD_NOW | RTLD_LOCAL);
            ok = loaded->library != NULL;
            if (!ok) *result = LINK_ERROR;
        }
        if (unlink(path) != 0) {
            *result = FILE_ERROR;
            ok = false;
        }
    }
    if (rmdir(directory) != 0) {
        *result = FILE_ERROR;
        ok = false;
    }
    return ok;
}

static bool release_library(struct loaded *loaded, uint32_t *result) {
    // Following an unsuccessful dlclose the state of native mappings is uncertain.
    if (loaded->unload_uncertain || (loaded->library && dlclose(loaded->library) != 0)) {
        loaded->unload_uncertain = true;
        *result = UNLOAD_ERROR;
        return false;
    }
    free(loaded);
    return true;
}

static bool start(void *context, const uint8_t *image, size_t size, void **handle, uint32_t *result) {
    (void)context;
    *handle = NULL;
    *result = FILE_ERROR;
    struct loaded *loaded = calloc(1, sizeof *loaded);
    if (!loaded) return false;
    if (stage_and_link(loaded, image, size, result)) {
        loaded->module = dlsym(loaded->library, "pce_module_v1");
        if (loaded->module && loaded->module->version == 1 && loaded->module->start && loaded->module->stop) {
            *handle = loaded;
            loaded->started = true;
            return loaded->module->start(result);
        }
        *result = ABI_ERROR;
    }
    if (!release_library(loaded, result)) *handle = loaded;
    return false;
}

static bool stop(void *context, void *handle, uint32_t *result) {
    (void)context;
    struct loaded *loaded = handle;
    if (loaded->started) {
        if (!loaded->module->stop(result)) return false;
        loaded->started = false;
    }
    return release_library(loaded, result);
}

const struct pce_platform pce_reference_platform = {
    "PhotographerReference", "posix-v1", "native-dso-v1", 1, NULL, nonce, start, stop
};
