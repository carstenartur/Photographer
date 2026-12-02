package com.photographer.focusstack.camera.backend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.RandomAccessFile;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FolderCaptureSizeTest {
    @TempDir Path temp;

    @Test void refusesOversizedSparseOriginal() throws Exception {
        try (var source = new RandomAccessFile(temp.resolve("oversize.raw").toFile(), "rw")) {
            source.setLength(128L * 1024 * 1024 + 1);
        }
        var camera = new FolderCameraBackend(temp);
        var failure = assertThrows(RuntimeException.class, camera::capture);
        assertTrue(failure.getMessage().contains("128 MiB"));
    }
}
