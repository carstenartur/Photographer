package com.photographer.focusstack.cr3.raw.codec;

import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.raw.Cr3Workers;
import com.photographer.focusstack.cr3.bmff.Cmp1Box;

import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;

/**
 * Internal bridge from a validated native CRX directory to tile-plane Bayer rows.
 * Each decode owns its predictor and lifting state. The input backing the directory
 * must stay available and unchanged until the decode returns.
 */
@FunctionalInterface
public interface CrxSensorDecoder {
    /**
     * Receives unsigned sensor samples at (x, y), (x + 2, y), and so on.
     * The row is borrowed, read-only and valid only during this call. With parallel
     * decoding, callbacks for disjoint sensor positions may overlap.
     */
    @FunctionalInterface
    interface RowConsumer {
        void write(int x, int y, int[] samples);
    }

    /** Chooses how many consecutive rows to read from the start of a tile plane. */
    @FunctionalInterface
    interface PlaneRowLimit {
        PlaneRowLimit ALL_ROWS = (x, y, columns, rows) -> rows;

        int rowsToRead(int x, int y, int columns, int rows);
    }

    /** Validates the profile, dimensions and directory before the caller allocates its output. */
    static CrxSensorDecoder prepare(byte[] track, int width, int height, int depth,
                                    CrxHeader.CodecVersion version, Cmp1Box cmp) throws Cr3Exception, IOException {
        return prepare(track == null ? null : CrxTrackInput.fromArray(track), width, height, depth, version, cmp);
    }

    /**
     * Reads independent subbands on demand from an open, seekable stream owned by the caller.
     * The offset and length describe the sample's byte range in the supplied stream. Synchronized refills
     * can move the stream cursor.
     */
    static CrxSensorDecoder prepare(ImageInputStream input, long offset, int length, int width, int height,
                                    int depth, CrxHeader.CodecVersion version, Cmp1Box cmp)
            throws Cr3Exception, IOException {
        return prepare(CrxTrackInput.fromStream(input, offset, length), width, height, depth, version, cmp);
    }

    /**
     * Reads the sample's byte range using positional I/O, leaving the caller's channel open
     * and its cursor untouched.
     */
    static CrxSensorDecoder prepare(FileChannel channel, long offset, int length, int width, int height,
                                    int depth, CrxHeader.CodecVersion version, Cmp1Box cmp)
            throws Cr3Exception, IOException {
        return prepare(CrxTrackInput.fromChannel(channel, offset, length), width, height, depth, version, cmp);
    }

    private static CrxSensorDecoder prepare(CrxTrackInput track, int width, int height, int depth,
                                            CrxHeader.CodecVersion version, Cmp1Box cmp)
            throws Cr3Exception, IOException {
        if (CrxLossyDecoder.isLossy(cmp)) {
            return CrxLossyDecoder.prepare(track, width, height, depth, version, cmp);
        }
        return CrxNativeLosslessImage.prepare(track, width, height, depth, version, cmp);
    }

    /** A single forward pass over complete, interleaved sensor rows in increasing y order. */
    @FunctionalInterface
    interface RowStream {
        /** Fill exactly one row. Returns false at end of frame. Discard the stream after an error. */
        boolean read(short[] destination, int offset) throws Cr3Exception, IOException;
    }

    /** Opens independent predictor state. The original input must remain open and unchanged. */
    default RowStream openRows() throws Cr3Exception, IOException {
        throw new UnsupportedOperationException("Ordered rows require a native CRX directory");
    }

    /** Decodes synchronously in tile and plane directory order, with consecutive rows in each plane. */
    void decodeRows(RowConsumer consumer) throws Cr3Exception, IOException;

    /**
     * Decodes with an upper bound on workers (zero selects automatically, one selects serial decoding).
     * The consumer must support concurrent callbacks for different Bayer positions. Rows of the same
     * Bayer position are sequential across tiles. All callbacks finish before this method returns.
     * Implementations supporting only serial decoding may delegate to the one-argument method.
     */
    default void decodeRows(RowConsumer consumer, int maxWorkers) throws Cr3Exception, IOException {
        Cr3Workers.count(maxWorkers, 1);
        decodeRows(consumer);
    }

    /**
     * Reads requested plane prefixes, including rows needed for prediction. A zero limit
     * skips the plane. Native decoders validate the directory and the payload they read.
     * The limit is in plane rows. Successive rows of a plane are two sensor rows apart.
     * Consumers that can write disjoint tiles concurrently may allow independent tiles.
     * Consumers must clip samples to their requested region. Other implementations can
     * decode the whole image.
     */
    default void decodeSelectedRows(RowConsumer consumer, int maxWorkers, PlaneRowLimit limit,
                                    boolean allowIndependentTiles) throws Cr3Exception, IOException {
        decodeRows(consumer, maxWorkers);
    }
}
