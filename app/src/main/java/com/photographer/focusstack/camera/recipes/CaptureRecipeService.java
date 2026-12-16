package com.photographer.focusstack.camera.recipes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.photographer.focusstack.camera.backend.CameraBackendFactory;
import com.photographer.focusstack.camera.backend.CameraBackendTypes;
import com.photographer.focusstack.camera.service.CameraProfileService;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.session.*;
import com.photographer.focusstack.capture.CaptureRecipe;
import com.photographer.focusstack.capture.RecipeCaptureService;
import com.photographer.focusstack.capture.ExposureRestoreException;
import com.photographer.focusstack.common.camera.CameraBackend;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Durable recipe definitions/history; each execution retains one camera lease. */
@Service
public final class CaptureRecipeService implements AutoCloseable, CameraShutdownParticipant {
    private static final int MAX_RECORDS = 1000;
    private static final int MAX_FRAME_BYTES = 128 * 1024 * 1024;
    private static final long MAX_RUN_BYTES = 4L * 1024 * 1024 * 1024;
    private final CameraProfileService profiles;
    private final CameraBackendFactory backends;
    private final CameraSessionLeaseManager leases;
    private final CameraLeaseIdentityProvider identities;
    private final FrameDataStore frameStore;
    private final Path root;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Definition> definitions = new ConcurrentHashMap<>();
    private final Map<String, RunRecord> runs = new ConcurrentHashMap<>();
    private final Map<String, Active> active = new ConcurrentHashMap<>();
    private final Semaphore capacity = new Semaphore(2);
    private final ExecutorService workers = Executors.newFixedThreadPool(2,
            Thread.ofPlatform().name("capture-recipe-", 0).daemon(true).factory());
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private FileChannel lockChannel;
    private FileLock lock;

    public record Definition(String id, String owner, CaptureRecipe recipe) { }
    public record SavedRecipe(String id, CaptureRecipe recipe) { }
    public record FrameView(String id, String fileName, long bytes, String sha256,
                            int index, int repeat, int step, double evOffset, Double acknowledgedEv,
                            PortraitSequence.Timing timing) {
        public FrameView(String id, String fileName, long bytes, String sha256,
                         int index, int repeat, int step, double evOffset, Double acknowledgedEv) {
            this(id, fileName, bytes, sha256, index, repeat, step, evOffset, acknowledgedEv, null);
        }
    }
    public record RunRecord(String id, String owner, String cameraId, CaptureRecipe recipe,
                            String startedAt, String status, String failureCode, List<FrameView> frames,
                            PortraitSequence.Spec portrait) {
        public RunRecord(String id, String owner, String cameraId, CaptureRecipe recipe, String startedAt,
                         String status, String failureCode, List<FrameView> frames) {
            this(id, owner, cameraId, recipe, startedAt, status, failureCode, frames, null);
        }
    }
    public record RunView(String id, String cameraId, CaptureRecipe recipe, String startedAt,
                          String status, String failureCode, int completedFrames, List<FrameView> frames,
                          String portraitPhase, String calibrationId, Long windowMillis) { }
    public record PendingFrame(String id, String runId) { }
    private record Active(AtomicBoolean cancelled, CameraBackend backend, CameraSessionLease lease) { }

    public CaptureRecipeService(CameraProfileService profiles, CameraBackendFactory backends,
                                CameraSessionLeaseManager leases, CameraLeaseIdentityProvider identities,
                                FrameDataStore frameStore,
                                @Value("${focusstack.recipes.root:./data/recipes}") String directory) {
        this.profiles = profiles;
        this.backends = backends;
        this.leases = leases;
        this.identities = identities;
        this.frameStore = frameStore;
        this.root = Path.of(directory).toAbsolutePath().normalize();
        try {
            ensurePrivateDirectory(root);
            ensurePrivateDirectory(root.resolve("definitions"));
            ensurePrivateDirectory(root.resolve("runs"));
            ensurePrivateDirectory(root.resolve("pending"));
            lockChannel = FileChannel.open(root.resolve("owner.lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("Recipe directory already in use");
            clearStaged(root, "capture-*.part");
            for (String folder : List.of("definitions", "runs", "pending")) {
                clearStaged(root.resolve(folder), "journal-*.part");
            }
            load("definitions", Definition.class).forEach(value -> definitions.put(value.id(), value));
            for (RunRecord run : load("runs", RunRecord.class)) {
                RunRecord restored = run.status().equals("RUNNING")
                        ? new RunRecord(run.id(), run.owner(), run.cameraId(), run.recipe(), run.startedAt(),
                                "INTERRUPTED", "APPLICATION_RESTARTED", List.copyOf(run.frames()), run.portrait()) : run;
                runs.put(restored.id(), restored);
                if (restored != run) write("runs", restored.id(), restored);
            }
            for (PendingFrame pending : load("pending", PendingFrame.class)) {
                if (!pending.id().matches("[a-f0-9-]{36}") || !pending.runId().matches("[a-f0-9-]{36}")) {
                    throw new IOException("Invalid pending frame identity");
                }
                var run = runs.get(pending.runId());
                if (run == null || run.frames().stream().noneMatch(frame -> frame.id().equals(pending.id()))) {
                    frameStore.discard(pending.id());
                }
                Files.deleteIfExists(root.resolve("pending").resolve(pending.id() + ".json"));
            }
        } catch (IOException | RuntimeException failure) {
            try { if (lockChannel != null) lockChannel.close(); } catch (IOException ignored) { }
            workers.shutdownNow();
            throw new IllegalStateException("Recipe storage is unavailable", failure);
        }
    }

    public synchronized SavedRecipe save(String owner, CaptureRecipe recipe) {
        requireOwner(owner);
        if (recipe == null) throw new IllegalArgumentException("Recipe is required");
        if (definitions.size() >= MAX_RECORDS) throw busy("Recipe definition limit reached");
        String id = UUID.randomUUID().toString();
        var definition = new Definition(id, owner, recipe);
        write("definitions", id, definition);
        definitions.put(id, definition);
        return new SavedRecipe(id, recipe);
    }

    public List<SavedRecipe> listRecipes(String owner) {
        requireOwner(owner);
        return definitions.values().stream().filter(value -> value.owner().equals(owner))
                .sorted(Comparator.comparing(value -> value.recipe().name()))
                .map(value -> new SavedRecipe(value.id(), value.recipe())).toList();
    }

    public synchronized void deleteRecipe(String owner, String id) {
        Definition definition = definition(owner, id);
        try {
            Files.delete(root.resolve("definitions").resolve(definition.id() + ".json"));
            definitions.remove(id);
        } catch (IOException failure) { throw new UncheckedIOException("Recipe could not be deleted", failure); }
    }

    public RunView start(String owner, String recipeId, String cameraId) {
        return start(owner, cameraId, definition(owner, recipeId).recipe(), null);
    }

    RunView startPortrait(String owner, String cameraId, PortraitSequence.Spec spec) {
        return start(owner, cameraId, spec.recipe(), spec);
    }

    private RunView start(String owner, String cameraId, CaptureRecipe recipe, PortraitSequence.Spec portrait) {
        requireOwner(owner);
        if (cameraId == null || cameraId.isBlank() || cameraId.length() > 200) {
            throw new IllegalArgumentException("Camera profile is required");
        }
        if (stopping.get() || runs.size() >= MAX_RECORDS || !capacity.tryAcquire()) {
            throw busy("Recipe execution capacity is unavailable");
        }
        String id = UUID.randomUUID().toString();
        CameraSessionLease lease = null;
        try {
            var profile = profiles.getProfile(cameraId);
            var identity = identities.resolve(profile);
            if (identity.isEmpty() && !"folder".equals(CameraBackendTypes.canonical(profile.backendType()))) {
                throw new UnsupportedOperationException("This camera backend has no physical ownership identity");
            }
            if (portrait != null) {
                String key = identity.orElseThrow(() -> new UnsupportedOperationException("Camera identity required")).redactedId();
                if (portrait.testing()) {
                    portrait = new PortraitSequence.Spec(portrait.grid(), null, portrait.indices(), 0, null, key, null, null, Map.of(), null);
                } else if (!key.equals(portrait.cameraKey())) {
                    throw new IllegalArgumentException("The camera profile changed. Calibrate again");
                }
            }
            lease = identity.map(key -> leases.acquire(new CameraLeaseRequest(
                    key, CameraWorkflowType.CAPTURE_RECIPE, id, "recipe:" + id, Duration.ofHours(6))))
                    .orElseGet(CameraSessionLease::noop);
            var backend = backends.getBackend(profile);
            var execution = new Active(new AtomicBoolean(), backend, lease);
            var run = new RunRecord(id, owner, cameraId, recipe, Instant.now().toString(),
                    "RUNNING", null, List.of(), portrait);
            synchronized (this) {
                if (stopping.get()) throw busy("Recipe service is stopping");
                if (runs.size() >= MAX_RECORDS) throw busy("Recipe history limit reached");
                write("runs", id, run);
                runs.put(id, run);
                active.put(id, execution);
                workers.execute(() -> execute(run, execution));
            }
            return get(owner, id);
        } catch (RuntimeException failure) {
            active.remove(id);
            if (lease != null) lease.close();
            capacity.release();
            if (runs.containsKey(id)) terminal(id, "FAILED", "START_FAILED");
            throw failure;
        }
    }

    private void execute(RunRecord run, Active execution) {
        String status = "COMPLETED";
        String failureCode = null;
        try {
            long started = System.nanoTime();
            BooleanSupplier cancelled = () -> stopping.get() || execution.cancelled().get()
                    || System.nanoTime() - started >= Duration.ofHours(6).toNanos();
            if (run.portrait() == null) {
                new RecipeCaptureService().execute(execution.backend(), run.recipe(), cancelled,
                        frame -> persistFrame(run.id(), frame, null));
            } else {
                new PortraitSequence(run.portrait(), cancelled, (frame, timing) -> persistFrame(run.id(), frame, timing))
                        .execute(execution.backend());
            }
            if (execution.cancelled().get()) status = "CANCELLED";
        } catch (CancellationException cancelled) {
            status = ExposureRestoreException.occurred(cancelled) ? "FAILED" : "CANCELLED";
            if (status.equals("FAILED")) failureCode = "EXPOSURE_RESTORE_FAILED";
        } catch (RuntimeException failure) {
            status = "FAILED";
            failureCode = ExposureRestoreException.occurred(failure)
                    ? "EXPOSURE_RESTORE_FAILED"
                    : failure instanceof PortraitSequence.Stopped ? failure.getMessage()
                    : failure instanceof UnsupportedOperationException ? "CAPABILITY_UNAVAILABLE"
                    : failure instanceof IllegalArgumentException ? "RECIPE_UNSUPPORTED" : "CAPTURE_OR_STORAGE_FAILED";
        } finally {
            try {
                execution.backend().stopLiveView();
            } catch (RuntimeException cleanup) {
                status = "FAILED";
                if (!"EXPOSURE_RESTORE_FAILED".equals(failureCode)) failureCode = "CAMERA_CLEANUP_FAILED";
            } finally {
                execution.lease().close();
                try { terminal(run.id(), status, failureCode); }
                finally { active.remove(run.id()); capacity.release(); }
            }
        }
    }

    private synchronized void persistFrame(String runId, RecipeCaptureService.Frame frame, PortraitSequence.Timing timing) {
        byte[] data = frame.capture().imageData();
        RunRecord run = runs.get(runId);
        if (data == null || data.length == 0 || data.length > MAX_FRAME_BYTES
                || run.frames().stream().mapToLong(FrameView::bytes).sum() + data.length > MAX_RUN_BYTES) {
            throw new IllegalStateException("Captured original is empty or exceeds the recipe storage limit");
        }
        String id = UUID.randomUUID().toString();
        Path temporary = null;
        try {
            temporary = Files.createTempFile(root, "capture-", ".part");
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var buffer = ByteBuffer.wrap(data);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
            // Persist intent before the independently committed frame. On restart the manifest
            // determines whether this frame was published or must be discarded.
            write("pending", id, new PendingFrame(id, runId));
            frameStore.putFile(id, frame.capture().fileName(), temporary);
            var stored = frameStore.getOriginalFrame(id);
            if (stored == null || Files.size(stored.path()) != data.length) throw new IOException("Original was not retained");
            var frames = new ArrayList<>(run.frames());
            frames.add(new FrameView(id, stored.fileName(), data.length, digest, frame.index(), frame.repeat(),
                    frame.step(), frame.evOffset(), frame.acknowledgedEv(), timing));
            var updated = new RunRecord(run.id(), run.owner(), run.cameraId(), run.recipe(), run.startedAt(),
                    run.status(), run.failureCode(), List.copyOf(frames), run.portrait());
            write("runs", runId, updated);
            runs.put(runId, updated);
            try { Files.deleteIfExists(root.resolve("pending").resolve(id + ".json")); }
            catch (IOException ignored) { /* The startup reconciler can safely finish this. */ }
        } catch (IOException | java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Captured original could not be retained", failure);
        } finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
    }

    private synchronized void terminal(String id, String status, String failureCode) {
        var run = runs.get(id);
        var updated = new RunRecord(run.id(), run.owner(), run.cameraId(), run.recipe(), run.startedAt(),
                status, failureCode, List.copyOf(run.frames()), run.portrait());
        write("runs", id, updated);
        runs.put(id, updated);
    }

    public RunView get(String owner, String id) { return view(ownedRun(owner, id), true); }

    public List<RunView> listRuns(String owner) {
        requireOwner(owner);
        return runs.values().stream().filter(run -> run.owner().equals(owner))
                .sorted(Comparator.comparing(RunRecord::startedAt).reversed()).limit(100)
                .map(run -> view(run, false)).toList();
    }

    public void cancel(String owner, String id) {
        ownedRun(owner, id);
        Active execution = active.get(id);
        if (execution != null) execution.cancelled().set(true);
    }

    public FrameDataStore.OriginalFrame original(String owner, String id, String frameId) {
        var run = ownedRun(owner, id);
        if (run.frames().stream().noneMatch(frame -> frame.id().equals(frameId))) throw missing();
        var original = frameStore.getOriginalFrame(frameId);
        if (original == null) throw missing();
        return original;
    }

    public synchronized void requestCameraShutdown() {
        stopping.set(true);
        active.values().forEach(execution -> execution.cancelled().set(true));
    }

    public int activeCameraExecutions() { return active.size(); }

    @Override @PreDestroy
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        requestCameraShutdown();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Camera recipe shutdown is still waiting for a camera operation");
            }
            if (lock != null) lock.release();
            if (lockChannel != null) lockChannel.close();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Recipe shutdown interrupted");
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private Definition definition(String owner, String id) {
        requireOwner(owner);
        var definition = definitions.get(id);
        if (definition == null || !definition.owner().equals(owner)) throw missing();
        return definition;
    }

    private RunRecord ownedRun(String owner, String id) {
        requireOwner(owner);
        var run = runs.get(id);
        if (run == null || !run.owner().equals(owner)) throw missing();
        return run;
    }

    RunRecord completedPortrait(String owner, String id, boolean calibration) {
        RunRecord run = ownedRun(owner, id);
        if (run.portrait() == null || run.portrait().testing() != calibration) throw missing();
        if (!"COMPLETED".equals(run.status()) || run.frames().size() != run.portrait().indices().size()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The portrait run did not complete");
        }
        return run;
    }

    private static RunView view(RunRecord run, boolean includeFrames) {
        var spec = run.portrait();
        return new RunView(run.id(), run.cameraId(), run.recipe(), run.startedAt(),
                run.status(), run.failureCode(), run.frames().size(), includeFrames ? run.frames() : List.of(),
                spec == null ? null : spec.testing() ? "CALIBRATION" : "FINAL",
                spec == null ? null : spec.calibrationId(),
                spec == null || spec.testing() || run.frames().isEmpty() ? null
                        : run.frames().getLast().timing().triggerOffsetMillis());
    }

    private <T> List<T> load(String folder, Class<T> type) throws IOException {
        List<T> result = new ArrayList<>();
        try (var files = Files.newDirectoryStream(root.resolve(folder), "*.json")) {
            for (Path file : files) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 1_048_576
                        // Recover the two worker slots from older concurrent admission, but
                        // reject further starts until history is below the normal limit.
                        || result.size() >= MAX_RECORDS + (folder.equals("runs") ? 2 : 0)) {
                    throw new IOException("Invalid recipe journal");
                }
                try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                    result.add(json.readValue(stream, type));
                }
            }
        }
        return result;
    }

    private void write(String folder, String id, Object value) {
        if (!id.matches("[a-f0-9-]{36}")) throw new IllegalArgumentException("Invalid recipe identity");
        Path temporary = null;
        try {
            byte[] data = json.writeValueAsBytes(value);
            if (data.length > 1_048_576) throw new IOException("Recipe journal exceeds its limit");
            Path directory = root.resolve(folder);
            temporary = Files.createTempFile(directory, "journal-", ".part");
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var buffer = ByteBuffer.wrap(data);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temporary, directory.resolve(id + ".json"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            // Directory fsync is available on Unix; Windows does not expose it through FileChannel.
            try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
            catch (java.nio.file.AccessDeniedException ignored) { }
        } catch (IOException failure) { throw new UncheckedIOException("Recipe journal is unavailable", failure); }
        finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
    }

    private static void ensurePrivateDirectory(Path path) throws IOException {
        for (Path current = path; current != null; current = current.getParent()) {
            if (Files.isSymbolicLink(current)) throw new IOException("Symbolic recipe storage path");
        }
        Files.createDirectories(path);
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid recipe directory");
    }

    /** Called only while holding the exclusive store lock; these names belong to this writer. */
    private static void clearStaged(Path directory, String pattern) throws IOException {
        try (var files = Files.newDirectoryStream(directory, pattern)) {
            for (Path file : files) Files.deleteIfExists(file);
        }
    }

    private static void requireOwner(String owner) {
        if (owner == null || owner.isBlank()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static ResponseStatusException busy(String message) {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
    }
}
