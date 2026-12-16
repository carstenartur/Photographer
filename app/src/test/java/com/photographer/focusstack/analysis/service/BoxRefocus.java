package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;

/** Test-only rendering ablation: original unmasked square average, retaining RGB16 samples. */
final class BoxRefocus {
    private BoxRefocus() {}

    static BufferedImage render(BufferedImage sharp, float[] depth, float[] confidence, int plane) {
        int width = sharp.getWidth(), height = sharp.getHeight();
        var source = sharp.getRaster();
        var raster = sharp.getColorModel().createCompatibleWritableRaster(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = y * width + x;
                int winner = Math.round(depth[p]);
                if (confidence[p] < .1f || winner == plane) {
                    for (int c = 0; c < 3; c++) raster.setSample(x, y, c, source.getSample(x, y, c));
                    continue;
                }
                int radius = Math.min(5, 1 + Math.abs(winner - plane));
                int left = Math.max(0, x - radius), right = Math.min(width - 1, x + radius);
                int top = Math.max(0, y - radius), bottom = Math.min(height - 1, y + radius);
                int n = (right - left + 1) * (bottom - top + 1);
                long red = 0, green = 0, blue = 0;
                for (int j = top; j <= bottom; j++) {
                    for (int i = left; i <= right; i++) {
                        red += source.getSample(i, j, 0);
                        green += source.getSample(i, j, 1);
                        blue += source.getSample(i, j, 2);
                    }
                }
                raster.setSample(x, y, 0, (int) ((red + n / 2) / n));
                raster.setSample(x, y, 1, (int) ((green + n / 2) / n));
                raster.setSample(x, y, 2, (int) ((blue + n / 2) / n));
            }
        }
        return new BufferedImage(sharp.getColorModel(), raster, false, null);
    }
}
