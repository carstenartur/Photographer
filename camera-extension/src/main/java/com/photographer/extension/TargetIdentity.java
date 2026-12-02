package com.photographer.extension;

import java.io.IOException;
import java.nio.ByteBuffer;

/** Exact runtime identifiers for module ABI 1. */
public record TargetIdentity(String model, String firmware, String architecture) {
    public TargetIdentity {
        Wire.requireIdentifier(model, 32, "model");
        Wire.requireIdentifier(firmware, 32, "firmware");
        Wire.requireIdentifier(architecture, 16, "architecture");
    }

    static TargetIdentity read(ByteBuffer buffer) throws IOException {
        return new TargetIdentity(Wire.readIdentifier(buffer, 32, "model", false),
                Wire.readIdentifier(buffer, 32, "firmware", false),
                Wire.readIdentifier(buffer, 16, "architecture", false));
    }

    void write(ByteBuffer buffer) {
        Wire.putIdentifier(buffer, model, 32);
        Wire.putIdentifier(buffer, firmware, 32);
        Wire.putIdentifier(buffer, architecture, 16);
    }
}
