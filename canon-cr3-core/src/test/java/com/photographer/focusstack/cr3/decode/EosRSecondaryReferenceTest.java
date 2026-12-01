package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.raw.codec.CrxHeader;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.imageio.stream.FileImageInputStream;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "raw4667", matches = ".+")
class EosRSecondaryReferenceTest {
    static final String[] SENSOR = {
            "0540c89acb5dbb14e8f185b7f4640ccc8882549bc189d0b0f797c72d4401a20e",
            "3500d95fba0e6d9374b1fc23aa148b2393c5a22f7d27f6db64cad0c17e146eff"};
    static String digest(byte[] values) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(values));
    }

    @Test void existingCodecOnTwoIndependentRecordedExtents() throws Exception {
        var path = Path.of(System.getProperty("raw4667"));
        assertEquals("08ae87dd40cf051d2073d0eb2309548297ce8780e0d956bd766fe36dc561d7d1",
                digest(Files.readAllBytes(path)));
        try (var in = new FileImageInputStream(path.toFile())) {
            var tracks = Cr3Parser.parse(in).tracks();
            for (int shot = 0; shot < 2; shot++) {
                var track = tracks.get(2 + 2 * shot);
                var cmp = track.cmp1();
                var codec = CrxSensorDecoder.prepare(in, track.dataOffset(), (int) track.dataSize(),
                        4352, 2850, 14, CrxHeader.detectVersion(cmp, null), cmp);
                byte[] raster = new byte[4352 * 2850 * 2];
                codec.decodeRows((x, y, row) -> {
                    for (int value : row) {
                        int offset = 2 * (y * 4352 + x);
                        raster[offset] = (byte) (value >>> 8);
                        raster[offset + 1] = (byte) value;
                        x += 2;
                    }
                });
                assertEquals(SENSOR[shot], digest(raster));
            }
        }
    }
}
