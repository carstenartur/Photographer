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

    @Test void publicSelectionMatchesNativeAndEncodedReferenceHashes() throws Exception {
        var path = Path.of(System.getProperty("raw4667"));
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(path);
            assertEquals(1, decoder.getFrameCount());
            assertEquals(2, decoder.getRawTracks().size());
            String[] encoded = {"995c65e21854b1e863548a322dcb341908520a38ef89c4954d5ee4677edda3a9",
                    "7e7f3d6822fa0b66adb70f48e676713c90c1fc25c85e7d0d5a3d1fd46413ea67"};
            for (int shot = 0; shot < 2; shot++) {
                int track = 2 + shot * 2;
                var hash = MessageDigest.getInstance("SHA-256");
                decoder.copyEncodedSample(track, 0, new DigestOutputStream(java.io.OutputStream.nullOutputStream(), hash));
                assertEquals(encoded[shot], HexFormat.of().formatHex(hash.digest()));
                var image = shot == 0 ? decoder.decode(Cr3DecodeOptions.rawSensor())
                        : decoder.readSecondarySensor(track, 0, 1);
                int[] row = new int[4352];
                for (int y = 0; y < 2850; y++) {
                    image.getRaster().getSamples(0, y, 4352, 1, 0, row);
                    for (int v : row) { hash.update((byte)(v >>> 8)); hash.update((byte)v); }
                }
                assertEquals(SENSOR[shot], HexFormat.of().formatHex(hash.digest()));
            }
        }
    }

    /** Optional sidecars from the registered black-box command allow a site-by-site comparison. */
    @Test @EnabledIfSystemProperty(named = "raw4667Sidecars", matches = "true")
    void zeroDifferingSitesAgainstBothNativePgmFiles() throws Exception {
        var path = Path.of(System.getProperty("raw4667"));
        byte[] header = "P5\n4352 2850\n65535\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(path);
            for (int shot = 0; shot < 2; shot++) {
                var image = shot == 0 ? decoder.decode(Cr3DecodeOptions.rawSensor().maxWorkers(1))
                        : decoder.readSecondarySensor(4, 0, 1);
                var pgm = Path.of(path + (shot == 0 ? ".pgm" : "-1.pgm"));
                int differences = 0, maximumError = 0;
                try (var reference = new java.io.DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(pgm)))) {
                    assertArrayEquals(header, reference.readNBytes(header.length));
                    int[] row = new int[4352];
                    for (int y = 0; y < 2850; y++) {
                        image.getRaster().getSamples(0, y, 4352, 1, 0, row);
                        for (int value : row) {
                            int error = Math.abs(reference.readUnsignedShort() - value);
                            if (error != 0) differences++;
                            maximumError = Math.max(error, maximumError);
                        }
                    }
                    assertEquals(-1, reference.read());
                }
                assertEquals(0, differences);
                assertEquals(0, maximumError);
            }
        }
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
