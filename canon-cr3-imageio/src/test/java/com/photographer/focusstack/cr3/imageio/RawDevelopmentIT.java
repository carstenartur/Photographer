package com.photographer.focusstack.cr3.imageio;

import static org.junit.jupiter.api.Assertions.*;

import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.processing.RawLook;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class RawDevelopmentIT {
    private static Path input() throws Exception {
        return Path.of(RawDevelopmentIT.class.getResource("/samples/sample-wide.cr3").toURI());
    }

    @Test void orientedStripsReconstructTheEntireRgb16Image() throws Exception {
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(input());
            decoder.getMetadata().setOrientation(6);
            var options = Cr3DecodeOptions.cameraRendered().look(RawLook.NATURAL).exposureEv(-.5);
            var full = decoder.decode(options);
            int[] next = {0};
            int[] expected = new int[full.getWidth()*3], actual = expected.clone();
            decoder.decodeRgb16Strips(options, 257, (first, strip) -> {
                assertEquals(next[0], first);
                assertEquals(full.getWidth(), strip.getWidth());
                assertTrue(strip.getHeight() <= 257);
                for (int y = 0; y < strip.getHeight(); y++) {
                    full.getRaster().getPixels(0, first+y, strip.getWidth(), 1, expected);
                    strip.getRaster().getPixels(0, y, strip.getWidth(), 1, actual);
                    assertArrayEquals(expected, actual);
                }
                next[0] += strip.getHeight();
            });
            assertEquals(full.getHeight(), next[0]);
        }
    }

    @Test void cellsRespectExposureAndBoundsAndCallbackFailureStopsTheRead() throws Exception {
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(input());
            var options = Cr3DecodeOptions.cameraRendered().look(RawLook.LINEAR).applyLensCorrection(false);
            var base = decoder.decodeCellPreview(options, 720);
            assertEquals(687, base.getWidth());
            assertEquals(459, base.getHeight());
            var bright = decoder.decodeCellPreview(options.copy().exposureEv(1), 720);
            int checked = 0;
            for (int x = 0; x < base.getWidth(); x++) {
                int v = base.getRaster().getSample(x, 100, 1);
                if (v <= 0 || v >= 32767) continue;
                assertEquals(2*v, bright.getRaster().getSample(x, 100, 1), 1);
                checked++;
            }
            assertTrue(checked > 0);
            assertThrows(IllegalArgumentException.class, () -> options.exposureEv(Double.NaN));
            assertThrows(IllegalArgumentException.class, () -> decoder.decodeCellPreview(options, 0));
            assertThrows(IOException.class, () -> decoder.decodeRgb16Strips(options, 64, (y, strip) -> {
                assertEquals(0, y);
                throw new IOException("cancelled");
            }));
        }
    }

    @Test void sequenceRetainsFrameOrderAndPropagatesConsumerFailures() throws Exception {
        var settings = Cr3DecodeOptions.cameraRendered().maxWorkers(2).applyLensCorrection(false);
        var files = java.util.List.of(input(), input());
        int[] rows = new int[2];
        var owner = Thread.currentThread();
        Cr3Decoder.decodeRgb16Sequence(files, settings, 193, (frame, first, image) -> {
            assertSame(owner, Thread.currentThread());
            if (frame == 0) assertEquals(0, rows[1]);
            assertEquals(rows[frame], first);
            rows[frame] += image.getHeight();
        });
        assertTrue(rows[0] > 193);
        assertEquals(rows[0], rows[1]);
        var failure = new IOException("stop");
        assertSame(failure, assertThrows(IOException.class, () ->
                Cr3Decoder.decodeRgb16Sequence(files, settings, 64, (frame, first, image) -> { throw failure; })));
    }
}
