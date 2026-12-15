package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.analysis.service.ImageJStackMerger;
import com.photographer.focusstack.analysis.service.RawDecodeBudget;
import com.photographer.focusstack.analysis.service.StackFileProcessor;
import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.app.web.exception.GlobalExceptionHandler;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.service.StackingJobService;
import com.photographer.focusstack.common.model.JobStatus;
import com.photographer.focusstack.common.model.StackingJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StackMergeControllerTest {

    @TempDir
    Path directory;

    @Test
    void buildsAndCachesAStoredStackWithAMissingLegacyFrame() throws Exception {
        var jobs = mock(StackingJobService.class);
        var store = new FrameDataStore(directory.toString(), 4096);
        store.put("first", "first.png", solid(0x000000));
        store.put("third", "third.png", solid(0xff0000));
        when(jobs.getJob("job")).thenReturn(new StackingJob("job", "camera", JobStatus.COMPLETED,
                null, null, null, List.of("first", "missing", "third"), null));
        var files = new StackFileProcessor(new RawDecodeBudget(1, 64L << 20));
        var mvc = MockMvcBuilders.standaloneSetup(new StackMergeController(new ImageJStackMerger(), files, jobs, store))
                .build();

        var output = mvc.perform(post(ApiPaths.V1 + "/analysis/merge-stored-stack/job"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string("X-Photographer-Stack-Source", "RASTER"))
                .andExpect(header().string("X-Photographer-Stack-Fusion", "PIXEL"))
                .andExpect(header().string("X-Photographer-Stack-Frame-Count", "2"))
                .andReturn().getResponse().getContentAsByteArray();

        assertEquals(0xff000000, ImageIO.read(new ByteArrayInputStream(output)).getRGB(6, 5));
        String cached = ApiPaths.V1 + "/analysis/merge-result/job";
        mvc.perform(get(cached).param("fusion", "REGIONAL")).andExpect(status().isNotFound());
        var regional = mvc.perform(post(ApiPaths.V1 + "/analysis/merge-stored-stack/job").param("fusion", "REGIONAL"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Photographer-Stack-Fusion", "REGIONAL"))
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals(0xff800000, ImageIO.read(new ByteArrayInputStream(regional)).getRGB(6, 5));
        mvc.perform(get(cached)).andExpect(content().bytes(output));
        mvc.perform(get(cached).param("fusion", "REGIONAL"))
                .andExpect(header().string("X-Photographer-Stack-Fusion", "REGIONAL"))
                .andExpect(content().bytes(regional));
        mvc.perform(get(cached).param("fusion", "ADAPTIVE")).andExpect(status().isNotFound());
        mvc.perform(post(ApiPaths.V1 + "/analysis/merge-stored-stack/job").param("fusion", "ADAPTIVE"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Photographer-Stack-Fusion", "ADAPTIVE"))
                .andExpect(header().string("X-Photographer-Stack-Adjusted", "0"))
                .andExpect(header().string("X-Photographer-Stack-Local", "0"))
                .andExpect(content().bytes(regional));
        mvc.perform(get(cached).param("fusion", "ADAPTIVE"))
                .andExpect(header().string("X-Photographer-Stack-Fusion", "ADAPTIVE"))
                .andExpect(header().string("X-Photographer-Stack-Adjusted", "0"))
                .andExpect(header().string("X-Photographer-Stack-Local", "0"))
                .andExpect(content().bytes(regional));
        mvc.perform(get(cached).param("fusion", "UNKNOWN")).andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"REGIONAL", "ADAPTIVE", "ADAPTIVE_AUTO", "ADAPTIVE_FIXED"})
    void fileUploadMergesColourAndCachesOnlyTheRequestedMethod(String method) throws Exception {
        var files = new StackFileProcessor(new RawDecodeBudget(1, 64L << 20));
        var mvc = MockMvcBuilders.standaloneSetup(new StackMergeController(new ImageJStackMerger(), files,
                mock(StackingJobService.class), new FrameDataStore(directory.toString(), 4096))).build();
        var output = mvc.perform(multipart(ApiPaths.V1 + "/analysis/merge-stack")
                        .file(new MockMultipartFile("frames", solid(0x400020)))
                        .file(new MockMultipartFile("frames", solid(0x004060)))
                        .param("fusion", method).param("jobId", "upload"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Photographer-Stack-Fusion", method))
                .andExpect(header().string("X-Photographer-Stack-Frame-Count", "2"))
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals(0xff202040, ImageIO.read(new ByteArrayInputStream(output)).getRGB(0, 0));
        String cached = ApiPaths.V1 + "/analysis/merge-result/upload";
        mvc.perform(get(cached)).andExpect(status().isNotFound());
        mvc.perform(get(cached).param("fusion", method)).andExpect(content().bytes(output));
    }

    @Test
    void uploadAndCacheReportLocalCorrectionsWithinTheAdjustedCount() throws Exception {
        var files = new StackFileProcessor(new RawDecodeBudget(1, 64L << 20));
        var mvc = MockMvcBuilders.standaloneSetup(new StackMergeController(new ImageJStackMerger(), files,
                mock(StackingJobService.class), new FrameDataStore(directory.toString(), 4096))).build();
        var request = multipart(ApiPaths.V1 + "/analysis/merge-stack");
        for (int offset : new int[]{-1, 0, 6}) {
            var image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
            if (offset >= 0) {
                var random = new java.util.Random(493);
                for (int y = 42; y < 86; y++) {
                    for (int x = 42; x < 86; x++) image.setRGB(x + offset, y, random.nextInt());
                }
            }
            request.file(new MockMultipartFile("frames", png(image)));
        }
        var result = mvc.perform(request.param("fusion", "ADAPTIVE").param("jobId", "macro"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Photographer-Stack-Adjusted", "1"))
                .andExpect(header().string("X-Photographer-Stack-Local", "1"))
                .andReturn().getResponse().getContentAsByteArray();
        mvc.perform(get(ApiPaths.V1 + "/analysis/merge-result/macro").param("fusion", "ADAPTIVE"))
                .andExpect(header().string("X-Photographer-Stack-Adjusted", "1"))
                .andExpect(header().string("X-Photographer-Stack-Local", "1"))
                .andExpect(content().bytes(result));
    }

    @Test
    void selectedUploadsAndStoredJobsReportOriginalIndicesAndIsolateRegionCaches() throws Exception {
        var jobs = mock(StackingJobService.class);
        var store = new FrameDataStore(directory.toString(), 4096);
        var ids = List.of("blank", "left", "right");
        var upload = multipart(ApiPaths.V1 + "/analysis/merge-stack");
        for (int i = 0; i < ids.size(); i++) {
            var image = new BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 32; x++) {
                    if (x / 16 == i - 1 && x % 2 == 0) image.setRGB(x, y, 0xffffff);
                }
            }
            byte[] data = png(image);
            store.put(ids.get(i), ids.get(i) + ".png", data);
            upload.file(new MockMultipartFile("frames", data));
        }
        when(jobs.getJob("areas")).thenReturn(new StackingJob("areas", "camera", JobStatus.COMPLETED,
                null, null, null, ids, null));
        var files = new StackFileProcessor(new RawDecodeBudget(2, 64L << 20));
        var mvc = MockMvcBuilders.standaloneSetup(new StackMergeController(new ImageJStackMerger(), files, jobs, store))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(post(ApiPaths.V1 + "/analysis/merge-stored-stack/areas").param("sml", "2,1,2"))
                .andExpect(status().isBadRequest());
        var output = mvc.perform(upload.param("fusion", "ADAPTIVE_FIXED").param("jobId", "areas")
                        .param("sml", "2,1,0"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Photographer-Stack-Selection", "REDUCED"))
                .andExpect(header().string("X-Photographer-Stack-Indices", "1"))
                .andExpect(header().string("X-Photographer-Stack-Frame-Count", "1"))
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals(0xffffffff, ImageIO.read(new ByteArrayInputStream(output)).getRGB(4, 5));
        String key = ApiPaths.V1 + "/analysis/merge-result/areas";
        mvc.perform(get(key).param("fusion", "ADAPTIVE_FIXED")).andExpect(status().isNotFound());
        mvc.perform(get(key).param("fusion", "ADAPTIVE_FIXED").param("sml", "2,1,1"))
                .andExpect(status().isNotFound());
        mvc.perform(get(key).param("fusion", "ADAPTIVE_FIXED").param("sml", "2,1,0"))
                .andExpect(content().bytes(output));
        mvc.perform(post(ApiPaths.V1 + "/analysis/merge-stored-stack/areas").param("sml", "2,1,0,1"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Photographer-Stack-Indices", "1,2"));
        mvc.perform(get(key).param("sml", "2,1,1,0"))
                .andExpect(header().string("X-Photographer-Stack-Frame-Count", "2"));
        mvc.perform(get(key)).andExpect(status().isNotFound());
    }

    private static byte[] solid(int rgb) throws Exception {
        var image = new BufferedImage(13, 11, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, rgb);
            }
        }
        return png(image);
    }

    private static byte[] png(BufferedImage image) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
