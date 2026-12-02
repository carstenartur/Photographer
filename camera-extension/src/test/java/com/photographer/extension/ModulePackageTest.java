package com.photographer.extension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class ModulePackageTest {
    private static final TargetIdentity TARGET = new TargetIdentity("PhotographerReference", "posix-v1", "native-dso-v1");

    @TempDir Path temp;

    @Test
    void createsExactManifestAndImage() throws IOException {
        Path file = createPackage();
        byte[] bytes = Files.readAllBytes(file);
        assertEquals(163, bytes.length);
        assertEquals("50434d31000100010000000300000000", HexFormat.of().formatHex(bytes, 0, 16));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                HexFormat.of().formatHex(bytes, 128, 160));
        assertEquals("616263", HexFormat.of().formatHex(bytes, 160, 163));

        ModulePackage restored = ModulePackage.read(file);
        assertEquals(TARGET, restored.target());
        assertEquals("sample", restored.moduleId());
        assertEquals(3, restored.imageLength());
    }

    @Test
    void rejectsTamperedImage() throws IOException {
        Path file = createPackage();
        byte[] bytes = Files.readAllBytes(file);
        bytes[161] ^= 1;
        Files.write(file, bytes);
        assertThrows(IOException.class, () -> ModulePackage.read(file));
    }

    @Test
    void rejectsNonzeroManifestPadding() throws IOException {
        Path file = createPackage();
        byte[] bytes = Files.readAllBytes(file);
        bytes[47] = 'x';
        Files.write(file, bytes);
        assertThrows(IOException.class, () -> ModulePackage.read(file));
    }

    @Test
    void rejectsAnExtraByte() throws IOException {
        Path file = createPackage();
        Files.write(file, new byte[1], java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> ModulePackage.read(file));
    }

    @Test
    void rejectsAnUnsignedOverflowImageLength() throws IOException {
        Path file = createPackage();
        byte[] bytes = Files.readAllBytes(file);
        bytes[8] = (byte) 0x80;
        Files.write(file, bytes);
        assertThrows(IOException.class, () -> ModulePackage.read(file));
    }

    private Path createPackage() throws IOException {
        Path image = Files.writeString(temp.resolve("image"), "abc");
        Path file = temp.resolve("sample.pcem");
        ModulePackage.create(TARGET, "sample", image).write(file);
        return file;
    }
}
