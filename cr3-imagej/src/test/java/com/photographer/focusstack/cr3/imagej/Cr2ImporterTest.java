package com.photographer.focusstack.cr3.imagej;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Cr2ImporterTest {
    @Test void importsSensorAndLinearColor(@TempDir Path temp) throws Exception {
        var path = temp.resolve("sample.cr2");
        var hex = Files.readString(Path.of("../canon-cr3-imageio/src/test/resources/tiny-cr2.hex"));
        Files.write(path,HexFormat.of().parseHex(hex.strip()));
        var sensor = Cr2Importer.open(path,true);
        assertEquals(8195,sensor.getPixel(3,1)[0]);
        assertEquals(16,sensor.getBitDepth());
        var color = Cr2Importer.open(path,false);
        assertEquals(3,color.getNChannels());
        assertEquals(16,color.getBitDepth());
    }
}
