package com.photographer.focusstack.cr3.processing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CameraLinear16Test {
    @Test
    void fusedTransferPreservesEveryRoundedLinearCodeWithAndWithoutCameraTone() {
        for (int mode = 0; mode < 3; mode++) {
            var image = BayerDemosaicer.newRgb16(256, 256, true);
            var view = BayerDemosaicer.linearWorkspace(image);
            var reference = BayerDemosaicer.newRgb16(256, 256, false);
            var input = BayerDemosaicer.rgb16DestinationBanks(view, 256, 256, false);
            var expected = BayerDemosaicer.rgb16DestinationBanks(reference, 256, 256, false);
            var actual = BayerDemosaicer.rgb16DestinationBanks(image, 256, 256, true);
            for (int i = 0; i < 65536; i++) {
                input[0][i] = expected[0][i] = (short) i;
                input[1][i] = expected[1][i] = (short) (65535 - i);
                input[2][i] = expected[2][i] = (short) (i / 3);
            }
            if (mode != 0) CameraToneCurve.applyLinear16(reference, mode == 2, 1);
            CameraToneCurve.finishSrgb16(image, mode != 0, mode == 2, 2);
            for (int band = 0; band < 3; band++) {
                for (int i = 0; i < 65536; i++) {
                    double x = (expected[band][i] & 65535) / 65535.0;
                    assertEquals(Math.round(65535 * SrgbConverter.linearToSrgb(x)), actual[band][i] & 65535);
                }
            }
        }
    }

    @Test
    void quantizationMatchesClippedRoundEvenAtHalfCodes() {
        for (int i = 0; i <= 65535; i++) {
            double half = i + .5;
            for (double v : new double[]{Math.nextDown(half), half, Math.nextUp(half)}) {
                assertEquals(Math.round(Math.clamp(v, 0, 65535)), Pixels.linear16(v) & 65535);
            }
        }
        assertEquals(0, Pixels.linear16(Double.NaN));
        assertEquals(0, Pixels.linear16(Double.NEGATIVE_INFINITY));
        assertEquals(65535, Pixels.linear16(Double.POSITIVE_INFINITY) & 65535);
    }

    @Test
    void preservesAllCfaPhasesAndStripeSeamsInTheGreenPlane() {
        int w = 517, h = 577;
        double[][] identity = {{1,0,0},{0,1,0},{0,0,1}};
        for (int red = 0; red < 4; red++) {
            var image = BayerDemosaicer.newRgb16(w, h, false);
            var channels = BayerDemosaicer.rgb16DestinationBanks(image, w, h, false);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int site = (x & 1) + 2 * (y & 1);
                    channels[1][y*w+x] = (short) (42 + (site == red ? 10 : site == (red ^ 3) ? 30 : 20));
                }
            }
            BayerDemosaicer.developCapture16(image, red, 42, 65535, new double[]{2,1,3}, identity, 4);
            for (int band = 0; band < 3; band++) {
                for (short value : channels[band]) assertEquals(band == 2 ? 90 : 20, value & 65535);
            }
        }
    }

    @Test
    void linearContrastPreservesEndpointsAndRejectsDisplayEncodedStorage() {
        for (boolean fitted : new boolean[]{true, false}) {
            var image = BayerDemosaicer.newRgb16(2, 2, false);
            var rgb = BayerDemosaicer.rgb16DestinationBanks(image, 2, 2, false);
            for (short[] band : rgb) {
                band[1] = (short) 65535;
                band[2] = 12345;
            }
            CameraToneCurve.applyLinear16(image, fitted, 1);
            for (short[] band : rgb) {
                assertEquals(0, band[0]);
                assertEquals(65535, band[1] & 65535);
                double x = 12345.0 / 65535;
                double mapped = fitted ? .1*x + .9/(1 + Math.exp(-2.215)*Math.pow((1-x)/x,1.508))
                        : ToneModel.mapPeak(x);
                assertEquals(Math.round(65535 * mapped), band[2] & 65535);
            }
        }
        assertThrows(IllegalArgumentException.class, () ->
                CameraToneCurve.applyLinear16(BayerDemosaicer.newRgb16(2, 2, true), false, 1));
    }
}
