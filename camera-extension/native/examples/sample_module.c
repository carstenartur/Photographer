// SPDX-License-Identifier: MIT
#include "pce_reference.h"

static bool active;

static bool start(uint32_t *diagnostic) {
    if (active) {
        *diagnostic = 1;
        return false;
    }
    active = true;
    *diagnostic = 4242;
    return true;
}

static bool stop(uint32_t *diagnostic) {
    active = false;
    *diagnostic = 0;
    return true;
}

const struct pce_reference_module pce_module_v1 = {1, start, stop};
