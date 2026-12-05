package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.analysis.service.ImageJProcessor;
import com.photographer.focusstack.astro.controller.DitherCalibrationController;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MeasurementPlanControllerTest {
    private final ImageJProcessor decoder = new ImageJProcessor();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new DitherCalibrationController(decoder), new AnalysisController(null,null,null,decoder,null)).build();

    private static MockMultipartFile image(BufferedImage img) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", bytes);
        return new MockMultipartFile("images", "frame.png", "image/png", bytes.toByteArray());
    }

    @Test void focusMultipartPreservesOrderAndRejectsAnUndecodableFrame() throws Exception {
        var img = new BufferedImage(32,16,BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) img.getRaster().setSample(x,y,0,(y+x)%2 * 255);
        var left = image(img);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 32; x++)
            img.getRaster().setSample(x,y,0,x < 16 ? 0 : (x+y)%2 * 255);
        mvc.perform(multipart("/api/v1/analysis/focus-coverage").file(left).file(left).file(image(img))
                        .param("threshold","0.3").param("blockSize","16"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.firstCoveredPrefixLength").value(3))
                .andExpect(jsonPath("$.selectedFrames.length()").value(2));
        mvc.perform(multipart("/api/v1/analysis/focus-coverage").file(new MockMultipartFile("images",new byte[]{1}))
                        .param("threshold","0.5"))
                .andExpect(status().isBadRequest());
    }

    @Test void measuredAstroShiftsAndJsonReplayGoThroughPublicEndpoints() throws Exception {
        var stars = new BufferedImage(96,96,BufferedImage.TYPE_INT_RGB);
        for (int[] p : new int[][]{{16,19},{72,22},{35,56},{64,77}}) {
            for (int y=-5; y<=5; y++) for (int x=-5; x<=5; x++) {
                int value = (int)(250 * Math.exp(-(x*x + y*y) / 6.0));
                stars.setRGB(p[0]+x,p[1]+y,0x010101*value);
            }
        }
        var shifted = new BufferedImage(96,96,BufferedImage.TYPE_INT_RGB);
        var graphics = shifted.createGraphics();
        try { graphics.drawImage(stars, 2, 0, null); } finally { graphics.dispose(); }
        var patch = new MockMultipartFile("patch","","application/json", """
                {"width":3,"height":1,"pixelsPerCell":2,"toleranceInCells":0.2,"testLossOfOne":true}
                """.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/v1/astro/dither-plan/frames").file(image(stars)).file(image(shifted)).file(patch))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedFrames.length()").value(2))
                .andExpect(jsonPath("$.problem.boundary").value("CROP"))
                .andExpect(jsonPath("$.design.measured.observations").value(5))
                .andExpect(jsonPath("$.design.measured.worstSkyContrastVariance").value("4"));
        mvc.perform(post("/api/v1/astro/dither-plan").contentType(MediaType.APPLICATION_JSON).content("""
                {"width":3,"height":1,"boundary":"CROP","exposures":[{"dx":0,"dy":0},{"dx":1,"dy":0}]}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.measured.worstSkyContrastVariance").value("4"));
    }
}
