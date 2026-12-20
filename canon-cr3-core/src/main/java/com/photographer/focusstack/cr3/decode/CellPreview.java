package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.raw.codec.BayerCells;
import com.photographer.focusstack.cr3.processing.SrgbConverter;
import com.photographer.focusstack.cr3.raw.Cr3Workers;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import javax.imageio.ImageTypeSpecifier;

final class CellPreview {
    private CellPreview() {}

    static BufferedImage develop(BayerCells cells, int red, int black, int white, double[] gains,
                                 double[][] matrix, boolean srgb, int maxWorkers) {
        var space = ColorSpace.getInstance(srgb ? ColorSpace.CS_sRGB : ColorSpace.CS_LINEAR_RGB);
        var type = ImageTypeSpecifier.createBanded(space, new int[]{0,1,2}, new int[3],
                DataBuffer.TYPE_USHORT, false, false);
        var image = type.createBufferedImage(cells.width(), cells.height());
        short[] data = cells.samples();
        short[][] bands = ((DataBufferUShort) image.getRaster().getDataBuffer()).getBankData();
        int pixels = cells.width() * cells.height();
        int workers = Cr3Workers.count(maxWorkers, Math.ceilDiv(pixels, 128 * 1024));
        Cr3Workers.run(workers, worker -> {
            int first = (int) ((long) pixels * worker / workers);
            int end = (int) ((long) pixels * (worker + 1) / workers);
            double[] rgb = new double[3];
            for (int pixel = first; pixel < end; pixel++) {
                int i = pixel * 4;
                rgb[0] = data[i + red] & 65535;
                rgb[1] = ((data[i + (red ^ 1)] & 65535) + (data[i + (red ^ 2)] & 65535)) * .5;
                rgb[2] = data[i + (red ^ 3)] & 65535;
                for (int c = 0; c < 3; c++) {
                    rgb[c] = Math.max(0, rgb[c] - black) * (gains == null ? 1 : gains[c]) / (white - black);
                }
                for (int c = 0; c < 3; c++) {
                    double v = matrix == null ? rgb[c] : matrix[c][0]*rgb[0] + matrix[c][1]*rgb[1] + matrix[c][2]*rgb[2];
                    bands[c][pixel] = srgb ? SrgbConverter.encode16(v)
                            : (short) Math.round(65535 * Math.clamp(v, 0, 1));
                }
            }
        });
        return image;
    }
}
