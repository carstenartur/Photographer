package com.photographer.focusstack.analysis.service;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BoxRefocusTest {
    @Test
    void renderingControlPreservesLowBitsAndExposesCrossBoundaryMixing() {
        int width = 17, height = 13;
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB), false, false,
                Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = model.createCompatibleWritableRaster(width, height);
        var depth = new float[width * height];
        var confidence = new float[depth.length];
        Arrays.fill(confidence, 1);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            depth[y * width + x] = x < 8 ? 1 : 3;
            for (int c = 0; c < 3; c++) raster.setSample(x, y, c, x < 8 ? 10001 : 50003);
        }
        var result = BoxRefocus.render(new BufferedImage(model, raster, false, null), depth, confidence, 1);
        assertEquals(16, result.getColorModel().getComponentSize(0));
        assertEquals(10001, result.getRaster().getSample(7, 6, 0), "In-focus low bits");
        assertEquals(50003, result.getRaster().getSample(16, 6, 0), "Normalized border");
        assertTrue(result.getRaster().getSample(8, 6, 0) < 40000, "Unmasked box leaks the other surface");
        confidence[6 * width + 8] = 0;
        result = BoxRefocus.render(new BufferedImage(model, raster, false, null), depth, confidence, 1);
        assertEquals(50003, result.getRaster().getSample(8, 6, 0), "Unknown depth remains untouched");
    }
}
