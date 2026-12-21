package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import com.photographer.focusstack.cr3.raw.Cr3Workers;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.function.BiFunction;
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

    private short[] spare = new short[0];

    // Render one immutable window while the predictor fills the other. The
    // barrier keeps all consumer callbacks on the caller, even on cancellation.
    void process(int[] starts, int[] ends, boolean parallel, BiFunction<Integer, short[], BufferedImage> render,
                 Cr3Decoder.StripConsumer output) throws IOException, Cr3Exception {
        read(starts[0], ends[0], false);
        for (int i = 0; i < starts.length; i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("RGB import stopped");
            if (i+1 == starts.length) {
                finish();
                output.accept(i, render.apply(i, samples));
            } else if (!parallel) {
                output.accept(i, render.apply(i, samples));
                read(starts[i+1], ends[i+1], false);
            } else {
                int index = i;
                short[] current = samples;
                var result = new BufferedImage[1];
                var failure = new Exception[1];
                Cr3Workers.run(2, task -> {
                    if (task == 0) {
                        result[0] = render.apply(index, current);
                    } else {
                        try {
                            read(starts[index+1], ends[index+1], true);
                        } catch (IOException | Cr3Exception e) {
                            failure[0] = e;
                        }
                    }
                });
                if (failure[0] instanceof IOException e) throw e;
                if (failure[0] instanceof Cr3Exception e) throw e;
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("RGB import stopped");
                output.accept(i, result[0]);
            }
        }
    }

    private void read(int start, int end, boolean alternate) throws IOException, Cr3Exception {
        int length = Math.multiplyExact(end-start, area.width);
        short[] output = alternate ? spare : samples;
        if (output.length != length) output = new short[length];
        if (alternate) spare = samples;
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
        samples = output;
    }

    private void finish() throws IOException, Cr3Exception {
        // Validate even the cropped bottom margin before publishing the last strip.
        while (stream.read(row, 0)) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("RGB import stopped");
        }
    }
}
