package com.photographer.focusstack.cr3.imagej;

import com.photographer.focusstack.cr3.processing.LensSource;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class Cr3SequenceImporterTest {
    private static final Path FILE = Path.of("../canon-cr3-container/src/test/resources/raw-frames/control.cr3");
    @Test void virtualSensorAndColorAxesAndSecondary() throws Exception {
        var nativeImage = Cr3SequenceImporter.openSequence(FILE, 0, 0, 2, false);
        assertTrue(nativeImage.getStack().isVirtual());
        assertEquals(3, nativeImage.getNFrames());
        assertEquals(11000, nativeImage.getStack().getProcessor(3).get(0));
        assertEquals(1000, nativeImage.getStack().getProcessor(1).get(0));
        var color = Cr3SequenceImporter.openSequence(FILE, 0, 1, 2, true);
        assertEquals(3, color.getNChannels());
        assertEquals(2, color.getNFrames());
        assertEquals("track 0 / sample 2 / green", color.getStack().getSliceLabel(color.getStackIndex(2,1,2)));
        assertNotEquals(color.getStack().getProcessor(1).get(0), color.getStack().getProcessor(4).get(0));
        var extra = Cr3SequenceImporter.openSequence(FILE, 1, 0, 0, false);
        assertEquals(3200, extra.getStack().getProcessor(1).get(0));
    }

    @Test void focusCanChangeShadingButNeverGeometryOrCrop() throws Exception {
        var source = LensSource.load(Path.of("../docs/cleanroom/lensfun"));
        var first = source.resolve(shot(24, 10)).orElseThrow();
        var near = source.resolve(shot(24, 1)).orElseThrow();
        assertNotEquals(first.correction().k1(), near.correction().k1());
        assertTrue(Cr3SequenceImporter.sameField(first, near));
        assertFalse(Cr3SequenceImporter.sameField(first, source.resolve(shot(36, 10)).orElseThrow()));
        assertFalse(Cr3SequenceImporter.sameField(first, null));
        assertFalse(Cr3SequenceImporter.sameField(null, near));
    }

    private static LensSource.Capture shot(double focal, double focus) {
        return new LensSource.Capture("EOS R", "RF24-105mm F4L IS USM", focal, 4, focus, 6744, 4500);
    }
}
