// SPDX-License-Identifier: MIT
#ifndef PHOTOGRAPHER_PCE_REFERENCE_H
#define PHOTOGRAPHER_PCE_REFERENCE_H
#include "pce.h"

/* Host-reference module ABI. Export a const object named pce_module_v1.
 * Keep constructors/destructors free of background work. Start may create
 * work; stop returns true only after all such work and callbacks have ended.
 * Diagnostic values are independent of success. Modules are trusted native code. */
struct pce_reference_module {
    uint32_t version;
    bool (*start)(uint32_t *diagnostic);
    bool (*stop)(uint32_t *diagnostic);
};
extern const struct pce_reference_module pce_module_v1;
extern const struct pce_platform pce_reference_platform;
#endif
