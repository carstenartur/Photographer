package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.raw.codec.BayerCells;
import com.photographer.focusstack.cr3.processing.SrgbConverter;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import javax.imageio.ImageTypeSpecifier;

final class CellPreview {
    private CellPreview() {}

    static BufferedImage develop(BayerCells cells, int red, int black, int white, double[] gains,
                                 double[][] matrix, boolean srgb) {
        var space = ColorSpace.getInstance(srgb ? ColorSpace.CS_sRGB : ColorSpace.CS_LINEAR_RGB);
        var type = ImageTypeSpecifier.createBanded(space, new int[]{0,1,2}, new int[3],
                DataBuffer.TYPE_USHORT, false, false);
        var image = type.createBufferedImage(cells.width(), cells.height());
        short[] data = cells.samples();
        double[] rgb = new double[3];
        int[] row = new int[cells.width() * 3];
        for (int y = 0, i = 0; y < cells.height(); y++) {
            for (int x = 0; x < cells.width(); x++, i += 4) {
                rgb[0] = data[i + red] & 65535;
                rgb[1] = ((data[i + (red ^ 1)] & 65535) + (data[i + (red ^ 2)] & 65535)) * .5;
                rgb[2] = data[i + (red ^ 3)] & 65535;
                for (int c = 0; c < 3; c++) {
                    rgb[c] = Math.max(0, rgb[c] - black) * (gains == null ? 1 : gains[c]) / (white - black);
                }
                for (int c = 0; c < 3; c++) {
                    double v = matrix == null ? rgb[c] : matrix[c][0]*rgb[0] + matrix[c][1]*rgb[1] + matrix[c][2]*rgb[2];
                    v = Math.clamp(v, 0, 1);
                    row[3*x+c] = (int) Math.round(65535 * (srgb ? SrgbConverter.linearToSrgb(v) : v));
                }
            }
            image.getRaster().setPixels(0, y, cells.width(), 1, row);
        }
        return image;
    }
}
