package com.photographer.focusstack.camera.imports;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** One writer owns this directory. Source filenames never form disk paths. */
final class OriginalStore implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    final Path root;
    final Path backup;
    private final FileChannel owner;

    OriginalStore(Path root, Path backup) throws IOException {
        this.root = root;
        this.backup = backup;
        checkedAncestors(root);
        try {
            var permissions = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
            Files.createDirectories(root, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(permissions));
        } catch (UnsupportedOperationException nonPosix) {
            Files.createDirectories(root);
        }
        checkedAncestors(root);
        owner = FileChannel.open(root.resolve("import.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
        try {
            if (owner.tryLock() == null) throw new IOException("Import store already in use");
        } catch (RuntimeException | IOException e) {
            owner.close();
            throw e;
        }
    }

    private static void checkedAncestors(Path path) throws IOException {
        for (Path dir = path; dir != null; dir = dir.getParent()) {
            if (Files.isSymbolicLink(dir)) throw new IOException("Symlink in import root");
        }
    }

    List<OriginalImportService.Job> load() throws IOException {
        var result = new ArrayList<OriginalImportService.Job>();
        try (var files = Files.newDirectoryStream(root, "*.json")) {
            for (Path path : files) {
                if (result.size() >= OriginalImportService.MAX_HISTORY || !Files.isRegularFile(path, NOFOLLOW_LINKS)
                        || Files.size(path) > 32768) throw new IOException("Invalid import journal");
                try (var input = Files.newInputStream(path, READ, NOFOLLOW_LINKS)) {
                    var job = JSON.readValue(input, OriginalImportService.Job.class);
                    if (!path.getFileName().toString().equals(job.id + ".json") || job.owner == null
                            || job.camera == null || job.item == null || job.state == null
                            || job.sha256 != null && !job.sha256.matches("[a-f0-9]{64}")) {
                        throw new IOException("Invalid import journal");
                    }
                    result.add(job);
                }
            }
        }
        return result;
    }

    void save(OriginalImportService.Job job) throws IOException {
        Path tmp = Files.createTempFile(root, ".journal-", ".tmp");
        try {
            try (var channel = FileChannel.open(tmp, WRITE, NOFOLLOW_LINKS)) {
                ByteBuffer data = ByteBuffer.wrap(JSON.writeValueAsBytes(job));
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            Files.move(tmp, root.resolve(job.id + ".json"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            syncDirectory(root);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    Path stage(UUID id) { return root.resolve(id + ".part"); }

    Path object(String digest) {
        if (digest == null || !digest.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid digest");
        return root.resolve(digest);
    }

    /** Atomic create-if-absent, including on shared secondary storage. */
    static boolean publish(Path stage, Path target, long size, String digest) throws IOException {
        if (!matches(stage, size, digest)) throw new IOException("Staged copy mismatch");
        try {
            Files.createLink(target, stage);
            syncDirectory(target.getParent());
            return false;
        } catch (FileAlreadyExistsException exists) {
            if (!matches(target, size, digest)) throw new IOException("Existing object mismatch");
            syncDirectory(target.getParent());
            return true;
        }
    }

    void backup(UUID id, String hash, long size) throws IOException {
        checkedAncestors(backup);
        if (!backup.isAbsolute() || backup.startsWith(root) || root.startsWith(backup)
                || !Files.isRegularFile(backup.resolve(".photographer-backup"), NOFOLLOW_LINKS)) {
            throw new IOException("Backup volume unavailable");
        }
        for (Path ancestor = backup; ancestor != null; ancestor = ancestor.getParent()) {
            if (Files.isSameFile(root, ancestor)) throw new IOException("Overlapping backup directory");
        }
        for (Path ancestor = root; ancestor != null; ancestor = ancestor.getParent()) {
            if (Files.isSameFile(backup, ancestor)) throw new IOException("Overlapping backup directory");
        }
        Path target = backup.resolve(hash);
        Path stage = Files.createTempFile(backup, ".import-" + id + "-", ".part");
        try {
            try (var input = Files.newInputStream(object(hash), READ, NOFOLLOW_LINKS);
                    var output = FileChannel.open(stage, WRITE, NOFOLLOW_LINKS)) {
                var sink = java.nio.channels.Channels.newOutputStream(output);
                long copied = input.transferTo(sink);
                if (copied != size) throw new IOException("Primary length changed");
                output.force(true);
            }
            publish(stage, target, size, hash);
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    static boolean matches(Path path, long size, String hash) throws IOException {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) != size) return false;
        MessageDigest digest = digest();
        try (InputStream input = new DigestInputStream(Files.newInputStream(path, READ, NOFOLLOW_LINKS), digest)) {
            if (input.transferTo(OutputStream.nullOutputStream()) != size) return false;
        }
        return hash.equals(HexFormat.of().formatHex(digest.digest()));
    }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static void syncDirectory(Path directory) throws IOException {
        try (var channel = FileChannel.open(directory, READ)) {
            channel.force(true);
        } catch (AccessDeniedException e) {
            if (!System.getProperty("os.name").startsWith("Windows")) throw e;
        }
    }

    @Override public void close() throws IOException { owner.close(); }
}
