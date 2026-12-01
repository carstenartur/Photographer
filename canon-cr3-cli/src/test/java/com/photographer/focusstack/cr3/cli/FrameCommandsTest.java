package com.photographer.focusstack.cr3.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;

class FrameCommandsTest {
    @Test void calibratedDngReopensWithMeasuredTagsAndNativeSamples(@TempDir Path temp) throws Exception {
        var input = Path.of("../canon-cr3-imageio/src/test/resources/samples/sample.cr3");
        FrameCommands.run("export-frames", input, List.of("2", "0", "0", "DNG", temp.toString()));
        var dng = temp.resolve("track-2-frame-000000.dng");
        var spi = new com.photographer.focusstack.dng.imageio.DngImageReaderSpi();
        var reader = spi.createReaderInstance();
        try (var stream = new javax.imageio.stream.FileImageInputStream(dng.toFile());
             var decoder = new com.photographer.focusstack.cr3.decode.Cr3Decoder()) {
            assertTrue(spi.canDecodeInput(stream));
            reader.setInput(stream);
            var tags = ((com.photographer.focusstack.dng.imageio.DngImageMetadata) reader.getImageMetadata(0)).toDirectory();
            assertEquals(14335, tags.getTIFFField(50717).getAsInt(0));
            var area = new java.awt.Rectangle(120, 28, 4, 4);
            var param = reader.getDefaultReadParam();
            param.setSourceRegion(area);
            var actual = reader.readRaster(0, param);
            decoder.setInput(input);
            var expected = decoder.decodeRawRegion(com.photographer.focusstack.cr3.decode.Cr3DecodeOptions.rawSensor(), area, 1, 1);
            assertArrayEquals(expected.getRaster().getPixels(0,0,4,4,(int[])null),
                    actual.getPixels(actual.getMinX(), actual.getMinY(),4,4,(int[])null));
        } finally { reader.dispose(); }
    }

    @Test void exportsOnlySelectedSamplesAndPreservesExistingFiles(@TempDir Path temp) throws Exception {
        var input = temp.resolve("test.cr3");
        try (var in = getClass().getResourceAsStream("/raw-frames/control.cr3")) { Files.copy(in, input); }
        var args = List.of("0", "1", "2", "TIFF", temp.toString());
        FrameCommands.run("export-frames", input, args);
        var tif = temp.resolve("track-0-frame-000002.tif");
        assertEquals(11000, ImageIO.read(tif.toFile()).getRaster().getSample(0,0,0));
        assertThrows(FileAlreadyExistsException.class, () -> FrameCommands.run("export-frames", input, args));
        FrameCommands.run("export-frames", input, List.of("1", "0", "0", "CRX", temp.toString()));
        assertEquals(140, Files.size(temp.resolve("track-1-frame-000000.crx")));
        assertThrows(Exception.class, () -> FrameCommands.run("export-frames", input,
                List.of("0", "1", "1", "DNG", temp.toString())));
        assertFalse(Files.exists(temp.resolve("track-0-frame-000001.dng")));
    }
}
