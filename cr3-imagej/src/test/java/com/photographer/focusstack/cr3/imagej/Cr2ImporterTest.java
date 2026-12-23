package com.photographer.focusstack.cr3.imagej;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.photographer.focusstack.dng.imageio.Cr2Decoder;
import java.nio.charset.StandardCharsets;
import javax.imageio.stream.FileImageInputStream;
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
        try (var stream = new FileImageInputStream(path.toFile())) {
            var expected = new Cr2Decoder(stream).develop().getRaster();
            assertEquals(expected.getWidth(), color.getWidth());
            assertEquals(expected.getHeight(), color.getHeight());
            for (int c = 0; c < 3; c++) {
                var plane = color.getStack().getProcessor(c + 1);
                for (int y = 0; y < color.getHeight(); y++) {
                    for (int x = 0; x < color.getWidth(); x++) {
                        assertEquals(expected.getSample(x, y, c), plane.get(x, y));
                    }
                }
            }
        }
    }

    @Test void registersBothCr2Commands() throws Exception {
        try (var stream = getClass().getResourceAsStream("/plugins.config")) {
            var lines = new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            for (String mode : new String[]{"sensor", "color"}) {
                String title = mode.equals("sensor") ? "Sensor Data" : "Color Image";
                String entry = "File>Import, \"CR2 " + title + "...\", " + Cr2Importer.class.getName()
                        + "(\"" + mode + "\")";
                assertEquals(1L, lines.stream().filter(entry::equals).count());
            }
        }
    }
}
