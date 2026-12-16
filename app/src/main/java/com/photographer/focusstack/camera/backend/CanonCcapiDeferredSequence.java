package com.photographer.focusstack.camera.backend;

import com.photographer.focusstack.camera.exception.CameraException;
import com.photographer.focusstack.common.camera.CameraMediaProvider.MediaQuery;
import com.photographer.focusstack.common.camera.CameraMediaReference;
import com.photographer.focusstack.common.camera.CaptureResult;
import com.photographer.focusstack.common.camera.CapturedImageFormat;
import com.photographer.focusstack.common.camera.DeferredCaptureProvider;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** One no-AF shutter command per step. Only small added-media events pass between steps. */
final class CanonCcapiDeferredSequence implements DeferredCaptureProvider.DeferredSequence {
    private static final MediaQuery CARD = new MediaQuery(1_000, 100, Set.of());
    private static final long TIMEOUT = Duration.ofSeconds(10).toNanos();
    private record Shot(Instant commandTime, int focus) {}

    private final CanonCcapiMediaClient media;
    private final Runnable shutter;
    private final IntSupplier focus;
    private final int expected;
    private final boolean preferRaw;
    private final Set<String> initialPaths = new HashSet<>();
    private final Set<String> known = new HashSet<>();
    private final Map<String, Shot> shots = new LinkedHashMap<>();
    private boolean finished;

    CanonCcapiDeferredSequence(CanonCcapiMediaClient media, Runnable shutter, IntSupplier focus,
                               int expected, boolean preferRaw) {
        this.media = media;
        this.shutter = shutter;
        this.focus = focus;
        this.expected = expected;
        this.preferRaw = preferRaw;
        // Drain old additions before the baseline, including events for since-deleted images.
        media.pollAddedMedia();
        for (var item : snapshot()) {
            initialPaths.add(path(item));
            known.add(key(item));
        }
        if (initialPaths.size() + 2 * expected > CARD.maxItems()) {
            throw new CameraException("Insufficient bounded listing capacity for the prepared series");
        }
    }

    @Override
    public void trigger() {
        requireOpen();
        if (shots.size() >= expected) throw new IllegalStateException("Prepared frame count reached");
        checkInterrupted();
        // A failed POST may have fired. Invalidate this sequence until a unique shot is observed.
        finished = true;
        Shot shot = new Shot(Instant.now(), focus.getAsInt());
        shutter.run();
        String key = awaitShot();
        shots.put(key, shot);
        known.add(key);
        finished = false;
    }

    private String awaitShot() {
        long start = System.nanoTime();
        do {
            checkInterrupted();
            String next = null;
            for (var item : media.pollAddedMedia()) {
                String key = key(item);
                if (known.contains(key)) continue; // includes a previous shot's late JPEG/RAW companion
                if (next != null && !next.equals(key)) throw ambiguous();
                next = key;
            }
            if (next != null) return next;
            pause(40);
        } while (System.nanoTime() - start < TIMEOUT);
        throw new CameraException("No distinct camera file confirmed the shutter command");
    }

    @Override
    public void transfer(Consumer<CaptureResult> sink) {
        requireOpen();
        Objects.requireNonNull(sink);
        finished = true;
        if (shots.isEmpty()) return;
        // Give the final RAW/JPEG pair time to appear only AFTER the time-critical sequence.
        pause(CapturedImageFormat.PAIRED_FILE_WAIT.toMillis());
        var originals = originals();
        for (var entry : shots.entrySet()) {
            checkInterrupted();
            var item = originals.get(entry.getKey());
            byte[] data = media.readCaptureOriginal(item);
            Shot shot = entry.getValue();
            sink.accept(new CaptureResult(UUID.randomUUID().toString(), item.fileName(),
                    item.relativePath(), shot.commandTime(), shot.focus(), data.length, data));
        }
    }

    private Map<String, CameraMediaReference> originals() {
        var missing = new HashSet<>(initialPaths);
        Map<String, CameraMediaReference> raw = new HashMap<>();
        Map<String, CameraMediaReference> raster = new HashMap<>();
        for (var item : snapshot()) {
            if (missing.remove(path(item))) continue;
            String key = key(item);
            if (!shots.containsKey(key)) throw ambiguous();
            int priority = CapturedImageFormat.processingPriority(item.fileName());
            if (priority == 0) throw ambiguous();
            if ((priority == 2 ? raw : raster).putIfAbsent(key, item) != null) throw ambiguous();
        }
        if (!missing.isEmpty()) throw ambiguous();
        // Never mix developed RAW and JPEG inputs, or silently substitute a partial set.
        var chosen = (preferRaw && !raw.isEmpty()) || raster.isEmpty() ? raw : raster;
        if (!chosen.keySet().equals(shots.keySet())) throw ambiguous();
        return chosen;
    }

    private List<CameraMediaReference> snapshot() {
        var page = media.listMedia(CARD, true);
        if (page.truncated() || page.totalAvailable() == null || page.items().size() != page.totalAvailable()) {
            throw new CameraException("A complete bounded camera listing is required for deferred capture");
        }
        return page.items();
    }

    // Polling and /contents can advertise different CCAPI versions. Keep card and folder.
    private static String path(CameraMediaReference item) {
        return item.relativePath().substring(item.relativePath().indexOf("/contents/"));
    }

    private static String key(CameraMediaReference item) {
        return CapturedImageFormat.shotKey(path(item));
    }

    private static CameraException ambiguous() {
        return new CameraException("Camera files do not match the prepared portrait exposures");
    }

    private void requireOpen() {
        if (finished) throw new IllegalStateException("Deferred capture sequence is no longer active");
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Camera sequence interrupted");
        }
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Camera sequence interrupted");
    }

    @Override public void close() {
        finished = true;
    }
}
