package com.photographer.focusstack.dng.imageio;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class Cr2ImageReaderTest {
    @Test void slicesAndDiscovery() throws IOException {
        var file = HexFormat.of().parseHex(Files.readString(Path.of("src/test/resources/tiny-cr2.hex")).strip());
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(file))) {
            assertInstanceOf(Cr2ImageReader.class,ImageIO.getImageReaders(in).next());
            assertEquals(0,in.getStreamPosition());
            var decoder = new Cr2Decoder(in);
            var reused = new short[8];
            decoder.readMosaic(reused);
            assertArrayEquals(decoder.mosaic(),reused);
            assertThrows(IllegalArgumentException.class,()->decoder.readMosaic(new short[7]));
            in.seek(0);
            assertArrayEquals(new short[]{8193,8193,8194,8194,8194,8194,8195,8195},new Cr2Decoder(in).mosaic());
        }
        var image = ImageIO.read(new ByteArrayInputStream(file));
        assertEquals(4,image.getWidth());
        assertArrayEquals(new int[]{16,16,16},image.getSampleModel().getSampleSize());
        file[402] = 3;
        assertThrows(IOException.class,()->ImageIO.read(new ByteArrayInputStream(file)));
    }

    @Test void borrowedRowsAndSliceBorders() throws IOException {
        var file = HexFormat.of().parseHex(Files.readString(Path.of("src/test/resources/tiny-cr2.hex")).strip());
        for (int[] layout : new int[][]{{0,4,4},{1,1,3},{1,3,1},{3,1,1},{1,2,2}}) {
            for (int k=0; k<3; k++) file[400+2*k] = (byte) layout[k];
            try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(file))) {
                var decoder = new Cr2Decoder(in);
                int[] hits = new int[8];
                short[] rgb = new short[24];
                decoder.developTo((x,y,n,pixels) -> {
                    for (int i=0; i<n; i++) hits[y*4+x+i]++;
                    System.arraycopy(pixels,0,rgb,3*(y*4+x),3*n);
                });
                assertArrayEquals(new int[]{1,1,1,1,1,1,1,1},hits);
                assertArrayEquals(rgb,(short[])decoder.develop().getRaster().getDataElements(0,0,4,2,null));
                assertThrows(IOException.class, () -> decoder.developTo((x,y,n,pixels) -> {
                    throw new IOException("cancelled");
                }));
            }
        }
    }
}
