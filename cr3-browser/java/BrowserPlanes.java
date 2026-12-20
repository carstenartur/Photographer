package com.photographer.focusstack.cr3.raw.codec;

import org.teavm.jso.typedarrays.Int32Array;

/** Export only the directory of a validated native lossless track. */
public final class BrowserPlanes {
    private BrowserPlanes() {}

    public static Int32Array directory(CrxSensorDecoder decoder, int start, int fileSize) {
        if (!(decoder instanceof CrxTileDecoder tiles)) return null;
        int[] values = new int[tiles.header().tiles().size() * 4 * 5];
        int i = 0, left = 0;
        for (var tile : tiles.header().tiles()) {
            int columns = Math.min(tiles.tileWidth(), tiles.width() - left) / 2;
            for (var plane : tile.planes()) {
                var band = plane.subbands().getFirst();
                int offset = Math.addExact(start, Math.toIntExact(band.dataOffset()));
                int length = Math.toIntExact(band.dataSize());
                if (offset < 0 || length > fileSize - offset) {
                    throw new IllegalArgumentException("Invalid plane extent");
                }
                values[i++] = offset;
                values[i++] = length;
                values[i++] = left + (plane.index() & 1);
                values[i++] = plane.index() / 2;
                values[i++] = columns;
            }
            left += tiles.tileWidth();
        }
        return Int32Array.copyFromJavaArray(values);
    }
}
