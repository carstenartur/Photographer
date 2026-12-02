package com.photographer.focusstack.camera.backend;

import com.photographer.focusstack.app.config.CcapiAuthenticationProperties;
import com.photographer.focusstack.camera.service.CameraProfileService;
import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.model.CameraProfile;
import com.photographer.focusstack.plugin.CameraBackendPlugin;
import com.photographer.ptp.backend.PtpCameraBackendFactory;
import com.photographer.ptp.backend.PtpCameraBackend;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Resolves the correct {@link CameraBackend} for a given {@link CameraProfile}.
 *
 * <ul>
 *   <li>{@code mock} profiles → {@link MockCameraBackend}</li>
 *   <li>{@code canon-ccapi} profiles → {@link CanonCcapiProductionBackend}
 *       with an isolated profile-scoped HTTP transport</li>
 *   <li>Unknown types → checks {@link CameraBackendRegistry} for external plugin backends</li>
 * </ul>
 *
 * Backends are cached per profile id so focus-position and CCAPI authentication state
 * remain associated with one camera identity only. A secret-free transport fingerprint
 * replaces stale cache entries atomically when the effective backend type, location or
 * credential configuration changes. Managed transports are closed after replacement,
 * explicit eviction and application shutdown.
 */
@Component
public class CameraBackendFactory {

    private static final Logger log = LoggerFactory.getLogger(CameraBackendFactory.class);

    private final CameraProfileService profiles;
    private final long mockDelayMs;
    private final int simulateTimeoutAfterFrames;
    private final int simulateDisconnectAfterFrames;
    private final int simulateEmptyFrameAt;
    private final int simulateMovementAt;
    private final CameraBackendRegistry cameraBackendRegistry;
    private final CcapiRestTemplateFactory ccapiRestTemplateFactory;

    /** Cache backends together with their transport identity and owned cleanup action. */
    private final Map<String, CachedBackend> cache = new ConcurrentHashMap<>();

    // Current USB discovery always opens the first physical Canon device.
    private final java.util.Set<String> usbProfiles = new java.util.HashSet<>();
    private PtpCameraBackend usb;

    public CameraBackendFactory(
            @Value("${camera.mock.delay-ms:50}") long mockDelayMs,
            @Value("${camera.mock.simulate-timeout-after-frames:0}") int simulateTimeoutAfterFrames,
            @Value("${camera.mock.simulate-disconnect-after-frames:0}") int simulateDisconnectAfterFrames,
            @Value("${camera.mock.simulate-empty-frame-at:0}") int simulateEmptyFrameAt,
            @Value("${camera.mock.simulate-movement-at:0}") int simulateMovementAt,
            CameraBackendRegistry cameraBackendRegistry,
            CcapiRestTemplateFactory ccapiRestTemplateFactory,
            CameraProfileService profiles) {
        this.profiles = profiles;
        this.mockDelayMs = mockDelayMs;
        this.simulateTimeoutAfterFrames = simulateTimeoutAfterFrames;
        this.simulateDisconnectAfterFrames = simulateDisconnectAfterFrames;
        this.simulateEmptyFrameAt = simulateEmptyFrameAt;
        this.simulateMovementAt = simulateMovementAt;
        this.cameraBackendRegistry = cameraBackendRegistry;
        this.ccapiRestTemplateFactory = ccapiRestTemplateFactory;
    }

    /**
     * Returns a backend matching the profile's current transport configuration.
     *
     * <p>Creation happens inside the per-key {@link ConcurrentHashMap#compute}
     * operation. If replacement fails, the previous mapping remains installed and
     * its transport is not closed.</p>
     */
    public CameraBackend getBackend(CameraProfile profile) {
        Objects.requireNonNull(profile, "profile");
        return profiles.whileCurrent(profile, () -> resolveCurrent(profile));
    }

    /** Creates an independent simulator with the configured mock delay and failure modes. */
    public MockCameraBackend createMockBackend() {
        return new MockCameraBackend(mockDelayMs, simulateTimeoutAfterFrames,
                simulateDisconnectAfterFrames, simulateEmptyFrameAt, simulateMovementAt);
    }

    private CameraBackend resolveCurrent(CameraProfile profile) {
        if ("canon-usb".equals(CameraBackendTypes.canonical(profile.backendType()))) {
            synchronized (usbProfiles) {
                if (usb != null && !usb.isTransportOpen()) closeUsb();
                if (usb == null) usb = PtpCameraBackendFactory.createUsbBackend();
                usbProfiles.add(profile.id());
                return usb;
            }
        }
        BackendFingerprint desiredFingerprint = fingerprint(profile);
        AtomicReference<CachedBackend> retired = new AtomicReference<>();

        CachedBackend selected = cache.compute(profile.id(), (profileId, existing) -> {
            if (existing != null && existing.fingerprint().equals(desiredFingerprint)) {
                return existing;
            }
            CachedBackend replacement = createBackend(profile, desiredFingerprint);
            retired.set(existing);
            return replacement;
        });

        CachedBackend previous = retired.get();
        if (previous != null) {
            log.info("Replacing cached camera backend for profile '{}' after configuration change",
                    profile.id());
            closeSafely(profile.id(), previous);
        }
        return selected.backend();
    }

    /** Distinct profiles can share a CCAPI feed only for the same unauthenticated transport. */
    public boolean shareUnauthenticatedCcapiTransport(CameraProfile left, CameraProfile right) {
        if (!"canon-ccapi".equals(CameraBackendTypes.canonical(left.backendType()))
                || !"canon-ccapi".equals(CameraBackendTypes.canonical(right.backendType()))) return false;
        BackendFingerprint first = fingerprint(left);
        return first.credentialState() != null && !first.credentialState().credentialsConfigured()
                && first.equals(fingerprint(right));
    }

    /** Removes and closes a cached backend so later access creates a fresh transport. */
    public void evict(String profileId) {
        synchronized (usbProfiles) {
            if (usbProfiles.contains(profileId)) closeUsb();
        }
        CachedBackend removed = cache.remove(profileId);
        if (removed != null) {
            closeSafely(profileId, removed);
        }
    }

    /** Releases all per-profile HTTP clients and credential copies during shutdown. */
    @PreDestroy
    public void close() {
        synchronized (usbProfiles) { closeUsb(); }
        cache.forEach(this::closeSafely);
        cache.clear();
    }

    /** Caller holds the USB monitor. An alias eviction releases the physical session for rediscovery. */
    private void closeUsb() {
        if (usb == null) return;
        try {
            usb.getCamera().close();
        } finally {
            usb = null;
            usbProfiles.clear();
        }
    }

    private BackendFingerprint fingerprint(CameraProfile profile) {
        String type = CameraBackendTypes.canonical(profile.backendType());
        if ("mock".equals(type) || "canon-usb".equals(type)) {
            return BackendFingerprint.unmanaged(type, "");
        }
        if ("folder".equals(type)) {
            return BackendFingerprint.unmanaged(type, normalizedFolder(profile).toString());
        }
        if ("canon-ccapi".equals(type)) {
            return BackendFingerprint.ccapi(type, ccapiRestTemplateFactory.fingerprint(profile, ccapiBaseUri(profile)));
        }
        if (cameraBackendRegistry.findByType(type).isPresent()) return BackendFingerprint.unmanaged(type, "plugin");
        throw new IllegalArgumentException("Unknown camera backend type");
    }

    private CachedBackend createBackend(
            CameraProfile profile,
            BackendFingerprint plannedFingerprint) {
        String type = CameraBackendTypes.canonical(profile.backendType());
        if ("mock".equals(type)) {
            log.info("Creating MockCameraBackend for profile '{}' ({})", profile.name(), profile.id());
            return CachedBackend.unmanaged(createMockBackend(), plannedFingerprint);
        }
        if ("folder".equals(type)) {
            Path folderPath = normalizedFolder(profile);
            if (!folderPath.toFile().isDirectory()) {
                log.warn("FolderCameraBackend: path does not exist or is not a directory: {}", folderPath);
            }
            log.info("Creating FolderCameraBackend for profile '{}' ({}) → {}",
                    profile.name(), profile.id(), folderPath);
            return CachedBackend.unmanaged(
                    new FolderCameraBackend(folderPath), plannedFingerprint);
        }

        if (!"canon-ccapi".equals(type)) {
            CameraBackendPlugin pluginBackend = cameraBackendRegistry.findByType(type)
                    .orElseThrow(() -> new IllegalArgumentException("Camera backend plugin is unavailable"));
            log.info("Using external CameraBackendPlugin '{}' for profile '{}' ({})",
                    type, profile.name(), profile.id());
            return CachedBackend.unmanaged(pluginBackend, plannedFingerprint);
        }

        CcapiTransportCreation creation =
                ccapiRestTemplateFactory.createWithFingerprint(profile, ccapiBaseUri(profile));
        CcapiTransport transport = creation.transport();
        try {
            log.info("Creating CanonCcapiProductionBackend for profile '{}' ({})",
                    profile.name(), profile.id());
            CameraBackend backend = new CanonCcapiProductionBackend(
                    profile.id(),
                    creation.fingerprint().baseUri().toString(),
                    transport.restTemplate());
            BackendFingerprint actualFingerprint =
                    BackendFingerprint.ccapi(type, creation.fingerprint());
            return new CachedBackend(backend, transport::close, actualFingerprint);
        } catch (RuntimeException exception) {
            transport.close();
            throw exception;
        }
    }

    private static Path normalizedFolder(CameraProfile profile) {
        String path = profile.host();
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException(
                    "Profile '" + profile.name()
                            + "': host field must contain a valid folder path for folder backend");
        }
        return Path.of(path).toAbsolutePath().normalize();
    }

    private static URI ccapiBaseUri(CameraProfile profile) {
        String host = profile.host();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException(
                    "Profile '" + profile.name() + "': host is required for canon-ccapi");
        }
        String trimmed = host.trim();
        boolean explicitScheme = trimmed.contains("://");
        URI uri = URI.create(explicitScheme ? trimmed : "http://" + trimmed);
        if (!explicitScheme && uri.getPort() < 0) {
            // Apply the camera default to the authority, never to the path.
            uri = org.springframework.web.util.UriComponentsBuilder.fromUri(uri).port(8080).build(true).toUri();
        }
        return CcapiRestTemplateFactory.normalizeBaseUri(uri);
    }

    private void closeSafely(String profileId, CachedBackend cachedBackend) {
        try {
            cachedBackend.close();
        } catch (RuntimeException exception) {
            log.warn("Failed to close camera transport for profile '{}'", profileId, exception);
        }
    }

    private record BackendFingerprint(
            String backendType,
            String location,
            CcapiAuthenticationProperties.CredentialState credentialState) {

        private BackendFingerprint {
            Objects.requireNonNull(backendType, "backendType");
            Objects.requireNonNull(location, "location");
        }

        private static BackendFingerprint unmanaged(String type, String location) {
            return new BackendFingerprint(type, location, null);
        }

        private static BackendFingerprint ccapi(
                String type,
                CcapiTransportFingerprint fingerprint) {
            return new BackendFingerprint(
                    type,
                    fingerprint.baseUri().toString(),
                    fingerprint.credentialState());
        }
    }

    private record CachedBackend(
            CameraBackend backend,
            Runnable closeAction,
            BackendFingerprint fingerprint) {

        private CachedBackend {
            Objects.requireNonNull(backend, "backend");
            Objects.requireNonNull(closeAction, "closeAction");
            Objects.requireNonNull(fingerprint, "fingerprint");
        }

        private static CachedBackend unmanaged(
                CameraBackend backend,
                BackendFingerprint fingerprint) {
            return new CachedBackend(backend, () -> { }, fingerprint);
        }

        private void close() {
            closeAction.run();
        }
    }
}
