package com.photographer.focusstack.camera.imports;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.photographer.focusstack.camera.exception.CameraOperationException;
import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import com.photographer.focusstack.camera.session.CameraSessionConflictException;
import com.photographer.focusstack.common.camera.CapturedImageFormat;
import com.photographer.focusstack.common.camera.OriginalMediaProvider;
import com.photographer.focusstack.common.camera.OriginalMediaProvider.Item;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;
import static org.springframework.http.HttpStatus.*;

/** Durable, single-writer queue for camera originals. Camera and backup ownership are independent. */
@Service
public final class OriginalImportService implements AutoCloseable,
        com.photographer.focusstack.camera.session.CameraShutdownParticipant {
    static final int CHUNK = OriginalMediaProvider.MAX_CHUNK;
    static final int MAX_HISTORY = 4096;
    private static final long MAX_BYTES = 1L << 30;
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_ACTIVE = 16;
    private final Path primaryRoot;
    private final Path backupRoot;
    private final DirectCameraControlExecutor control;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(MAX_ACTIVE), Thread.ofPlatform().daemon().name("original-import-", 0).factory());
    private final Map<UUID, Job> jobs = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, Selection> selections = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, Continuation> continuations = new LinkedHashMap<>();
    private final Set<Thread> cameraUsers = new HashSet<>();
    private OriginalStore store;
    private boolean stopping;
    private boolean journalFailed;

    public record Listing(UUID id, String card, String folder, String name, Long size) {}
    public record Browse(List<Listing> items, boolean truncated, UUID nextCursor) {}
    public record Status(UUID id, String camera, String name, String state, long bytes, Long total,
                         String sha256, boolean duplicate, String backup, String error, int attempts, long created) {}
    private record Selection(String owner, String camera, String source, Item item, long expires) {}
    private record Continuation(String owner, String camera, String source, OriginalMediaProvider.Cursor cursor, long expires) {}
    private record CameraCatalog(String identity, OriginalMediaProvider.Catalog catalog) {}

    /** Private journal schema. Never serialized as an API response. */
    static final class Job {
        public UUID id;
        public String owner, camera, source, state, backup, error, sha256;
        public Item item;
        public long bytes, created;
        public Long total;
        public boolean duplicate;
        public int attempts;
        @JsonIgnore transient Thread runner;
        @JsonIgnore transient boolean cancel;

        Status view() {
            return new Status(id, camera, item.name(), state, bytes, total, sha256, duplicate, backup, error, attempts, created);
        }
    }

    public OriginalImportService(DirectCameraControlExecutor control,
            @Value("${camera.original-import.root:${user.home}/.photographer/originals}") String root,
            @Value("${camera.original-import.backup-root:}") String backup) {
        this.control = control;
        primaryRoot = Path.of(root).toAbsolutePath().normalize();
        backupRoot = backup.isBlank() ? null : Path.of(backup).normalize();
    }

    private synchronized void ready() {
        if (stopping || journalFailed) throw problem(SERVICE_UNAVAILABLE, "STORE_UNAVAILABLE");
        if (store != null) return;
        try {
            store = new OriginalStore(primaryRoot, backupRoot);
            for (Job job : store.load()) {
                recover(job);
                jobs.put(job.id, job);
            }
        } catch (IOException | RuntimeException e) {
            jobs.clear();
            if (store != null) {
                try { store.close(); } catch (IOException ignored) { }
                store = null;
            }
            throw problem(SERVICE_UNAVAILABLE, "STORE_UNAVAILABLE");
        }
    }

    private void recover(Job job) throws IOException {
        boolean changed = false;
        Path stage = store.stage(job.id);
        if ("PUBLISHING".equals(job.state)) {
            Path target = store.object(job.sha256);
            if (OriginalStore.matches(target, job.bytes, job.sha256)) {
                job.state = "VERIFIED";
            } else if (!Files.exists(target, NOFOLLOW_LINKS) && OriginalStore.matches(stage, job.bytes, job.sha256)) {
                job.duplicate = OriginalStore.publish(stage, target, job.bytes, job.sha256);
                job.state = "VERIFIED";
            } else {
                job.state = "FAILED";
                job.error = "INTEGRITY";
            }
            changed = true;
        } else if ("QUEUED".equals(job.state) || "TRANSFERRING".equals(job.state)) {
            job.state = "FAILED";
            job.error = "INTERRUPTED";
            changed = true;
        }
        if ("PENDING".equals(job.backup) || "WAITING".equals(job.backup) && "VERIFIED".equals(job.state)) {
            job.backup = backupRoot == null ? "DISABLED" : "FAILED";
            changed = true;
        }
        if (changed) store.save(job);
        Files.deleteIfExists(stage);
    }

    public Browse browse(String owner, String camera) {
        return browse(owner, camera, null);
    }

    public Browse browse(String owner, String camera, UUID after) {
        Continuation continuation;
        synchronized (this) {
            ready();
            continuation = after == null ? null : continuations.get(after);
            if (after != null && (continuation == null || !owner.equals(continuation.owner)
                    || !camera.equals(continuation.camera) || continuation.expires <= System.currentTimeMillis())) throw missing();
        }
        var listing = camera(camera, provider -> {
            String source = provider.originalSourceIdentity();
            if (continuation != null && !Objects.equals(source, continuation.source)) throw problem(CONFLICT, "SOURCE_CHANGED");
            return new CameraCatalog(source, continuation == null ? provider.listOriginals() : provider.listOriginals(continuation.cursor));
        });
        var catalog = listing.catalog();
        synchronized (this) {
            ready();
            long now = System.currentTimeMillis();
            selections.values().removeIf(s -> s.expires <= now);
            var result = new ArrayList<Listing>();
            for (Item item : catalog.items()) {
                if (!valid(item)) continue;
                while (selections.size() >= 4096) selections.pollFirstEntry();
                UUID id = UUID.randomUUID();
                selections.put(id, new Selection(owner, camera, listing.identity(), item, now + 600_000));
                result.add(new Listing(id, item.card(), item.folder(), item.name(), item.size()));
            }
            continuations.values().removeIf(c -> c.expires <= now);
            if (after != null) continuations.remove(after);
            UUID next = null;
            if (catalog.next() != null) {
                while (continuations.size() >= 32) continuations.pollFirstEntry();
                next = UUID.randomUUID();
                continuations.put(next, new Continuation(owner, camera, listing.identity(), catalog.next(), now + 600_000));
            }
            return new Browse(result, catalog.truncated(), next);
        }
    }

    private static boolean valid(Item item) {
        return item != null && item.key() != null && item.key().length() <= 2048
                && label(item.name()) && label(item.card()) && item.folder() != null && item.folder().length() <= 1024
                && Arrays.stream(item.folder().split("/", -1)).allMatch(OriginalImportService::label)
                && (item.revision() == null || item.revision().length() <= 256);
    }

    private static boolean label(String value) {
        return value != null && !value.isBlank() && value.length() <= 255 && !value.equals(".")
                && !value.equals("..") && value.chars().noneMatch(c -> c == '/' || c == '\\' || Character.isISOControl(c));
    }

    public synchronized Status start(String owner, String camera, UUID id) {
        ready();
        Selection selection = selections.get(id);
        if (selection == null || selection.expires <= System.currentTimeMillis()
                || !owner.equals(selection.owner) || !camera.equals(selection.camera)) throw missing();
        if (jobs.size() >= MAX_HISTORY) throw problem(TOO_MANY_REQUESTS, "HISTORY_FULL");
        capacity();
        Job job = new Job();
        job.id = UUID.randomUUID();
        job.owner = owner;
        job.camera = camera;
        job.item = selection.item;
        job.source = selection.source;
        job.total = selection.item.size();
        job.created = System.currentTimeMillis();
        job.backup = backupRoot == null ? "DISABLED" : "WAITING";
        enqueue(job);
        selections.remove(id);
        return job.view();
    }

    private void capacity() {
        if (executor.getQueue().remainingCapacity() <= 0) throw problem(TOO_MANY_REQUESTS, "QUEUE_FULL");
    }

    private void enqueue(Job job) {
        job.state = "QUEUED";
        job.error = null;
        job.bytes = 0;
        job.sha256 = null;
        job.cancel = false;
        job.attempts++;
        save(job);
        jobs.put(job.id, job);
        executor.execute(() -> transfer(job));
    }

    public synchronized Status retry(String owner, UUID id) {
        Job job = owned(owner, id);
        if (!Set.of("FAILED", "CANCELLED").contains(job.state) || job.runner != null || job.attempts >= MAX_ATTEMPTS) {
            throw problem(CONFLICT, "RETRY_UNAVAILABLE");
        }
        capacity();
        enqueue(job);
        return job.view();
    }

    public synchronized Status cancel(String owner, UUID id) {
        Job job = owned(owner, id);
        if (!Set.of("QUEUED", "TRANSFERRING").contains(job.state)) throw problem(CONFLICT, "CANCEL_UNAVAILABLE");
        job.cancel = true;
        job.state = "CANCELLED";
        save(job);
        if (job.runner != null) job.runner.interrupt();
        return job.view();
    }

    public synchronized Status retryBackup(String owner, UUID id) {
        Job job = owned(owner, id);
        if (!"VERIFIED".equals(job.state) || !"FAILED".equals(job.backup) || backupRoot == null) {
            throw problem(CONFLICT, "BACKUP_RETRY_UNAVAILABLE");
        }
        capacity();
        job.backup = "PENDING";
        save(job);
        executor.execute(() -> backup(job));
        return job.view();
    }

    public synchronized List<Status> history(String owner) {
        ready();
        return jobs.values().stream().filter(j -> owner.equals(j.owner)).map(Job::view)
                .sorted(Comparator.comparingLong(Status::created).reversed()).toList();
    }

    public synchronized Status status(String owner, UUID id) { return owned(owner, id).view(); }

    public synchronized Path original(String owner, UUID id) {
        Job job = owned(owner, id);
        if (!"VERIFIED".equals(job.state)) throw problem(CONFLICT, "ORIGINAL_UNAVAILABLE");
        Path object = store.object(job.sha256);
        try {
            if (Files.isRegularFile(object, NOFOLLOW_LINKS) && Files.size(object) == job.bytes) return object;
        } catch (IOException ignored) { }
        throw problem(SERVICE_UNAVAILABLE, "ORIGINAL_UNAVAILABLE");
    }

    private Job owned(String user, UUID id) {
        ready();
        Job job = jobs.get(id);
        if (job == null || !job.owner.equals(user)) throw missing();
        return job;
    }

    private <T> T camera(String id, Function<OriginalMediaProvider, T> operation) {
        Thread caller = Thread.currentThread();
        synchronized (this) {
            if (stopping) throw problem(SERVICE_UNAVAILABLE, "SHUTDOWN");
            if (cameraUsers.size() >= 4) throw problem(TOO_MANY_REQUESTS, "CAMERA_BUSY");
            cameraUsers.add(caller);
        }
        try {
            return control.withBackend(id, backend -> {
                if (!(backend instanceof OriginalMediaProvider provider)) throw new UnsupportedOperationException();
                return operation.apply(provider);
            });
        } catch (UnsupportedOperationException e) {
            throw problem(UNPROCESSABLE_ENTITY, "MEDIA_UNSUPPORTED");
        } catch (CameraOperationException e) {
            throw switch (e.reason()) {
                case ENDPOINT_NOT_FOUND, METHOD_NOT_ALLOWED -> problem(UNPROCESSABLE_ENTITY, "MEDIA_UNSUPPORTED");
                case DEVICE_BUSY -> problem(CONFLICT, "CAMERA_BUSY");
                case CANCELLED -> problem(CONFLICT, "INTERRUPTED");
                case TIMEOUT -> problem(GATEWAY_TIMEOUT, "TRANSFER_TIMEOUT");
                default -> problem(BAD_GATEWAY, "CAMERA_UNAVAILABLE");
            };
        } catch (CameraSessionConflictException e) {
            throw problem(CONFLICT, "CAMERA_BUSY");
        } catch (ImportProblem e) {
            throw e;
        } catch (RuntimeException e) {
            throw problem(BAD_GATEWAY, "CAMERA_UNAVAILABLE");
        } finally {
            synchronized (this) { cameraUsers.remove(caller); }
        }
    }

    private void transfer(Job job) {
        synchronized (this) {
            if (job.cancel || stopping || !"QUEUED".equals(job.state)) return;
            job.state = "TRANSFERRING";
            job.runner = Thread.currentThread();
        }
        Path stage = store.stage(job.id);
        Exception failure = null;
        try {
            String hash = camera(job.camera, device -> download(job, device, stage));
            synchronized (this) {
                checkRunning(job);
                job.sha256 = hash;
                job.state = "PUBLISHING";
                save(job);
            }
            boolean duplicate = OriginalStore.publish(stage, store.object(hash), job.bytes, hash);
            synchronized (this) {
                job.duplicate = duplicate;
                job.state = "VERIFIED";
                job.backup = backupRoot == null ? "DISABLED" : "PENDING";
                save(job);
            }
            if (backupRoot != null) backup(job);
        } catch (IOException | RuntimeException e) {
            failure = e;
        } finally {
            Thread.interrupted();
            try { Files.deleteIfExists(stage); } catch (IOException ignored) { }
            synchronized (this) {
                // A caller observing FAILED may retry immediately using the same stage path.
                job.runner = null;
                if (failure != null && !job.cancel && !"VERIFIED".equals(job.state)) {
                    job.state = "FAILED";
                    job.error = stopping ? "INTERRUPTED" : failure instanceof ImportProblem p ? p.getMessage() : "STORAGE";
                    save(job);
                }
            }
        }
    }

    private String download(Job job, OriginalMediaProvider device, Path stage) {
        checkRunning(job);
        if (!Objects.equals(job.source, device.originalSourceIdentity())) throw problem(CONFLICT, "SOURCE_CHANGED");
        Item inspected = device.inspectOriginal(job.item);
        if (!valid(inspected) || !sameSource(job.item, inspected) || inspected.size() == null
                || inspected.size() < 1 || inspected.size() > MAX_BYTES) throw integrity();
        synchronized (this) {
            checkRunning(job);
            job.item = inspected;
            job.total = inspected.size();
            save(job);
        }
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(10);
        try {
            String primaryHash;
            Files.deleteIfExists(stage);
            try (FileChannel out = FileChannel.open(stage, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                primaryHash = readCameraObject(job, device, inspected, Channels.newOutputStream(out), deadline, true);
                out.force(true);
            }
            // These transports have no strong object validator. A second read detects replacement
            // under the same key, timestamp and size, including a change between range requests.
            String sourceHash = readCameraObject(job, device, inspected, OutputStream.nullOutputStream(), deadline, false);
            if (!primaryHash.equals(sourceHash)) throw integrity();
            if (!inspected.equals(device.inspectOriginal(inspected))) throw integrity();
            if (CapturedImageFormat.isCr3(inspected.name())) {
                try (var in = Files.newInputStream(stage, READ, NOFOLLOW_LINKS)) {
                    if (!CapturedImageFormat.hasCr3Header(in.readNBytes(12))) throw integrity();
                }
            }
            return primaryHash;
        } catch (IOException e) {
            throw problem(INSUFFICIENT_STORAGE, "STORAGE");
        }
    }

    private String readCameraObject(Job job, OriginalMediaProvider device, Item item, OutputStream output,
            long deadline, boolean reportProgress) throws IOException {
        var digest = OriginalStore.digest();
        long offset = 0;
        for (int i = 0; i < 8192; i++) {
            checkRunning(job);
            if (System.nanoTime() >= deadline) throw problem(GATEWAY_TIMEOUT, "TRANSFER_TIMEOUT");
            var chunk = device.readOriginal(item, offset, CHUNK);
            byte[] data = chunk.bytes();
            if (chunk.offset() != offset || data == null || data.length < 1 || data.length > CHUNK
                    || chunk.total() != null && !item.size().equals(chunk.total())
                    || offset + data.length > item.size()
                    || chunk.complete() != (offset + data.length == item.size())) throw integrity();
            output.write(data);
            digest.update(data);
            offset += data.length;
            if (reportProgress) {
                synchronized (this) { job.bytes = offset; }
            }
            if (chunk.complete()) return HexFormat.of().formatHex(digest.digest());
        }
        throw integrity();
    }

    private static boolean sameSource(Item listed, Item inspected) {
        return listed.key().equals(inspected.key()) && listed.name().equals(inspected.name())
                && listed.card().equals(inspected.card()) && listed.folder().equals(inspected.folder())
                && (listed.size() == null || listed.size().equals(inspected.size()))
                && (listed.revision() == null || listed.revision().isEmpty() || listed.revision().equals(inspected.revision()));
    }

    private synchronized void checkRunning(Job job) {
        if (job.cancel || stopping || Thread.currentThread().isInterrupted()) throw problem(CONFLICT, "INTERRUPTED");
    }

    private void backup(Job job) {
        boolean verified = false;
        try {
            store.backup(job.id, job.sha256, job.bytes);
            verified = true;
        } catch (IOException | RuntimeException ignored) {
            // Backend paths and exception details stay private. Primary state is independent.
        }
        synchronized (this) {
            job.backup = verified ? "VERIFIED" : "FAILED";
            save(job);
        }
    }

    private void save(Job job) {
        // Cancellation and shutdown interrupt the worker under this monitor. Once the state
        // transition is chosen, a pending transport interruption must not abort its journal write.
        boolean interrupted = Thread.interrupted();
        try {
            store.save(job);
        } catch (IOException e) {
            journalFailed = true;
            throw problem(SERVICE_UNAVAILABLE, "STORE_UNAVAILABLE");
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static ImportProblem problem(org.springframework.http.HttpStatus status, String code) {
        return new ImportProblem(status, code);
    }
    private static ImportProblem missing() { return problem(NOT_FOUND, "NOT_FOUND"); }
    private static ImportProblem integrity() { return problem(CONFLICT, "INTEGRITY"); }

    public synchronized void requestCameraShutdown() {
        stopping = true;
        cameraUsers.forEach(Thread::interrupt);
        executor.shutdownNow();
    }
    public synchronized int activeCameraExecutions() { return cameraUsers.size(); }

    @PreDestroy @Override public void close() throws IOException {
        requestCameraShutdown();
        try {
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) throw new IOException("Import worker still active");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during import shutdown", e);
        }
        synchronized (this) { if (store != null) store.close(); }
    }
}
