package com.photographer.focusstack.cr3.metadata;

import com.photographer.focusstack.cr3.container.Cr3Container;
import com.photographer.focusstack.cr3.container.Cr3Track;

import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.nio.ByteOrder;

/** As-shot gains and sensor levels in the native RGGB order from Canon CTMD ColorData. */
public record Cr3ColorData(int redGain, int greenRedGain, int greenBlueGain, int blueGain,
                           int redBlack, int greenRedBlack, int greenBlueBlack, int blueBlack, int white) {

    /**
     * Reads capture calibration while preserving the stream position and byte order.
     * Returns null when the capture has no supported ColorData layout.
     */
    public static Cr3ColorData read(ImageInputStream input, Cr3Container container) throws IOException {
        Cr3Track ctmd = null;
        for (Cr3Track track : container.tracks()) {
            if ("CTMD".equals(track.codecType())) {
                ctmd = track;
            }
        }
        return ctmd == null ? null : readColorData(input, ctmd);
    }

    /** Returns red, green and blue gain ratios using the mean green gain, or null for invalid values. */
    public double[] whiteBalanceMultipliers() {
        if (redGain <= 0 || greenRedGain <= 0 || greenBlueGain <= 0 || blueGain <= 0) {
            return null;
        }
        double green = (greenRedGain + greenBlueGain) / 2.0;
        return new double[]{redGain / green, 1.0, blueGain / green};
    }

    // CTMD records and their nested blocks have little-endian lengths including their headers.
    // Type 8 contains block 0x927c (EXIF MakerNote), which carries a self-contained TIFF.
    private static Cr3ColorData readColorData(ImageInputStream input, Cr3Track track) throws IOException {
        long pos = track.dataOffset();
        if (pos < 0 || track.dataSize() < 12 || pos > Long.MAX_VALUE - track.dataSize()) {
            return null;
        }
        long end = pos + track.dataSize();
        long originalPosition = input.getStreamPosition();
        ByteOrder originalOrder = input.getByteOrder();
        try {
            input.setByteOrder(ByteOrder.LITTLE_ENDIAN);
            while (end - pos >= 12) {
                input.seek(pos);
                long length = input.readUnsignedInt();
                int type = input.readUnsignedShort();
                if (length < 12 || length > end - pos) return null;
                if (type == 8) return readMakerNote(input, pos + 12, pos + length);
                pos += length;
            }
            return null;
        } finally {
            input.setByteOrder(originalOrder);
            input.seek(originalPosition);
        }
    }

    private static Cr3ColorData readMakerNote(ImageInputStream input, long pos, long end) throws IOException {
        while (end - pos >= 8) {
            input.seek(pos);
            long length = input.readUnsignedInt();
            long tag = input.readUnsignedInt();
            if (length < 8 || length > end - pos) return null;
            if (tag == 0x927c) {
                var tags = TiffIfdParser.parseIfd(input, pos + 8, length - 8);
                if (tags.get(0x4001) instanceof TiffIfdParser.TagValue.IntArrayValue field) {
                    return fromWords(field.values());
                }
                return null;
            }
            pos += length;
        }
        return null;
    }

    // Offsets are 16-bit words in the MakerNote ColorData array, not byte offsets.
    static Cr3ColorData fromWords(int[] words) {
        if (words.length == 0) return null;
        int gain;
        int black;
        switch (words[0]) {
            case 16, 17, 18, 19 -> { gain = 71; black = 792; }
            case 32, 33 -> { gain = 85; black = 806; }
            case 48 -> { gain = 105; black = 636; }
            case 65 -> { gain = 105; black = 656; }
            default -> { return null; }
        }
        if (words.length <= black + 5) return null;
        int white = words[black + 5];
        for (int i = 0; i < 4; i++) {
            if (words[gain + i] <= 0 || words[black + i] >= white) return null;
        }
        return new Cr3ColorData(words[gain], words[gain + 1], words[gain + 2], words[gain + 3],
                words[black], words[black + 1], words[black + 2], words[black + 3], white);
    }
}
