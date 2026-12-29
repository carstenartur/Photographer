package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.face.analysis.PortraitFace;
import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitExposure;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.Area;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;

/** Reproduce the RGB16 checksums in FocusTests from the Java application. */
public final class FocusReference {
    private static BufferedImage frame(int width, int height, int index, int dx, int dy) {
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = Raster.createInterleavedRaster(DataBuffer.TYPE_USHORT, width, height, 3, null);
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                int x = i - dx, y = j - dy;
                if (x < 0 || y < 0 || x >= width || y >= height) continue;
                int detail = ((x * x + 47 * y + x * 53 * y) % 161) * (x * 3 / width == index ? 301 : 37);
                raster.setPixel(i, j, new int[] {1001 + detail, 7422 + detail, 58001 - detail});
            }
        }
        return new BufferedImage(model, raster, false, null);
    }

    private static int checksum(BufferedImage image) {
        int result = 1;
        for (int value : image.getRaster().getPixels(0, 0, image.getWidth(), image.getHeight(), (int[]) null)) {
            result = 31 * result + value;
        }
        return result;
    }

    private static int checksum(float[] values) {
        int result = 1;
        for (float value : values) result = 31 * result + Math.round(1000 * value);
        return result;
    }

    private static BufferedImage breathing(boolean zoom) {
        var image = new BufferedImage(191, 145, BufferedImage.TYPE_INT_RGB);
        for (int j = 0; j < 145; j++) {
            for (int i = 0; i < 191; i++) {
                int x = (zoom ? ((i - 98) * 25 + 95 * 26 + 13) / 26 : i) / 5;
                int y = (zoom ? ((j - 70) * 25 + 72 * 26 + 13) / 26 : j) / 5;
                image.setRGB(i, j, ((17 * x + 37 * y + x * 53 * y) % 211) * 0x10101);
            }
        }
        return image;
    }

    public static void main(String[] args) {
        var breathing = new FocusPlanes(191, 145);
        breathing.add(breathing(false));
        breathing.add(breathing(true));
        System.out.printf("breathing adjusted=%d sharp=%d depth=%d confidence=%d%n",
                breathing.adjustedFrames(), checksum(breathing.sharpImage()), checksum(breathing.depthValues()),
                checksum(breathing.confidenceValues()));
        var calibration = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 200; y++) {
            for (int x = 0; x < 200; x++) {
                calibration.setRGB(x, y, (x % 4 < 2 ? 80 : 160) * 0x10101);
            }
        }
        var face = new PortraitFace(new Point(80, 75), new Point(120, 75), new Point(100, 95),
                new Point(90, 105), new Point(110, 105));
        var exposure = new PortraitExposure(calibration, -1.0);
        var stats = exposure.measure(face);
        System.out.printf("normalized=%d level=%s areas=%d eye=%s%n", checksum(exposure.normalized()),
                stats.level(), stats.areas().size(), stats.areas().get(Area.LEFT_EYE));
        var first = frame(97, 59, 0, 0, 0);
        for (boolean smooth : new boolean[] {false, true}) {
            var stack = new FocusPlanes(97, 59, true, smooth, false);
            stack.add(first);
            stack.add(frame(97, 59, 1, 0, 0));
            stack.add(frame(97, 59, 2, 0, 0));
            System.out.printf("smooth=%s sharp=%d depth=%d confidence=%d refocused=%d%n",
                    smooth, checksum(stack.sharpImage()), checksum(stack.depthValues()),
                    checksum(stack.confidenceValues()), checksum(stack.render(SeriesProcessor.Mode.REFOCUS, 2)));
        }
        var shifted = new FocusPlanes(97, 59);
        shifted.add(first);
        shifted.add(frame(97, 59, 0, 3, -2));
        System.out.printf("adjusted=%d sharp=%d depth=%d confidence=%d%n",
                shifted.adjustedFrames(), checksum(shifted.sharpImage()), checksum(shifted.depthValues()),
                checksum(shifted.confidenceValues()));
    }
}
