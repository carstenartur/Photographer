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

@Service
public final class CalibrationProfiles {
    private static final Gson JSON = new Gson();
    private final Path directory;

    public CalibrationProfiles(@Value("${camera.calibration.directory:./data/calibration}") Path directory) {
        this.directory = directory;
    }

    /** Only the digest of the device identity goes to disk. */
    public record Key(String profile, String body, int iso, double aperture) {
        public static Key of(String id, CameraInfo camera, int iso, double aperture) {
            if (camera == null || camera.model() == null || camera.id() == null || camera.id().isBlank()
                    || camera.id().equals("ccapi-camera") || iso <= 0
                    || !Double.isFinite(aperture) || aperture <= 0) {
                throw new IllegalArgumentException("Camera identity or exposure unavailable");
            }
            return new Key(id, digest(JSON.toJson(new String[]{camera.id(), camera.model()})), iso, aperture);
        }
    }

    private record Entry(Key key, Profiles profiles) {}

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Path path(Key key) { return directory.resolve(digest(JSON.toJson(key)) + ".json"); }

    public void save(Key key, Profiles profiles) throws IOException {
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, "pair-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(new Entry(key, profiles)), StandardCharsets.UTF_8);
            Files.move(temp, path(key), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public Profiles find(Key key) throws IOException {
        Path file = path(key);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (Files.size(file) > 262144) throw new IOException("Oversized calibration");
        var entry = JSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Entry.class);
        if (entry == null || !key.equals(entry.key())) throw new IOException("Calibration identity mismatch");
        return entry.profiles();
    }
}
