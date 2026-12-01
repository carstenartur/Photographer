package com.photographer.focusstack.camera.rawframes;

import com.photographer.focusstack.analysis.service.RawDecodeBudget;
import com.photographer.focusstack.camera.service.*;
import com.photographer.focusstack.common.model.StackingJob;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JobRawFramesTest {
    final StackingJobService jobs = mock(StackingJobService.class);
    final FrameDataStore store = mock(FrameDataStore.class);
    final JobRawFrames service = new JobRawFrames(jobs, store, new RawDecodeBudget(1, 128L << 20));
    final Path original = Path.of("../canon-cr3-container/src/test/resources/raw-frames/control.cr3");

    JobRawFramesTest() {
        when(jobs.getJob("job")).thenReturn(new StackingJob("job","cam",null,null,null,null,List.of("own"),null));
        when(store.getOriginalFrame("own")).thenReturn(new FrameDataStore.OriginalFrame("control.cr3", original));
    }

    @Test void verifiesMembershipBeforeOpeningOriginal() {
        var problem = assertThrows(JobRawFrames.Problem.class, () -> service.describe("job", "foreign"));
        assertEquals(HttpStatus.NOT_FOUND, problem.status);
        verifyNoInteractions(store);
    }

    @Test void lowBudgetStillIndexesAndCopiesExactSamplesAndReleasesEveryLease() {
        var limited = new JobRawFrames(jobs, store, new RawDecodeBudget(1, 1L << 20));
        var origin = new FrameDataStore.OriginalFrame("control.cr3", original);
        assertEquals(3, limited.describe(origin).tracks().getFirst().count());
        assertFalse(limited.describe(origin).calibratedFirstFrame());
        var failed = assertThrows(JobRawFrames.Problem.class, () -> limited.preview(origin, 0, 0, 96));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, failed.status());
        limited.export(origin, 0, 1, 1, "CRX", (name, type, path) -> {
            byte[] data = java.nio.file.Files.readAllBytes(original);
            var extent = service.samples("job","own",0,1,1).getFirst();
            assertArrayEquals(java.util.Arrays.copyOfRange(data, (int) extent.offset(), (int) (extent.offset() + extent.bytes())),
                    java.nio.file.Files.readAllBytes(path));
        });
        assertEquals(1, limited.samples(origin,1,0,1).size());
    }

    @Test void indexAdmissionPrecedesFileOpen() throws Exception {
        var budget = mock(RawDecodeBudget.class);
        when(budget.acquire(anyLong(), eq(1))).thenThrow(new java.io.IOException("No admission"));
        var limited = new JobRawFrames(jobs, store, budget);
        var absent = new FrameDataStore.OriginalFrame("absent", Path.of("no-file-here.cr3"));
        var failure = assertThrows(JobRawFrames.Problem.class, () -> limited.samples(absent, 0, 0, 1));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, failure.status());
        verify(budget).acquire(1L << 20, 1);
    }

    @Test void selectedPreviewAndExportComeFromStoredOriginal() throws Exception {
        assertEquals(2, service.describe("job","own").tracks().size());
        var first = ImageIO.read(new ByteArrayInputStream(service.preview("job","own",0,0,96)));
        var last = ImageIO.read(new ByteArrayInputStream(service.preview("job","own",0,2,96)));
        assertNotEquals(first.getRGB(0,0), last.getRGB(0,0));
        assertEquals(1, service.samples("job","own",0,2,8).size());
        service.export("job","own",0,1,2,"TIFF",(name,type,path) -> {
            try (var zip = new ZipFile(path.toFile())) {
                assertEquals(2, zip.size());
                var image = ImageIO.read(zip.getInputStream(zip.getEntry("track-0-frame-000002.tif")));
                assertEquals(11000, image.getRaster().getSample(0,0,0));
            }
        });
        assertThrows(JobRawFrames.Problem.class, () -> service.export("job","own",1,0,0,"DNG",
                (name,type,path) -> fail()));
        verify(store, never()).getEntry(anyString());
    }
}
