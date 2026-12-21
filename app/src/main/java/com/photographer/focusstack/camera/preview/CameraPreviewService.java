package com.photographer.focusstack.camera.preview;

import com.photographer.focusstack.camera.backend.CameraBackendFactory;
import com.photographer.focusstack.camera.backend.CalibrationExposure;
import com.photographer.focusstack.camera.service.CalibrationProfiles.Key;
import com.photographer.focusstack.camera.backend.CameraBackendTypes;
import com.photographer.focusstack.camera.exception.CameraOperationException;
import com.photographer.focusstack.camera.service.CameraProfileService;
import com.photographer.focusstack.camera.session.*;
import com.photographer.focusstack.common.camera.*;
import com.photographer.focusstack.common.model.CameraProfile;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One serial reader and one replaceable frame per physical device. No per-viewer frame queues. */
@Service
public final class CameraPreviewService implements CameraShutdownParticipant {
    private static final long IDLE = Duration.ofSeconds(5).toNanos();
    private static final long STALE = Duration.ofSeconds(2).toNanos();
    private static final int MAX_CAMERAS = 4;
    private static final int MAX_VIEWERS = 32;

    public record Result(String state, String sequence, LiveViewFrame frame) {
        static Result state(String state) { return new Result(state, "", null); }
    }

    private record Failure(String state, long at) {}

    private static final class Feed {
        final CameraProfile profile;
        final CameraSessionLease lease;
        final String generation = UUID.randomUUID().toString();
        final Map<String, Long> viewers = new HashMap<>();
        Thread thread;
        boolean stopping;
        volatile boolean exposureRequested;
        volatile long measuredAt;
        volatile CalibrationExposure.Exposure exposure;
        volatile CameraInfo cameraInfo;
        long lastFrameAt;
        long sequence;
        Result latest = Result.state("waiting");

        Feed(CameraProfile profile, CameraSessionLease lease) {
            this.profile = profile;
            this.lease = lease;
        }
    }

    private final Map<Object, Feed> feeds = new HashMap<>();
    private final LinkedHashMap<Object, Failure> failures = new LinkedHashMap<>();
    private final CameraProfileService profiles;
    private final CameraBackendFactory factory;
    private final CameraLeaseIdentityProvider identities;
    private final CameraSessionLeaseManager leases;
    private final LongSupplier nanoTime;
    private final ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("camera-preview-expiry").factory());
    private boolean closed;

    @Autowired
    public CameraPreviewService(CameraProfileService profiles, CameraBackendFactory factory,
                                CameraLeaseIdentityProvider identities, CameraSessionLeaseManager leases) {
        this(profiles, factory, identities, leases, System::nanoTime);
    }

    CameraPreviewService(CameraProfileService profiles, CameraBackendFactory factory,
                         CameraLeaseIdentityProvider identities, CameraSessionLeaseManager leases, LongSupplier clock) {
        this.profiles = profiles;
        this.factory = factory;
        this.identities = identities;
        this.leases = leases;
        this.nanoTime = clock;
        expiry.scheduleWithFixedDelay(this::expire, 1, 1, TimeUnit.SECONDS);
    }

    public Result poll(String id, String viewer, String after) {
        CameraProfile profile = profiles.getProfile(id);
        var identity = identities.resolve(profile);
        if (identity.isEmpty() && !("mock".equals(CameraBackendTypes.canonical(profile.backendType()))
                || "folder".equals(CameraBackendTypes.canonical(profile.backendType())))) {
            return Result.state("unsupported");
        }
        Object key = identity.<Object>map(k -> k).orElse(id);
        synchronized (this) {
            if (closed) return Result.state("disconnected");
            long now = nanoTime.getAsLong();
            Feed feed = feeds.get(key);
            if (feed == null) {
                Failure failure = failures.get(key);
                if (failure != null && now - failure.at() < IDLE) return Result.state(failure.state());
                if (feeds.size() == MAX_CAMERAS) return Result.state("busy");
                String owner = UUID.randomUUID().toString();
                CameraSessionLease lease;
                try {
                    lease = identity.map(k -> leases.acquire(new CameraLeaseRequest(k, CameraWorkflowType.LIVE_VIEW,
                            owner, owner, Duration.ofMinutes(5)))).orElseGet(CameraSessionLease::noop);
                } catch (CameraSessionConflictException busy) {
                    return Result.state("busy");
                }
                feed = start(key, profile, lease);
            }
            if (feed.stopping || !compatible(feed.profile, profile)) return Result.state("busy");
            if (!feed.viewers.containsKey(viewer) && feed.viewers.size() == MAX_VIEWERS) return Result.state("busy");
            feed.viewers.put(viewer, now);
            if (feed.latest.frame() != null && now - feed.lastFrameAt >= STALE) return Result.state("stale");
            if (feed.latest.frame() != null && feed.latest.sequence().equals(after)) return Result.state("unchanged");
            return feed.latest;
        }
    }

    private boolean compatible(CameraProfile active, CameraProfile requested) {
        return active.equals(requested) || ("canon-usb".equals(CameraBackendTypes.canonical(active.backendType()))
                && "canon-usb".equals(CameraBackendTypes.canonical(requested.backendType())))
                || factory.shareUnauthenticatedCcapiTransport(active, requested);
    }

    private Feed start(Object key, CameraProfile profile, CameraSessionLease lease) {
        var feed = new Feed(profile, lease);
        try {
            feed.thread = Thread.ofVirtual().name("camera-preview").unstarted(() -> produce(key, feed));
            feeds.put(key, feed);
            feed.thread.start();
            return feed;
        } catch (RuntimeException | Error failed) {
            feeds.remove(key);
            lease.close();
            throw failed;
        }
    }

    /** Snapshot readers may borrow a frame without extending demand. Null means use the legacy snapshot path. */
    public synchronized LiveViewFrame cachedSnapshot(CameraProfile profile) {
        Feed feed = feeds.get(identities.resolve(profile).<Object>map(k -> k).orElse(profile.id()));
        if (feed == null || !compatible(feed.profile, profile)) return null;
        if (!feed.stopping && feed.latest.frame() != null && nanoTime.getAsLong() - feed.lastFrameAt < STALE) {
            return feed.latest.frame();
        }
        return new LiveViewFrame(new byte[0], 0, 0, java.time.Instant.now(), "image/jpeg");
    }

    /** Request a sample on the existing reader thread, preserving exclusive camera access. */
    public Key calibrationKey(String id) {
        CameraProfile profile = profiles.getProfile(id);
        Object key = identities.resolve(profile).<Object>map(k -> k).orElse(id);
        synchronized (this) {
            Feed feed = feeds.get(key);
            if (feed == null || feed.stopping || !compatible(feed.profile, profile)) return null;
            feed.exposureRequested = true;
            var current = feed.exposure;
            long now = nanoTime.getAsLong();
            if (current == null || feed.latest.frame() == null || now - feed.lastFrameAt >= STALE
                    || now - feed.measuredAt >= STALE) return null;
            return Key.of(id, feed.cameraInfo, current.iso(), current.aperture(), current.zoom());
        }
    }

    private void sampleExposure(Feed feed, CameraBackend backend) {
        feed.exposureRequested = false;
        try {
            var current = CalibrationExposure.forCamera(backend).current();
            if (feed.cameraInfo == null || "ccapi-camera".equals(feed.cameraInfo.id())) {
                feed.cameraInfo = backend.getInfo();
            }
            feed.exposure = current;
            feed.measuredAt = nanoTime.getAsLong();
        } catch (RuntimeException unavailable) {
            feed.exposure = null;
        }
    }

    public void detach(String id, String viewer) {
        CameraProfile profile = profiles.getProfile(id);
        Object key = identities.resolve(profile).<Object>map(k -> k).orElse(id);
        synchronized (this) {
            Feed feed = feeds.get(key);
            if (feed != null && feed.viewers.remove(viewer) != null && feed.viewers.isEmpty()) stop(feed);
        }
    }

    synchronized void expire() {
        long now = nanoTime.getAsLong();
        failures.values().removeIf(f -> now - f.at() >= IDLE);
        for (Feed feed : feeds.values()) {
            feed.viewers.values().removeIf(last -> now - last >= IDLE);
            if (feed.viewers.isEmpty()) stop(feed);
        }
    }

    private void stop(Feed feed) {
        if (!feed.stopping) {
            feed.stopping = true;
            feed.latest = Result.state("waiting");
            feed.thread.interrupt();
        }
    }

    private void produce(Object key, Feed feed) {
        CameraBackend backend = null;
        String failure = null;
        boolean started = false;
        try {
            if (!feed.profile.equals(profiles.getProfile(feed.profile.id()))) return;
            backend = factory.getBackend(feed.profile);
            if (!backend.supports(Operation.LIVE_VIEW)) {
                failure = "unsupported";
                return;
            }
            while (!Thread.currentThread().isInterrupted()) {
                synchronized (this) { if (feed.stopping) return; }
                if (feed.exposureRequested) sampleExposure(feed, backend);
                started = true;
                LiveViewFrame frame = PreviewImage.validate(backend.getLiveView());
                synchronized (this) {
                    if (feed.stopping) return;
                    if (frame == null) {
                        feed.latest = Result.state("waiting");
                    } else {
                        feed.lastFrameAt = nanoTime.getAsLong();
                        feed.latest = new Result("live", feed.generation + "-" + ++feed.sequence, frame);
                    }
                }
                Thread.sleep(100);
            }
        } catch (InterruptedException cancelled) {
            // The thread must be able to run the transport stop even after an interrupt.
        } catch (CameraOperationException operation) {
            failure = switch (operation.reason()) {
                case DEVICE_BUSY, DURING_SHOOTING_OR_RECORDING, TAKEN_IN_PREPARATION -> "busy";
                case ENDPOINT_NOT_FOUND, METHOD_NOT_ALLOWED, MODE_NOT_SUPPORTED -> "unsupported";
                default -> "disconnected";
            };
        } catch (UnsupportedOperationException unsupported) {
            failure = "unsupported";
        } catch (RuntimeException failed) {
            failure = "disconnected";
        } finally {
            synchronized (this) {
                if (feed.stopping) failure = null;
                feed.stopping = true;
                feed.latest = Result.state("waiting");
                Thread.interrupted();
            }
            try {
                if (started) backend.stopLiveView();
            } catch (RuntimeException stopFailure) {
                failure = "disconnected";
            } finally {
                try {
                    // A disconnected USB handle must be closed before discovery can reopen the camera.
                    if (backend != null && "disconnected".equals(failure) && "canon-usb".equals(CameraBackendTypes.canonical(feed.profile.backendType()))) {
                        factory.evict(feed.profile.id());
                    }
                } finally {
                    finish(key, feed, failure);
                }
            }
        }
    }

    private synchronized void finish(Object key, Feed feed, String failure) {
        feed.lease.close();
        feeds.remove(key);
        if (failure != null && !closed) {
            failures.put(key, new Failure(failure, nanoTime.getAsLong()));
            if (failures.size() > 32) failures.pollFirstEntry();
        }
    }

    @Override public synchronized int activeCameraExecutions() { return feeds.size(); }

    @PreDestroy
    @Override public synchronized void requestCameraShutdown() {
        closed = true;
        expiry.shutdownNow();
        feeds.values().forEach(this::stop);
        failures.clear();
    }
}
