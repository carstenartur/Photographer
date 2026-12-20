package com.photographer.focusstack.cr3.processing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.awt.color.ColorSpace;
import java.awt.image.DataBuffer;
import java.util.SplittableRandom;
import javax.imageio.ImageTypeSpecifier;
import org.junit.jupiter.api.Test;

class RawLookBandsTest {
    @Test void planarAndInterleavedSamplesAgreeAcrossWorkerBoundaries() {
        var space = ColorSpace.getInstance(ColorSpace.CS_sRGB);
        var planar = ImageTypeSpecifier.createBanded(space, new int[]{0,1,2}, new int[3],
                DataBuffer.TYPE_USHORT, false, false);
        var interleaved = ImageTypeSpecifier.createInterleaved(space, new int[]{0,1,2},
                DataBuffer.TYPE_USHORT, false, false);
        int width = 1031, height = 769;
        var a = planar.createBufferedImage(width, height);
        var b = interleaved.createBufferedImage(width, height);
        var samples = new SplittableRandom(723).ints(3L * width * height, 0, 65536).toArray();
        for (var look : new RawLook[]{RawLook.DEFAULT, RawLook.CAMERA, RawLook.NATURAL}) {
            a.getRaster().setPixels(0, 0, width, height, samples);
            b.getRaster().setPixels(0, 0, width, height, samples);
            look.apply(a, "Canon EOS R5", 0x81, 3);
            look.apply(b, "Canon EOS R5", 0x81, 1);
            assertArrayEquals(b.getRaster().getPixels(0, 0, width, height, (int[]) null),
                    a.getRaster().getPixels(0, 0, width, height, (int[]) null));
        }
    }
}
