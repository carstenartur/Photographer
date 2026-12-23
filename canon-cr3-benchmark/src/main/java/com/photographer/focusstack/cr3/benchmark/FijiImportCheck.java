package com.photographer.focusstack.cr3.benchmark;

import com.photographer.focusstack.cr3.imagej.Cr3ColorImporter;
import java.nio.file.Path;
import java.util.Locale;

/** Hash all three ImageJ planes in interleaved little-endian RGB order outside JMH. */
public final class FijiImportCheck {
    private FijiImportCheck() {}

    public static void main(String[] args) throws Exception {
        var image = Cr3ColorImporter.open(Path.of(args[0]));
        if (image.getBitDepth() != 16 || image.getStackSize() != 3 || image.getNChannels() != 3) {
            throw new IllegalStateException("Expected a three-channel RGB16 composite");
        }
        var planes = new short[3][];
        for (int c = 0; c < 3; c++) {
            planes[c] = (short[]) image.getStack().getPixels(c + 1);
        }
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < Math.multiplyExact(image.getWidth(), image.getHeight()); i++) {
            for (short[] plane : planes) {
                int value = Short.toUnsignedInt(plane[i]);
                hash = (hash ^ (value & 255)) * 0x100000001b3L;
                hash = (hash ^ (value >>> 8)) * 0x100000001b3L;
            }
        }
        System.out.printf(Locale.ROOT,
                "{\"width\":%d,\"height\":%d,\"bits\":16,\"channels\":3,\"fnv1a64\":\"%016x\"}%n",
                image.getWidth(), image.getHeight(), hash);
    }
}
