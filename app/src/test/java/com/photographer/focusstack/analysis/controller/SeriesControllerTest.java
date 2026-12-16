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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SeriesControllerTest {
    private static MockMultipartFile frame(int value) throws Exception {
        var cm = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = cm.createCompatibleWritableRaster(64, 64);
        raster.setSample(10, 10, 0, value);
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
        }
        mvc.perform(multipart(url).file(frame(1)).file(frame(2)).param("plane", "3"))
                .andExpect(status().isBadRequest());
    }
}
