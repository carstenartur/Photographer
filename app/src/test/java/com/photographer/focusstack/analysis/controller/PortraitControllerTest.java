package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.analysis.service.PortraitProcessor;
import com.photographer.focusstack.analysis.service.RawDecodeBudget;
import com.photographer.focusstack.analysis.service.StackFileProcessor;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.camera.service.StackingJobService;
import com.photographer.focusstack.common.model.StackingJob;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PortraitControllerTest {
    private static final String URL = "/api/v1/analysis/hyperreal-portrait";
    private final StackingJobService jobs = mock(StackingJobService.class);
    private final FrameDataStore frames = mock(FrameDataStore.class);
    private final RawDecodeBudget budget = new RawDecodeBudget(1, 200L << 20);
    private final PortraitProcessor processor = new PortraitProcessor(new StackFileProcessor(budget), budget);

    private MockMvc endpoint(PortraitProcessor service) {
        return MockMvcBuilders.standaloneSetup(new PortraitController(service, jobs, frames, new ObjectMapper())).build();
    }

    private static MockMultipartFile blank(int width) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, 120, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return new MockMultipartFile("frames", "../../portrait.png", "image/png", bytes.toByteArray());
    }

    @Test
    void validatesSourceBoundsAndOutputBeforeDecoding() throws Exception {
        var mvc = endpoint(processor);
        mvc.perform(multipart(URL)).andExpect(status().isBadRequest());
        mvc.perform(multipart(URL).file(blank(100)).param("jobId", "a")).andExpect(status().isBadRequest());
        mvc.perform(multipart(URL).file(blank(100)).param("reference", "2")).andExpect(status().isBadRequest());
        mvc.perform(multipart(URL).file(blank(100)).param("doubleSize", "true")).andExpect(status().isBadRequest());
        mvc.perform(multipart(URL).file(blank(100)).param("texture", "-1")).andExpect(status().isBadRequest());
        var tooMany = multipart(URL);
        for (int i = 0; i < 13; i++) tooMany.file(blank(100));
        mvc.perform(tooMany).andExpect(status().isBadRequest());
        verifyNoInteractions(jobs, frames);
    }

    @Test
    void validatesFocusStackOptionsAndPinsMarkerCoordinates() throws Exception {
        var mvc = endpoint(processor);
        mvc.perform(multipart(URL).file(blank(100)).param("focusStack", "true")).andExpect(status().isBadRequest());
        for (String invalid : List.of("UNKNOWN,8,9", "NOSE,3", "HAIR,3,4|HAIR,8,9", "NOSE,NaN,4")) {
            mvc.perform(multipart(URL).file(blank(100)).file(blank(100)).param("focusStack", "true")
                    .param("reference", "1").param("targets", invalid)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Supply each marker once as NAME,x,y separated by |"));
        }
        mvc.perform(multipart(URL).file(blank(100)).file(blank(100)).param("focusStack", "true")
                .param("targets", "NOSE,8,9")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Pin a reference for custom markers"));
    }

    @Test
    void rejectsUnreadableInconsistentAndFacelessInputs() throws Exception {
        var mvc = endpoint(processor);
        mvc.perform(multipart(URL).file("frames", new byte[]{1, 2, 3})).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Cannot read portrait 1. Use JPEG, PNG, BMP or supported CR3."));
        mvc.perform(multipart(URL).file(blank(100)).file(blank(101))).andExpect(status().isBadRequest());
        mvc.perform(multipart(URL).file(blank(100))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No usable single face. Choose a clear, upright, frontal reference."));
        var tiny = new RawDecodeBudget(1, 1024);
        endpoint(new PortraitProcessor(new StackFileProcessor(tiny), tiny)).perform(multipart(URL).file(blank(100)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void keepsJobOrderAndRejectsMissingOriginals() throws Exception {
        var job = mock(StackingJob.class);
        when(jobs.getJob("stored")).thenReturn(job);
        when(job.frames()).thenReturn(List.of("b", "a"));
        var first = new OriginalFrame("b", Path.of("b"));
        var second = new OriginalFrame("a", Path.of("a"));
        when(frames.getOriginalFrame("b")).thenReturn(first);
        var service = mock(PortraitProcessor.class);
        var mvc = endpoint(service);
        mvc.perform(multipart(URL).param("jobId", "stored")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
        when(frames.getOriginalFrame("a")).thenReturn(second);
        doThrow(new com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait("No face"))
                .when(service).process(anyList(), anyInt(), any(), any());
        mvc.perform(multipart(URL).param("jobId", "stored").param("reference", "2")).andExpect(status().isBadRequest());
        verify(service).process(eq(List.of(first, second)), eq(2), eq(new Settings(35, 0, 70, false)), any());
    }

    @Test
    void deliversTwoPngsAndReportThenCleansUpTemporaryFiles() throws Exception {
        var service = mock(PortraitProcessor.class);
        List<Path> paths = new ArrayList<>();
        doAnswer(call -> {
            List<OriginalFrame> inputs = call.getArgument(0);
            Path path = inputs.getFirst().path();
            paths.add(path);
            assertEquals("frame-0", path.getFileName().toString());
            var image = ImageIO.read(path.toFile());
            PortraitProcessor.Output output = call.getArgument(3);
            output.write(image, image, new PortraitProcessor.Report(1,
                    List.of(new PortraitProcessor.Frame(1, Use.REFERENCE, 9)), call.getArgument(2),
                    "RASTER", 100, 120, 0, 0, 0, 0, List.of()));
            return null;
        }).when(service).process(anyList(), anyInt(), any(), any());
        var response = endpoint(service).perform(multipart(URL).file(blank(100))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(content().contentType("application/zip"))
                .andReturn().getResponse();
        assertFalse(Files.exists(paths.getFirst().getParent()));
        try (var zip = new ZipInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            for (String name : List.of("reference.png", "portrait.png")) {
                assertEquals(name, zip.getNextEntry().getName());
                assertEquals(100, ImageIO.read(new ByteArrayInputStream(zip.readAllBytes())).getWidth());
            }
            assertEquals("report.json", zip.getNextEntry().getName());
            assertEquals(1, new ObjectMapper().readTree(zip.readAllBytes()).required("reference").asInt());
            assertNull(zip.getNextEntry());
        }
    }
}
