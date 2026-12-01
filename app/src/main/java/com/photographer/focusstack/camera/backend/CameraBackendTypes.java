package com.photographer.focusstack.camera.backend;

import java.util.Locale;

/** Names shared by transport resolution, capability checks and physical lease identity. */
public final class CameraBackendTypes {
    private CameraBackendTypes() {}

    public static String canonical(String backendType) {
        if (backendType == null || backendType.isBlank()) throw new IllegalArgumentException("Camera backend type is required");
        String type = backendType.trim().toLowerCase(Locale.ROOT);
        return "ccapi".equals(type) ? "canon-ccapi" : type;
    }
}
