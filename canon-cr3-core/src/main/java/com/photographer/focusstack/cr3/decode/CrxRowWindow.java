package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import java.util.concurrent.Executors;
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
        // Keep the caller outside the shared worker pool so nested RGB stripes can run
        // concurrently. Closing the executor joins any outstanding read on every exit.
        try (var loader = parallel ? Executors.newSingleThreadExecutor() : null) {
            for (int i = 0; i < starts.length; i++) {
                checkInterrupted();
                if (i + 1 == starts.length) {
                    finish();
                    output.accept(i, render.apply(i, samples));
                } else if (loader == null) {
                    output.accept(i, render.apply(i, samples));
                    read(starts[i+1], ends[i+1], false);
                } else {
                    int nextIndex = i + 1;
                    short[] current = samples;
                    var pending = loader.submit(() -> {
                        read(starts[nextIndex], ends[nextIndex], true);
                        return null;
                    });
                    var result = render.apply(i, current);
                    try {
                        pending.get();
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("RGB import stopped");
                    } catch (java.util.concurrent.ExecutionException failed) {
                        Throwable cause = failed.getCause();
                        if (cause instanceof IOException io) throw io;
                        if (cause instanceof Cr3Exception cr3) throw cr3;
                        if (cause instanceof RuntimeException bug) throw bug;
                        if (cause instanceof Error error) throw error;
                        throw new IOException(cause);
                    }
                    checkInterrupted();
                    output.accept(i, result);
                }
            }
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("RGB import stopped");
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
