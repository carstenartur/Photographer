package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.processing.SrgbConverter;
import com.photographer.focusstack.cr3.raw.codec.BayerCells;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class CellPreviewTest {
    @Test void parallelPreviewMatchesDirectTransferAtEveryPixel() {
        int w = 701, h = 515;
        short[] samples = new short[w * h * 4];
        var random = new SplittableRandom(593);
        for (int i = 0; i < samples.length; i++) samples[i] = (short) random.nextInt(65536);
        var cells = new BayerCells(w, h, samples);
        var image = CellPreview.develop(cells, 0, 512, 53000, null, null, true, 4);
        for (int p = 0; p < w * h; p++) {
            int i = 4 * p;
            for (int c = 0; c < 3; c++) {
                double code = c == 1 ? ((samples[i+1] & 65535) + (samples[i+2] & 65535)) * .5
                        : samples[i + (c == 0 ? 0 : 3)] & 65535;
                double linear = Math.clamp((code - 512) / (53000 - 512), 0, 1);
                int expected = (int) Math.round(65535 * SrgbConverter.linearToSrgb(linear));
                if (expected != image.getRaster().getSample(p % w, p / w, c)) {
                    throw new AssertionError("Preview mismatch at " + p + ", channel " + c);
                }
            }
        }
    }
}
