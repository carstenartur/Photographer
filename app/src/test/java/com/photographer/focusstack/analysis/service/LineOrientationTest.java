package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.controller.AnalysisController;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.awt.image.BufferedImage;
import java.util.function.IntBinaryOperator;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LineOrientationTest {
    private static MockMultipartFile target(IntBinaryOperator signal) throws Exception {
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) image.setRGB(x, y, signal.applyAsInt(x, y) * 0xffffff);
        }
        return new MockMultipartFile("images", FocusReplay.png(image));
    }

    @Test
    void directionalChecksRejectDistractorsAndPreserveDefault() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(
                new AnalysisController(null, null, null, new ImageJProcessor(), null)).build();
        var vertical = target((x, y) -> x % 2);
        var horizontal = target((x, y) -> y % 2);
        var edge = target((x, y) -> x / 32);
        var checker = target((x, y) -> (x + y) % 2);
        String url = "/api/v1/analysis/focus-coverage";
        String advice = "$.firstCoveredPrefixLength";
        mvc.perform(multipart(url).file(horizontal).param("threshold", ".3"))
                .andExpect(status().isOk()).andExpect(jsonPath(advice).value(1));
        mvc.perform(multipart(url).file(edge).file(checker).file(horizontal).param("threshold", ".3")
                .param("lineOrientation", "VERTICAL")).andExpect(status().isOk()).andExpect(jsonPath(advice).doesNotExist());
        mvc.perform(multipart(url).file(horizontal).file(vertical).file(horizontal).param("threshold", ".3")
                .param("lineOrientation", "VERTICAL")).andExpect(status().isOk()).andExpect(jsonPath(advice).value(2));
        mvc.perform(multipart(url).file(vertical).file(horizontal).param("threshold", ".3")
                .param("lineOrientation", "HORIZONTAL")).andExpect(status().isOk()).andExpect(jsonPath(advice).value(2));
    }
}
