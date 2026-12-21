package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import java.awt.Rectangle;
import java.io.IOException;
import java.io.InterruptedIOException;

/** Slides a cropped Bayer window forward while the predictors continue across strip boundaries. */
final class CrxRowWindow {
    private final CrxSensorDecoder.RowStream stream;
    private final short[] row;
    private final Rectangle area;
    private int next;
    private int first;
    private short[] samples = new short[0];

    CrxRowWindow(CrxSensorDecoder sensor, int width, Rectangle area) throws Cr3Exception, IOException {
        this.stream = sensor.openRows();
        this.row = new short[width];
        this.area = area;
    }

    short[] read(int start, int end) throws IOException, Cr3Exception {
        int length = Math.multiplyExact(end-start, area.width);
        short[] output = samples.length == length ? samples : new short[length];
        int overlap = next-area.y-start;
        if (overlap > 0) {
            System.arraycopy(samples, (start-first)*area.width, output, 0, overlap*area.width);
        }
        while (next < area.y+end) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("RGB import stopped");
            if (!stream.read(row, 0)) throw new IOException("Short CRX image");
            int y = next++ - area.y;
            if (y >= start) System.arraycopy(row, area.x, output, (y-start)*area.width, area.width);
        }
        first = start;
        return samples = output;
    }

    void finish() throws IOException, Cr3Exception {
        // Validate even the cropped bottom margin before publishing the last strip.
        while (stream.read(row, 0)) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("RGB import stopped");
        }
    }
}
