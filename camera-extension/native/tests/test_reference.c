// SPDX-License-Identifier: MIT
#include "pce_reference.h"
#include <stdio.h>
#include <stdlib.h>

#define CHECK(condition) do { if (!(condition)) { \
    fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #condition); exit(1); } } while (0)
static uint8_t bytes[PCE_MAX_IMAGE];

int main(int argc, char **argv) {
    CHECK(argc == 2);
    FILE *sample = fopen(argv[1], "rb");
    CHECK(sample != NULL);
    size_t size = fread(bytes, 1, sizeof bytes, sample);
    CHECK(size > 0 && feof(sample) && !ferror(sample) && fclose(sample) == 0);
    const struct pce_platform *platform = &pce_reference_platform;
    void *handle = NULL;
    uint32_t result = 0;
    for (unsigned repeat = 0; repeat < 2; ++repeat) {
        CHECK(platform->start(platform->context, bytes, size, &handle, &result));
        CHECK(handle != NULL && result == 4242);
        CHECK(platform->stop(platform->context, handle, &result));
        CHECK(result == 0);
        handle = NULL;
    }
    const uint8_t invalid[] = "non-executable module";
    CHECK(!platform->start(platform->context, invalid, sizeof invalid, &handle, &result));
    CHECK(handle == NULL);
    puts("Host-reference module started, stopped and reloaded.");
    return 0;
}
