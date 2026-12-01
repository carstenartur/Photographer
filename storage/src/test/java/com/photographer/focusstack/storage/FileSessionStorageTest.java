package com.photographer.focusstack.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FileSessionStorageTest {

    @TempDir
    Path tempDir;

    private FileSessionStorage storage;

    @BeforeEach
    void setUp() {
        storage = new FileSessionStorage(tempDir);
    }

    @Test
    void createSessionDirectory_createsSubdirectories() throws IOException {
        Path sessionDir = storage.createSessionDirectory("test-session");

        assertTrue(Files.isDirectory(sessionDir.resolve("frames")));
        assertTrue(Files.isDirectory(sessionDir.resolve("brackets")));
        assertTrue(Files.isDirectory(sessionDir.resolve("results")));
        assertTrue(Files.isDirectory(sessionDir.resolve("metadata")));
    }

    @Test
    void storeAndReadFile_roundTrips() throws IOException {
        storage.createSessionDirectory("test-session");
        byte[] data = "test content".getBytes(StandardCharsets.UTF_8);

        Path stored = storage.storeFile("test-session", "frames/test.jpg", data);

        assertTrue(Files.exists(stored));
        assertArrayEquals(data, storage.readFile("test-session", "frames/test.jpg"));
    }

    @Test
    void sessionExists_returnsTrueForExistingSession() throws IOException {
        storage.createSessionDirectory("test-session");

        assertTrue(storage.sessionExists("test-session"));
    }

    @Test
    void sessionExists_returnsFalseForMissingSession() {
        assertFalse(storage.sessionExists("nonexistent"));
    }

    @Test
    void getSessionPath_returnsCorrectPath() {
        Path path = storage.getSessionPath("my-session");

        assertEquals(tempDir.resolve("my-session"), path);
    }

    @Test
    void storeFile_createsSessionDirectoryIfMissing() throws IOException {
        byte[] data = "auto-create".getBytes(StandardCharsets.UTF_8);

        Path stored = storage.storeFile("new-session", "frames/auto.jpg", data);

        assertTrue(Files.exists(stored));
        assertTrue(storage.sessionExists("new-session"));
    }

    @Test
    void storeFile_rejectsPathTraversalInSessionId() {
        assertThrows(IllegalArgumentException.class,
                () -> storage.storeFile("../escape", "file.txt", new byte[]{1}));
    }

    @Test
    void storeFile_rejectsPathTraversalInFileName() throws IOException {
        storage.createSessionDirectory("safe-session");
        assertThrows(IllegalArgumentException.class,
                () -> storage.storeFile("safe-session", "../../escape.txt", new byte[]{1}));
    }

    @Test
    void readFile_rejectsPathTraversalInFileName() throws IOException {
        storage.createSessionDirectory("safe-session");
        assertThrows(IllegalArgumentException.class,
                () -> storage.readFile("safe-session", "../../etc/passwd"));
    }

    @Test
    void sessionExists_returnsFalseForTraversalSessionId() {
        assertFalse(storage.sessionExists("../escape"));
    }

    @Test
    void boundedReadAcceptsAnExactLimitAndRejectsAnOversizedFile() throws IOException {
        storage.storeFile("bounded", "frames/original.cr3", new byte[]{1, 2, 3});
        assertEquals(3, storage.fileSize("bounded", "frames/original.cr3"));
        assertArrayEquals(new byte[]{1, 2, 3}, storage.readFile("bounded", "frames/original.cr3", 3));
        assertThrows(IOException.class, () -> storage.readFile("bounded", "frames/original.cr3", 2));
    }

    @Test
    void boundedReadRejectsLargeSparseOriginalBeforeMaterializingIt() throws IOException {
        Path directory = storage.createSessionDirectory("large");
        Path original = directory.resolve("frames/large.cr3");
        try (var file = new java.io.RandomAccessFile(original.toFile(), "rw")) {
            file.setLength(300L * 1024 * 1024);
        }
        assertEquals(300L * 1024 * 1024, storage.fileSize("large", "frames/large.cr3"));
        assertThrows(IOException.class, () -> storage.readFile("large", "frames/large.cr3", 1024));
    }

    @Test
    void boundedStorageOperationsKeepPathTraversalProtection() {
        assertThrows(IllegalArgumentException.class, () -> storage.fileSize("safe", "../../escape"));
        assertThrows(IllegalArgumentException.class, () -> storage.readFile("safe", "../../escape", 10));
        assertThrows(IllegalArgumentException.class, () -> storage.readFile("safe", "frame.cr3", -1));
    }
}
