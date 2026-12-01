package com.photographer.focusstack.session;

import com.photographer.focusstack.capture.BracketCaptureService;
import com.photographer.focusstack.capture.ExposureRestoreException;
import com.photographer.focusstack.common.model.BracketSet;
import com.photographer.focusstack.common.model.CaptureFrame;
import com.photographer.focusstack.common.model.CaptureSession;
import com.photographer.focusstack.common.model.HdrSettings;
import com.photographer.focusstack.common.model.SessionStatus;
import com.photographer.focusstack.hdr.HdrProcessor;
import com.photographer.focusstack.hdr.MockHdrProcessor;
import com.photographer.focusstack.hdr.MockTonemapper;
import com.photographer.focusstack.hdr.Tonemapper;
import com.photographer.focusstack.storage.FileSessionStorage;
import com.photographer.focusstack.storage.SessionStorage;
import com.photographer.focusstack.video.MockVideoEncoder;
import com.photographer.focusstack.video.VideoEncoder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HdrTimelapseServiceTest {

    @TempDir
    Path tempDir;

    private BracketCaptureService captureService;
    private HdrTimelapseService service;

    /** No-op sleeper eliminates Thread.sleep delays in tests. */
    private static final HdrTimelapseService.Sleeper NO_OP_SLEEPER = ms -> { };

    @BeforeEach
    void setUp() {
        captureService = mock(BracketCaptureService.class);
        SessionStorage storage = new FileSessionStorage(tempDir);
        HdrProcessor hdrProcessor = new MockHdrProcessor();
        Tonemapper tonemapper = new MockTonemapper();
        VideoEncoder videoEncoder = new MockVideoEncoder();
        service = new HdrTimelapseService(captureService, storage, hdrProcessor, tonemapper, videoEncoder, NO_OP_SLEEPER);
    }

    @Test
    void createSession_returnsCreatedSession() {
        HdrSettings settings = HdrSettings.defaults();

        CaptureSession session = service.createSession(settings);

        assertNotNull(session.sessionId());
        assertEquals("hdr-timelapse", session.type());
        assertEquals(SessionStatus.CREATED, session.status());
    }

    @Test
    void executeSession_completesSuccessfully() {
        HdrSettings settings = new HdrSettings(null, 0, 3, 1.0, 2, false, true);
        CaptureSession session = service.createSession(settings);

        when(captureService.captureBracket(anyString(), eq(3), eq(1.0), anyInt()))
                .thenReturn(new BracketSet("bracket-1", session.sessionId(), Instant.now(),
                        List.of(new CaptureFrame("f1", session.sessionId(), "img1.jpg", "/img1.jpg",
                                Instant.now(), -1.0, 0, Map.of())), null));

        CaptureSession result = service.executeSession(session.sessionId());

        assertEquals(SessionStatus.COMPLETED, result.status());
        assertNotNull(result.completedAt());
    }

    @Test
    void executeSession_invalidState_throwsException() {
        HdrSettings settings = new HdrSettings(null, 0, 3, 1.0, 2, false, true);
        CaptureSession session = service.createSession(settings);

        when(captureService.captureBracket(anyString(), anyInt(), anyDouble(), anyInt()))
                .thenReturn(new BracketSet("bracket-1", session.sessionId(), Instant.now(),
                        List.of(new CaptureFrame("f1", session.sessionId(), "img1.jpg", "/img1.jpg",
                                Instant.now(), 0.0, 0, Map.of())), null));

        // Execute to completion first
        service.executeSession(session.sessionId());

        // Try to execute again
        assertThrows(SessionException.class, () -> service.executeSession(session.sessionId()));
    }

    @Test
    void getSession_nonExistent_throwsSessionNotFoundException() {
        assertThrows(SessionNotFoundException.class, () -> service.getSession("nonexistent"));
    }

    @Test
    void getBrackets_returnsCaptureBrackets() {
        HdrSettings settings = new HdrSettings(null, 0, 3, 1.0, 1, false, false);
        CaptureSession session = service.createSession(settings);

        when(captureService.captureBracket(anyString(), eq(3), eq(1.0), anyInt()))
                .thenReturn(new BracketSet("bracket-1", session.sessionId(), Instant.now(),
                        List.of(new CaptureFrame("f1", session.sessionId(), "img1.jpg", "/img1.jpg",
                                Instant.now(), 0.0, 0, Map.of())), null));

        service.executeSession(session.sessionId());
        List<BracketSet> brackets = service.getBrackets(session.sessionId());

        assertFalse(brackets.isEmpty());
        assertNull(brackets.getFirst().hdrResultPath());
    }

    @Test
    void placeholderProcessorNeverReadsCapturedOriginals() throws Exception {
        SessionStorage storage = mock(SessionStorage.class);
        service = new HdrTimelapseService(captureService, storage, new MockHdrProcessor(),
                new MockTonemapper(), new MockVideoEncoder(), NO_OP_SLEEPER);
        CaptureSession session = oneBracket();
        stubBracket(session, 1);

        assertEquals(SessionStatus.COMPLETED, service.executeSession(session.sessionId()).status());

        verify(storage, never()).fileSize(anyString(), anyString());
        verify(storage, never()).readFile(anyString(), anyString());
        verify(storage, never()).readFile(anyString(), anyString(), anyInt());
    }

    @Test
    void aggregateMergeLimitIsCheckedBeforeReadingAnyOriginal() throws Exception {
        SessionStorage storage = mock(SessionStorage.class);
        when(storage.fileSize(anyString(), anyString())).thenReturn(100L * 1024 * 1024);
        when(storage.readFile(anyString(), anyString())).thenThrow(new AssertionError("Unbounded original read"));
        HdrProcessor processor = mock(HdrProcessor.class);
        when(processor.name()).thenReturn("real-hdr");
        when(processor.supportsMerging()).thenReturn(true);
        service = new HdrTimelapseService(captureService, storage, processor,
                new MockTonemapper(), new MockVideoEncoder(), NO_OP_SLEEPER);
        CaptureSession session = oneBracket();
        stubBracket(session, 3);

        CaptureSession result = service.executeSession(session.sessionId());

        assertEquals(SessionStatus.FAILED, result.status());
        assertTrue(result.errorMessage().contains("256 MiB"));
        verify(storage, never()).readFile(anyString(), anyString());
        verify(storage, never()).readFile(anyString(), anyString(), anyInt());
        verify(processor, never()).merge(anyList(), anyList());
    }

    @Test
    void supportedMergeUsesSizeBoundedReadsRegardlessOfDisplayName() throws Exception {
        SessionStorage storage = mock(SessionStorage.class);
        when(storage.fileSize(anyString(), anyString())).thenReturn(2L);
        when(storage.readFile(anyString(), anyString(), eq(2))).thenReturn(new byte[]{1, 2});
        HdrProcessor processor = mock(HdrProcessor.class);
        when(processor.name()).thenReturn("not-a-mock-display-name");
        when(processor.supportsMerging()).thenReturn(true);
        when(processor.merge(anyList(), anyList())).thenReturn(new byte[]{3});
        service = new HdrTimelapseService(captureService, storage, processor,
                new MockTonemapper(), new MockVideoEncoder(), NO_OP_SLEEPER);
        CaptureSession session = oneBracket();
        stubBracket(session, 3);

        assertEquals(SessionStatus.COMPLETED, service.executeSession(session.sessionId()).status());

        verify(storage, never()).readFile(anyString(), anyString());
        verify(storage, times(3)).readFile(eq(session.sessionId()), anyString(), eq(2));
        verify(processor).merge(anyList(), eq(List.of(0.0, 0.0, 0.0)));
        assertNotNull(service.getBrackets(session.sessionId()).getFirst().hdrResultPath());
    }

    @Test
    void failedExposureRestoreRemainsVisibleWhenCancellationWasRequested() {
        CaptureSession session = oneBracket();
        when(captureService.captureBracket(anyString(), anyInt(), anyDouble(), anyInt())).thenAnswer(invocation -> {
            service.stopSession(session.sessionId());
            CancellationException cancelled = new CancellationException("Stop requested");
            cancelled.addSuppressed(new ExposureRestoreException(new IllegalStateException("synthetic mode change")));
            throw cancelled;
        });

        CaptureSession result = service.executeSession(session.sessionId());

        assertEquals(SessionStatus.FAILED, result.status());
        assertTrue(result.errorMessage().contains("exposure"));
        assertTrue(result.errorMessage().contains("restored"));
        assertFalse(result.errorMessage().contains("synthetic mode change"));
    }

    private CaptureSession oneBracket() {
        return service.createSession(new HdrSettings(null, 0, 3, 1.0, 1, false, false));
    }

    private void stubBracket(CaptureSession session, int count) {
        List<CaptureFrame> frames = java.util.stream.IntStream.range(0, count).mapToObj(index ->
                new CaptureFrame("f" + index, session.sessionId(), "img" + index + ".cr3", "/original",
                        Instant.now(), 0.0, index, Map.of())).toList();
        when(captureService.captureBracket(anyString(), anyInt(), anyDouble(), anyInt()))
                .thenReturn(new BracketSet("bounded", session.sessionId(), Instant.now(), frames, null));
    }
}
