package com.photographer.focusstack.cr3.imagej;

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
}
