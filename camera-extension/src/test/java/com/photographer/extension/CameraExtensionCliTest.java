package com.photographer.extension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CameraExtensionCliTest {
    @TempDir Path temp;

    @Test
    void rejectsWrongKeyFileLengthBeforeConnecting() throws IOException {
        var keyFile = Files.write(temp.resolve("key"), new byte[33]);
        var error = new ByteArrayOutputStream();
        int result = CameraExtensionCli.run(new String[] {"status", "--transport", "tcp", "--host", "127.0.0.1",
                "--port", "1", "--key-file", keyFile.toString()}, System.out, new PrintStream(error));
        assertEquals(1, result);
        assertTrue(error.toString().contains("exactly 32 bytes"));
    }

    @Test
    void generatesPrivateKeyWithoutReplacingAnExistingFile() throws IOException {
        assumeTrue(Files.getFileAttributeView(temp, PosixFileAttributeView.class) != null);
        var keyFile = temp.resolve("private.key");
        var error = new ByteArrayOutputStream();
        var output = new ByteArrayOutputStream();
        String[] args = {"keygen", "--key-file", keyFile.toString()};
        assertEquals(0, CameraExtensionCli.run(args, new PrintStream(output), new PrintStream(error)));
        assertEquals(32, Files.size(keyFile));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(keyFile));
        byte[] key = Files.readAllBytes(keyFile);
        assertEquals(1, CameraExtensionCli.run(args, new PrintStream(output), new PrintStream(error)));
        assertArrayEquals(key, Files.readAllBytes(keyFile));
    }
}
