package com.photographer.focusstack.face.analysis;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;

/** Render in units of 1/255, retaining fractional components until final quantization. */
final class PortraitSamples {
    private PortraitSamples() {}

    static boolean deep(BufferedImage image) {
        var model = image.getColorModel();
        return model.getColorSpace().isCS_sRGB() && !model.isAlphaPremultiplied()
                && image.getRaster().getTransferType() == DataBuffer.TYPE_USHORT
                && model.getComponentSize(0) == 16;
    }

    static BufferedImage create(int w, int h) {
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        return new BufferedImage(model, model.createCompatibleWritableRaster(w, h), false, null);
    }

    static double sample(Raster data, double x, double y, int c) {
        int i = (int) x, j = (int) y;
        int right = Math.min(i + 1, data.getWidth() - 1), down = Math.min(j + 1, data.getHeight() - 1);
        double a = data.getSample(i, j, c);
        if (x == i && y == j) return a / 257;
        double b = data.getSample(i, down, c);
        a += (x - i) * (data.getSample(right, j, c) - a);
        b += (x - i) * (data.getSample(right, down, c) - b);
        return (a + (y - j) * (b - a)) / 257;
    }

    static double luma(Raster data, int k) {
        int x = k % data.getWidth(), y = k / data.getWidth();
        return (77 * data.getSample(x, y, 0) + 150 * data.getSample(x, y, 1)
                + 29 * data.getSample(x, y, 2)) / (256. * 257);
    }

    static void render(BufferedImage output, Raster base, int i, int j, double x, double y,
                       double r, double g, double b) {
        for (int c = 0; c < 3; c++) {
            double value = sample(base, x, y, c) + (c == 0 ? r : c == 1 ? g : b);
            output.getRaster().setSample(i, j, c, Math.clamp(Math.round(value * 257), 0, 65535));
        }
    }
}
