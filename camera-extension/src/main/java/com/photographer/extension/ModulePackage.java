package com.photographer.extension;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;

/** An immutable, digest-checked Photographer module package for one exact target. */
public final class ModulePackage {
    public static final int MANIFEST_BYTES = 160;
    public static final int MAX_IMAGE_BYTES = Wire.MAX_IMAGE_BYTES;
    private static final int MANIFEST_MAGIC = 0x50434D31;

    private final TargetIdentity target;
    private final String moduleId;
    private final byte[] manifest;
    private final byte[] image;

    private ModulePackage(TargetIdentity target, String moduleId, byte[] manifest, byte[] image) {
        this.target = target;
        this.moduleId = moduleId;
        this.manifest = manifest;
        this.image = image;
    }

    public static ModulePackage create(TargetIdentity target, String moduleId, Path imageFile) throws IOException {
        Objects.requireNonNull(target, "target");
        Wire.requireIdentifier(moduleId, 32, "module ID");
        byte[] image;
        try (var input = Files.newInputStream(imageFile)) {
            image = input.readNBytes(MAX_IMAGE_BYTES + 1);
        }
        checkImageLength(image.length);
        var fields = ByteBuffer.allocate(MANIFEST_BYTES);
        fields.putInt(MANIFEST_MAGIC).putShort((short) 1).putShort((short) Wire.ABI)
                .putInt(image.length).putInt(0);
        target.write(fields);
        Wire.putIdentifier(fields, moduleId, 32);
        fields.put(Wire.sha256(image));
        return new ModulePackage(target, moduleId, fields.array(), image);
    }

    public static ModulePackage read(Path packageFile) throws IOException {
        try (var input = Files.newInputStream(packageFile)) {
            byte[] manifest = input.readNBytes(MANIFEST_BYTES);
            if (manifest.length != MANIFEST_BYTES) throw new IOException("Truncated extension manifest");
            var fields = ByteBuffer.wrap(manifest);
            if (fields.getInt() != MANIFEST_MAGIC || fields.getShort() != 1 || fields.getShort() != Wire.ABI) {
                throw new IOException("Invalid extension package magic, format or ABI");
            }
            int length = fields.getInt();
            checkImageLength(length);
            if (fields.getInt() != 0) throw new IOException("Reserved extension manifest flags are set");
            TargetIdentity target = TargetIdentity.read(fields);
            String moduleId = Wire.readIdentifier(fields, 32, "module ID", false);
            byte[] expected = new byte[Wire.TAG_BYTES];
            fields.get(expected);

            byte[] image = input.readNBytes(length);
            if (image.length != length || input.read() != -1) {
                throw new IOException("Extension package length does not match the manifest");
            }
            if (!MessageDigest.isEqual(expected, Wire.sha256(image))) {
                throw new IOException("Extension package image digest does not match the manifest");
            }
            return new ModulePackage(target, moduleId, manifest, image);
        }
    }

    public void write(Path destination) throws IOException {
        try (var output = Files.newOutputStream(destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            output.write(manifest);
            output.write(image);
        }
    }

    public TargetIdentity target() { return target; }

    public String moduleId() { return moduleId; }

    public int imageLength() { return image.length; }

    public byte[] imageDigest() { return Arrays.copyOfRange(manifest, 128, MANIFEST_BYTES); }

    byte[] manifest() { return manifest.clone(); }

    byte[] chunk(int offset, int length) {
        return ByteBuffer.allocate(Integer.BYTES + length).putInt(offset).put(image, offset, length).array();
    }

    private static void checkImageLength(int length) throws IOException {
        if (length < 1 || length > MAX_IMAGE_BYTES) {
            throw new IOException("Extension module image size must be 1 through " + MAX_IMAGE_BYTES + " bytes");
        }
    }
}
