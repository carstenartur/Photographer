package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.analysis.service.RawDecodeBudget;
import com.photographer.focusstack.analysis.service.SeriesProcessor;
import com.photographer.focusstack.analysis.service.StackFileProcessor;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.service.StackingJobService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.imageio.ImageIO;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SeriesControllerTest {
    private static MockMultipartFile frame(int... values) throws Exception {
        var cm = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = cm.createCompatibleWritableRaster(64, 64);
        for (int band = 0; band < values.length; band++) raster.setSample(10, 10, band, values[band]);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(cm, raster, false, null), "png", bytes);
        return new MockMultipartFile("frames", "input.png", "image/png", bytes.toByteArray());
    }

    @Test
    void exerciseAllExportsAndInvalidPlane() throws Exception {
        var budget = new RawDecodeBudget(1, 150L << 20);
        var service = new SeriesProcessor(new StackFileProcessor(budget), budget);
        var mvc = MockMvcBuilders.standaloneSetup(new SeriesController(service,
                mock(StackingJobService.class), mock(FrameDataStore.class))).build();
        String url = "/api/v1/analysis/series";
        for (var mode : SeriesProcessor.Mode.values()) {
            var response = mvc.perform(multipart(url).file(frame(21001)).file(frame(21005)).param("mode", mode.name()))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var decoded = ImageIO.read(new ByteArrayInputStream(response.getContentAsByteArray()));
            assertEquals(64, decoded.getWidth());
            if (mode == SeriesProcessor.Mode.BURST) assertEquals(21003, decoded.getRaster().getSample(10, 10, 0));
            int bits = mode == SeriesProcessor.Mode.BURST || mode == SeriesProcessor.Mode.REFOCUS ? 16 : 8;
            assertArrayEquals(new int[]{bits, bits, bits}, decoded.getColorModel().getComponentSize());
        }
        mvc.perform(multipart(url).file(frame(1)).file(frame(2)).param("plane", "3"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void refocusPreservesLowerBitsThroughHttpAndPngRoundTrip() throws Exception {
        var budget = new RawDecodeBudget(1, 150L << 20);
        var service = new SeriesProcessor(new StackFileProcessor(budget), budget);
        var mvc = MockMvcBuilders.standaloneSetup(new SeriesController(service,
                mock(StackingJobService.class), mock(FrameDataStore.class))).build();
        int[] expected = {21001, 33007, 47011};
        var response = mvc.perform(multipart("/api/v1/analysis/series")
                        .file(frame(expected)).file(frame(expected))
                        .param("mode", "REFOCUS").param("plane", "2"))
                .andExpect(status().isOk()).andReturn().getResponse();
        var decoded = ImageIO.read(new ByteArrayInputStream(response.getContentAsByteArray()));
        assertEquals(DataBuffer.TYPE_USHORT, decoded.getRaster().getTransferType());
        assertArrayEquals(new int[]{16, 16, 16}, decoded.getColorModel().getComponentSize());
        assertArrayEquals(expected, decoded.getRaster().getPixel(10, 10, (int[]) null));
    }
}
