package com.photographer.focusstack.camera.session;

import com.photographer.focusstack.common.model.CameraProfile;
import org.springframework.stereotype.Component;

import com.photographer.focusstack.camera.backend.CameraBackendTypes;
import java.util.Optional;

/** Maps CCAPI origins, Canon USB discovery, and independent local mock profiles. */
@Component
public final class DefaultCameraLeaseIdentityProvider implements CameraLeaseIdentityProvider {
    public DefaultCameraLeaseIdentityProvider() {}

    /** Retained for callers configured before local workflows also used mock profile leases. */
    public DefaultCameraLeaseIdentityProvider(boolean pairedCaptureEnabled) {}

    @Override
    public Optional<CameraLeaseKey> resolve(CameraProfile profile) {
        if (profile == null || profile.backendType() == null) {
            return Optional.empty();
        }
        String type = CameraBackendTypes.canonical(profile.backendType());
        if ("canon-usb".equals(type)) {
            // The backend scans for the first Canon device. Profiles have no USB device selector.
            return Optional.of(CameraLeaseKey.FIRST_CANON_USB_CAMERA);
        }
        if ("mock".equals(type)) {
            return Optional.of(CameraLeaseKey.fromMockProfile(profile.id()));
        }
        return "canon-ccapi".equals(type)
                ? Optional.of(CameraLeaseKey.fromCcapiProfile(profile))
                : Optional.empty();
    }
}
