package com.photographer.focusstack.cr3.imageio;

import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import java.awt.Point;
import java.awt.Rectangle;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Cr3IndexedImageTest {
    @Test void selectsNativeAndDevelopedFramesWithoutAttachingCoverMetadata() throws Exception {
        var reader = new CanonCr3ImageReaderSpi().createReaderInstance();
        try (var in = new MemoryCacheImageInputStream(getClass().getResourceAsStream("/raw-frames/control.cr3"))) {
            reader.setInput(in);
            assertEquals(3, reader.getNumImages(true));
            var param = new CanonCr3ImageReadParam();
            param.setDecodeOptions(Cr3DecodeOptions.rawSensor());
            param.setSourceRegion(new Rectangle(1, 0, 1, 2));
            param.setSourceSubsampling(1, 2, 0, 0);
            param.setDestinationOffset(new Point(2, 1));
            assertEquals(11001, reader.readRaster(2, param).getSample(2, 1, 0));
            assertEquals(5001, reader.read(1, param).getRaster().getSample(2, 1, 0));
            assertEquals(1001, reader.readRaster(0, param).getSample(2, 1, 0));
            assertNotEquals(reader.read(0).getRGB(0, 0), reader.read(2).getRGB(0, 0));
            assertEquals(2, reader.getWidth(2));
            assertEquals(0, reader.getNumThumbnails(2));
            assertNull(reader.getImageMetadata(2));
            assertThrows(IndexOutOfBoundsException.class, () -> reader.read(3));
        } finally { reader.dispose(); }
    }
}
