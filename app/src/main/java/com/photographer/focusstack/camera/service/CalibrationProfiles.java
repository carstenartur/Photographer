package com.photographer.focusstack.camera.service;

import com.google.gson.Gson;
import com.photographer.focusstack.common.camera.CameraInfo;
import com.photographer.focusstack.cr3.cli.CalibrationSeries.Profiles;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import com.photographer.focusstack.cr3.cli.CalibrationSeries;

@Service
public final class CalibrationProfiles {
    private static final Gson JSON = new Gson();
    private final Path directory;

    public CalibrationProfiles(@Value("${camera.calibration.directory:./data/calibration}") Path directory) {
        this.directory = directory;
    }

    /** Only the digest of the device identity goes to disk. */
    public record Key(String profile, String body, int iso, double aperture, Integer zoom) {
        public static Key of(String id, CameraInfo camera, int iso, double aperture) {
            return of(id,camera,iso,aperture,null);
        }

        public static Key of(String id, CameraInfo camera, int iso, double aperture, Integer zoom) {
            if (camera == null || camera.model() == null || camera.id() == null || camera.id().isBlank()
                    || camera.id().equals("ccapi-camera") || iso <= 0
                    || !Double.isFinite(aperture) || aperture <= 0) {
                throw new IllegalArgumentException("Camera identity or exposure unavailable");
            }
            return new Key(id, digest(JSON.toJson(new String[]{camera.id(), camera.model()})), iso, aperture, zoom);
        }
    }

    private record Entry(Key key, Profiles profiles, long measured) {}
    public record Summary(String version, boolean active, long measured, String body, int iso,
                          double aperture, Integer zoom, double focalMm, CalibrationSeries.Metrics metrics,
                          Double error, Double maximum, int checks) {}

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Path path(Key key) { return directory.resolve(digest(JSON.toJson(key)) + ".json"); }

    public synchronized void save(Key key, Profiles profiles) throws IOException {
        replace(new Entry(key,profiles,System.currentTimeMillis()));
    }

    private Entry read(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (Files.size(file) > 262144) throw new IOException("Oversized calibration");
        var entry = JSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Entry.class);
        if (entry == null || entry.key() == null || entry.profiles() == null
                || !file.getFileName().toString().startsWith(digest(JSON.toJson(entry.key())))) {
            throw new IOException("Calibration identity mismatch");
        }
        return entry.measured() > 0 ? entry : new Entry(entry.key(),entry.profiles(),
                Files.getLastModifiedTime(file).toMillis());
    }

    private void replace(Entry next) throws IOException {
        Files.createDirectories(directory);
        var target = path(next.key());
        var previous = read(target);
        if (previous != null) {
            var name = digest(JSON.toJson(next.key())) + "-" + UUID.randomUUID() + ".json";
            publish(directory.resolve(name), previous);
        }
        publish(target, next);
    }

    private void publish(Path target, Entry entry) throws IOException {
        Path temp = Files.createTempFile(directory, "pair-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(entry), StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public Profiles find(Key key) throws IOException {
        var entry = read(path(key));
        return entry == null ? null : entry.profiles();
    }

    public synchronized List<Summary> library(String id) throws IOException {
        if (!Files.isDirectory(directory)) return List.of();
        var rows = new java.util.ArrayList<Summary>();
        try (var files = Files.newDirectoryStream(directory, "*.json")) {
            for (var file : files) {
                String name = file.getFileName().toString();
                if (!name.matches("[a-f0-9]{64}(-[a-f0-9-]{36})?[.]json")) continue;
                var entry = read(file);
                if (entry == null || !entry.key().profile().equals(id)) continue;
                var key = entry.key();
                var q = entry.profiles().quality();
                rows.add(new Summary(name, path(key).equals(file), entry.measured(), key.body(),
                        key.iso(), key.aperture(), key.zoom(), q == null ? 0 : q.focalMm(),
                        CalibrationSeries.metrics(entry.profiles()), q == null ? null : q.rmse(),
                        q == null ? null : q.maximum(), q == null ? 0 : q.checks()));
            }
        }
        rows.sort(java.util.Comparator.comparingLong(Summary::measured).reversed());
        return rows;
    }

    private Entry version(String id, String name) throws IOException {
        if (name != null && name.matches("[a-f0-9]{64}(-[a-f0-9-]{36})?[.]json")) {
            var entry = read(directory.resolve(name));
            if (entry != null && entry.key().profile().equals(id)) return entry;
        }
        throw new IllegalArgumentException("Unknown calibration revision");
    }

    public synchronized Profiles download(String id, String name) throws IOException {
        return version(id,name).profiles();
    }

    public synchronized void restore(String id, String name) throws IOException {
        var entry = version(id,name);
        if (name.equals(path(entry.key()).getFileName().toString())) return;
        replace(entry);
    }
}
