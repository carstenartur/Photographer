package com.photographer.focusstack.cr3.raw.codec;

import com.photographer.focusstack.cr3.Cr3Exception;
import java.io.IOException;

/** Complete 2x2 CFA cells at even spacing. No full-size mosaic or interpolated RGB is retained. */
public record BayerCells(int width, int height, short[] samples) {
    public static BayerCells read(CrxSensorDecoder decoder, int left, int top, int width, int height,
                                  int maxEdge, int workers) throws Cr3Exception, IOException {
        if (width < 2 || height < 2 || maxEdge < 1 || maxEdge > 8192) {
            throw new IllegalArgumentException("Expected full Bayer cells and maxEdge in 1..8192");
        }
        int step = 2 * Math.ceilDiv(Math.max(width, height), 2 * maxEdge);
        int cols = 1 + (width - 2) / step, rows = 1 + (height - 2) / step;
        short[] cells = new short[Math.multiplyExact(Math.multiplyExact(cols, rows), 4)];
        decoder.decodeRows((x, y, row) -> {
            int dy = y - top;
            if (dy < 0 || dy % step > 1 || dy / step >= rows) return;
            int phase = (x - left) & 1;
            int start = (left + phase - x) / 2;
            int stride = step / 2;
            int first = Math.max(0, Math.ceilDiv(-start, stride));
            int out = 4 * (dy / step * cols + first) + 2 * (dy & 1) + phase;
            for (int j = first, i = start + first * stride; j < cols && i < row.length;
                    j++, i += stride, out += 4) cells[out] = (short) row[i];
        }, workers);
        return new BayerCells(cols, rows, cells);
    }
}
