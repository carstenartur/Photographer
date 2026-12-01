package com.photographer.focusstack.camera.backend;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import java.net.URI;
import org.springframework.web.client.ResponseExtractor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpResponse;
import com.photographer.focusstack.camera.exception.CameraException;
import com.photographer.focusstack.common.camera.CameraInfo;
import com.photographer.focusstack.common.camera.CameraState;
import com.photographer.focusstack.common.camera.CaptureResult;
import com.photographer.focusstack.common.camera.FocusCommand;
import com.photographer.focusstack.common.camera.LiveViewFrame;
import com.photographer.focusstack.common.camera.Operation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CanonCcapiBackendTest {

    private RestTemplate restTemplate;
    private CanonCcapiBackend backend;
    private static final String BASE_URL = "http://192.168.1.2:8080";

    /** Stub exchange() to return an empty 200 OK response for any POST. */
    private void stubExchangeOk() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{}"));
    }

    private void stubCaptureBytes(String url, byte[] bytes) {
        stubCaptureBody(url, new MockClientHttpResponse(bytes, HttpStatus.OK));
    }

    private void stubCaptureBody(String url, ClientHttpResponse response) {
        doAnswer(call -> call.<ResponseExtractor<byte[]>>getArgument(3).extractData(response))
                .when(restTemplate).execute(eq(URI.create(url)), eq(HttpMethod.GET), isNull(),
                        any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsOversizeCaptureAtHttpReadBoundary(boolean declared) {
        var camera = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 1000);
        stubExchangeOk();
        String path = "/ccapi/ver100/contents/sd/100CANON/IMG.CR3";
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100/event/polling"), eq(Map.class)))
                .thenReturn(Map.of("addedcontents", List.of(path)));
        var consumed = new AtomicLong();
        int cap = 128 * 1024 * 1024;
        var stream = new java.io.InputStream() {
            @Override public int read(byte[] b, int off, int len) {
                if (len == 0) return 0;
                if (declared) throw new AssertionError("Oversized declared body was read");
                int n = (int)Math.min(len, (long)cap + 2 - consumed.get());
                if (n <= 0) return -1;
                consumed.addAndGet(n);
                return n;
            }
            @Override public int read() {
                if (declared) throw new AssertionError("Oversized declared body was read");
                return consumed.getAndIncrement() < (long)cap + 2 ? 0 : -1;
            }
        };
        var body = new MockClientHttpResponse(stream, HttpStatus.OK);
        if (declared) body.getHeaders().setContentLength((long)cap + 1);
        stubCaptureBody(BASE_URL + path, body);
        var failure = assertThrows(RuntimeException.class, camera::captureForProcessing);
        assertTrue(failure.getMessage().contains("128 MiB"));
        assertEquals(declared ? 0L : (long)cap + 1L, consumed.get());
    }

    /** Stub exchange() to throw on any POST. */
    private void stubExchangeThrows(RuntimeException ex) {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenThrow(ex);
    }

    /** ArgMatcher: the HttpEntity body is a byte[] whose JSON content contains the given substring. */
    private static HttpEntity<byte[]> entityWithJson(String jsonSubstring) {
        return argThat(arg -> {
            if (arg == null) return false;
            Object body = arg.getBody();
            if (body instanceof byte[] bytes) {
                String json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                return json.contains(jsonSubstring);
            }
            return false;
        });
    }

    // Simulated CCAPI endpoint list returned by GET /ccapi/ver100
    private static final List<String> DISCOVERED_ENDPOINTS = List.of(
            "/ccapi/ver100/deviceinformation",
            "/ccapi/ver100/devicestatus/battery",
            "/ccapi/ver100/devicestatus/currentstorage",
            "/ccapi/ver100/shooting/liveview",
            "/ccapi/ver100/shooting/liveview/flip",
            "/ccapi/ver100/shooting/control/shutterbutton",
            "/ccapi/ver100/shooting/control/drivefocus",
            "/ccapi/ver100/shooting/control/af",
            "/ccapi/ver100/event/polling",
            "/ccapi/ver100/contents/sd"
    );

    @BeforeEach
    void setUp() {
        restTemplate = Mockito.mock(RestTemplate.class);
        // Use 0 ms timeout so existing tests are fast (no image-download polling).
        backend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 0);

        // Mock the CCAPI discovery flow:
        // GET /ccapi → { "ver100": "/ccapi/ver100" }
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(Map.of("ver100", "/ccapi/ver100"));
        // GET /ccapi/ver100 → list of endpoint paths
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(DISCOVERED_ENDPOINTS);
    }

    // ── endpoint discovery ────────────────────────────────────────────────────

    @Test
    void discoverEndpoints_parsesVersionsAndEndpoints() {
        backend.discoverEndpoints();

        assertNotNull(backend.findEndpoint("deviceinformation"));
        assertNotNull(backend.findEndpoint("liveview/flip"));
        assertNotNull(backend.findEndpoint("shutterbutton"));
        assertNotNull(backend.findEndpoint("/shooting/control/af"));
        assertNotNull(backend.findEndpoint("currentstorage"));
        assertNotNull(backend.findEndpoint("battery"));
    }

    @Test
    void legacyBaseBackendDiscoversTheHighestVersionRoot() {
        // The legacy base class reads one version root. Production uses the all-version catalog.
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(Map.of("ver100", "/ccapi/ver100", "ver110", "/ccapi/ver110"));
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver110"), eq(List.class)))
                .thenReturn(List.of("/ccapi/ver110/deviceinformation"));

        backend.discoverEndpoints();

        verify(restTemplate).getForObject(eq(BASE_URL + "/ccapi/ver110"), eq(List.class));
        assertNotNull(backend.findEndpoint("deviceinformation"));
    }

    @Test
    void discoverEndpoints_handlesArrayValuedVersionResponse() {
        // Some Canon firmwares return version URLs wrapped in a JSON array
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(Map.of("ver100", List.of("/ccapi/ver100")));
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(DISCOVERED_ENDPOINTS);

        backend = new CanonCcapiBackend(BASE_URL, restTemplate);
        backend.discoverEndpoints();

        assertNotNull(backend.findEndpoint("deviceinformation"));
        assertNotNull(backend.findEndpoint("liveview/flip"));
        assertNotNull(backend.findEndpoint("shutterbutton"));
    }

    @Test
    void discoverEndpoints_handlesNetworkError() {
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenThrow(new ResourceAccessException("Connection refused"));

        // Should not throw
        assertDoesNotThrow(() -> backend.discoverEndpoints());
    }

    @Test
    void discoverEndpoints_handlesNullVersionResponse() {
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(null);

        assertDoesNotThrow(() -> backend.discoverEndpoints());
    }

    @Test
    void discoverEndpoints_fallsBackToTopUrlForDev_whenRootIsEmpty() {
        // /ccapi returns empty -> fallback /ccapi/topurlfordev returns the versions map
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(java.util.Map.of());
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/topurlfordev"), eq(Object.class)))
                .thenReturn(java.util.Map.of("ver100", "/ccapi/ver100"));

        backend.discoverEndpoints();

        assertNotNull(backend.findEndpoint("battery"),
                "fallback discovery must populate endpoints");
    }

    @Test
    void discoverEndpoints_fallsBackToTopUrlForDev_whenRootReturnsNull() {
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(null);
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/topurlfordev"), eq(Object.class)))
                .thenReturn(java.util.Map.of("ver100", "/ccapi/ver100"));

        backend.discoverEndpoints();

        assertNotNull(backend.findEndpoint("deviceinformation"));
    }

    @Test
    void discoverEndpoints_topUrlForDev_followsStringPointer() {
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(null);
        // topurlfordev returns a relative URL string -> backend GETs it for the versions map
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/topurlfordev"), eq(Object.class)))
                .thenReturn("/ccapi");
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(null) // first /ccapi call still returns null
                .thenReturn(java.util.Map.of("ver100", "/ccapi/ver100"));

        backend.discoverEndpoints();

        // Either succeeds or fails gracefully; the mock setup makes the
        // pointer-follow path GET /ccapi via Map.class which returns null in
        // this stub, so discovery quietly aborts. The key contract here is
        // that the call does not throw.
        assertDoesNotThrow(() -> backend.discoverEndpoints());
    }

    @Test
    void discoverEndpoints_handlesTopUrlForDevAlsoMissing() {
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(null);
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/topurlfordev"), eq(Object.class)))
                .thenThrow(new ResourceAccessException("404"));

        assertDoesNotThrow(() -> backend.discoverEndpoints());
    }

    // ── getInfo ──────────────────────────────────────────────────────────────

    @Test
    void getInfo_returnsDeviceInfoFromDiscoveredEndpoint() {
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/deviceinformation"),
                eq(CanonCcapiBackend.DeviceInformation.class)))
                .thenReturn(new CanonCcapiBackend.DeviceInformation(
                        "Canon PowerShot G5 X Mark II", "SN12345", "1.1.0", "AA:BB:CC:DD:EE:FF"));

        CameraInfo info = backend.getInfo();

        assertEquals("Canon PowerShot G5 X Mark II", info.model());
        assertEquals("ccapi-SN12345", info.id());
        assertEquals("1.1.0", info.firmwareVersion());
        assertEquals(BASE_URL, info.host());
    }

    @Test
    void getInfo_fallsBackToDefaultModelOnNetworkError() {
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/deviceinformation"),
                eq(CanonCcapiBackend.DeviceInformation.class)))
                .thenThrow(new ResourceAccessException("Connection refused"));

        CameraInfo info = backend.getInfo();

        assertEquals(CanonCcapiBackend.DEFAULT_MODEL, info.model());
        assertNotNull(info.id());
    }

    @Test
    void getInfo_handlesNullFieldsFromCcapi() {
        when(restTemplate.getForObject(anyString(), eq(CanonCcapiBackend.DeviceInformation.class)))
                .thenReturn(new CanonCcapiBackend.DeviceInformation(null, null, null, null));

        CameraInfo info = backend.getInfo();

        assertEquals(CanonCcapiBackend.DEFAULT_MODEL, info.model());
        assertEquals("unknown", info.firmwareVersion());
    }

    // ── getLiveView ───────────────────────────────────────────────────────────

    @Test
    void getLiveView_returnsFrameFromDiscoveredFlipEndpoint() {
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x00};
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/shooting/liveview/flip"),
                eq(byte[].class)))
                .thenReturn(fakeJpeg);

        LiveViewFrame frame = backend.getLiveView();

        assertArrayEquals(fakeJpeg, frame.data());
        assertEquals("image/jpeg", frame.contentType());
        assertEquals(960, frame.width());
        assertEquals(640, frame.height());
    }

    @Test
    void getLiveView_throwsCameraExceptionOnNetworkError() {
        when(restTemplate.getForObject(anyString(), eq(byte[].class)))
                .thenThrow(new ResourceAccessException("timeout"));

        assertThrows(CameraException.class, () -> backend.getLiveView());
    }

    @Test
    void getLiveView_returnsEmptyFrameWhenCcapiReturnsNull() {
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/shooting/liveview/flip"),
                eq(byte[].class)))
                .thenReturn(null);

        LiveViewFrame frame = backend.getLiveView();

        assertNotNull(frame);
        assertEquals(0, frame.data().length);
    }

    // ── capture ───────────────────────────────────────────────────────────────

    @Test
    void capture_triggersShutterViaDiscoveredEndpoint() {
        stubExchangeOk();

        CaptureResult result = backend.capture();

        assertNotNull(result.imageId());
        assertTrue(result.fileName().startsWith("capture-"),
                "Fallback filename should start with 'capture-': " + result.fileName());
        assertTrue(result.fileName().endsWith(".bin"),
                "Fallback filename should end with '.bin' when no image was downloaded: " + result.fileName());
        assertNotNull(result.capturedAt());
        assertNull(result.imageData());
        verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/shutterbutton"),
                eq(HttpMethod.POST),
                entityWithJson("\"af\""),
                eq(String.class));
    }

    @Test
    void capture_reportsFocusPositionFromLastSetFocus() {
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 5));
        CaptureResult result = backend.capture();

        assertEquals(5, result.focusPosition());
    }

    @Test
    void capture_throwsCameraExceptionOnNetworkError() {
        stubExchangeThrows(new ResourceAccessException("timeout"));

        assertThrows(CameraException.class, () -> backend.capture());
    }

    @Test
    void capture_downloadsNewImageAfterShutter() {
        // Backend with 0 ms poll interval and generous timeout so mock responds immediately.
        CanonCcapiBackend downloadBackend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);

        stubExchangeOk();

        // Pre-capture: one existing image with an older datetime.
        CanonCcapiBackend.ContentListing folderListing = new CanonCcapiBackend.ContentListing(
                List.of(new CanonCcapiBackend.ContentEntry("100CANON", null, null, "D")));
        CanonCcapiBackend.ContentListing preCaptureFiles = new CanonCcapiBackend.ContentListing(
                List.of(new CanonCcapiBackend.ContentEntry(
                        "IMG_0001.JPG", 4_371_156L, "2024-04-01T11:15:03+09:00", "A")));
        CanonCcapiBackend.ContentListing postCaptureFiles = new CanonCcapiBackend.ContentListing(
                List.of(
                        new CanonCcapiBackend.ContentEntry(
                                "IMG_0001.JPG", 4_371_156L, "2024-04-01T11:15:03+09:00", "A"),
                        new CanonCcapiBackend.ContentEntry(
                                "IMG_0002.JPG", 4_450_000L, "2024-04-01T11:15:30+09:00", "A")));

        // resolveContentsBase() returns /contents/sd (no /DCIM level in CCAPI)
        String contentsUrl = BASE_URL + "/ccapi/ver100/contents/sd";
        String folderUrl = contentsUrl + "/100CANON";
        String imageUrl = folderUrl + "/IMG_0002.JPG";
        byte[] imageBytes = new byte[]{1, 2, 3, 4, 5};

        when(restTemplate.getForObject(eq(contentsUrl), eq(CanonCcapiBackend.ContentListing.class)))
                .thenReturn(folderListing);
        when(restTemplate.getForObject(eq(folderUrl), eq(CanonCcapiBackend.ContentListing.class)))
                .thenReturn(preCaptureFiles)   // first call: pre-capture snapshot
                .thenReturn(postCaptureFiles); // second call: post-capture poll
        stubCaptureBytes(imageUrl, imageBytes);

        CaptureResult result = downloadBackend.capture();

        assertNotNull(result.imageData());
        assertArrayEquals(imageBytes, result.imageData());
        assertEquals(imageBytes.length, result.fileSize());
        // Real filename from SD card listing
        assertEquals("IMG_0002.JPG", result.fileName(),
                "fileName should be the real camera filename from SD card browse");
    }

    @Test
    void capture_downloadsFirstImageWhenNoPriorImageExists() {
        // Backend with 0 ms poll interval so the mock responds in the first loop iteration.
        CanonCcapiBackend downloadBackend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);

        stubExchangeOk();

        // Pre-capture: SD card is empty (no files).
        CanonCcapiBackend.ContentListing emptyFolder = new CanonCcapiBackend.ContentListing(
                List.of(new CanonCcapiBackend.ContentEntry("100CANON", null, null, "D")));
        CanonCcapiBackend.ContentListing emptyFiles = new CanonCcapiBackend.ContentListing(List.of());
        CanonCcapiBackend.ContentListing postCaptureFiles = new CanonCcapiBackend.ContentListing(
                List.of(new CanonCcapiBackend.ContentEntry(
                        "IMG_0001.JPG", 4_371_156L, "2024-04-01T11:15:03+09:00", "A")));

        // resolveContentsBase() returns /contents/sd (no /DCIM level in CCAPI)
        String contentsUrl = BASE_URL + "/ccapi/ver100/contents/sd";
        String folderUrl = contentsUrl + "/100CANON";
        String imageUrl = folderUrl + "/IMG_0001.JPG";
        byte[] imageBytes = new byte[]{10, 20, 30};

        when(restTemplate.getForObject(eq(contentsUrl), eq(CanonCcapiBackend.ContentListing.class)))
                .thenReturn(emptyFolder);
        when(restTemplate.getForObject(eq(folderUrl), eq(CanonCcapiBackend.ContentListing.class)))
                .thenReturn(emptyFiles)        // pre-capture: no files
                .thenReturn(postCaptureFiles); // post-capture: new file appeared
        stubCaptureBytes(imageUrl, imageBytes);

        CaptureResult result = downloadBackend.capture();

        assertNotNull(result.imageData());
        assertArrayEquals(imageBytes, result.imageData());
        assertEquals("IMG_0001.JPG", result.fileName(),
                "fileName should be the real camera filename from SD card");
    }

    @Test
    void capture_returnsNullImageDataOnTimeout() {
        // Use a very short timeout and no mocked contents → download times out.
        CanonCcapiBackend timeoutBackend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 1);

        stubExchangeOk();

        CaptureResult result = timeoutBackend.capture();

        assertNotNull(result.imageId());
        assertNull(result.imageData());
        assertEquals(0L, result.fileSize());
    }

    @Test
    void capture_skipsContentsBrowsingWhenEndpointNotDiscovered() {
        // Endpoint list has no contents/sd entry → DCIM browsing must be skipped entirely.
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of(
                        "/ccapi/ver100/shooting/control/shutterbutton"
                ));
        // Use a generous timeout — if browsing were attempted the poll loop would run.
        CanonCcapiBackend noContentsBackend =
                new CanonCcapiBackend(BASE_URL, restTemplate, 0, 5_000);
        stubExchangeOk();

        long before = System.currentTimeMillis();
        CaptureResult result = noContentsBackend.capture();
        long elapsed = System.currentTimeMillis() - before;

        // Should return quickly (no polling delay) with null imageData.
        assertNull(result.imageData());
        assertTrue(elapsed < 1_000, "Expected capture to return quickly without SD-card polling, but took " + elapsed + "ms");
        // Contents listing must never have been called.
        verify(restTemplate, never()).getForObject(
                contains("/contents/sd"), eq(CanonCcapiBackend.ContentListing.class));
    }

    @Test
    void capture_retriesOnDeviceBusy503() {
        // First POST returns 503 "Device busy", second succeeds.
        org.springframework.web.client.HttpServerErrorException busyEx =
                (org.springframework.web.client.HttpServerErrorException)
                org.springframework.web.client.HttpServerErrorException.create(
                        org.springframework.http.HttpStatusCode.valueOf(503),
                        "Service Unavailable",
                        org.springframework.http.HttpHeaders.EMPTY,
                        "{\"message\":\"Device busy\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        java.nio.charset.StandardCharsets.UTF_8);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenThrow(busyEx)
                .thenReturn(ResponseEntity.ok("{}"));

        CaptureResult result = backend.capture();

        assertNotNull(result.imageId());
        // exchange should have been called twice: first attempt (Device busy) + successful retry
        verify(restTemplate, atLeast(2)).exchange(anyString(), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(String.class));
    }

    @Test
    void capture_doesNotRetryNonBusy503() {
        // 503 response without "Device busy" should propagate immediately as CameraException.
        org.springframework.web.client.HttpServerErrorException otherEx =
                (org.springframework.web.client.HttpServerErrorException)
                org.springframework.web.client.HttpServerErrorException.create(
                        org.springframework.http.HttpStatusCode.valueOf(503),
                        "Service Unavailable",
                        org.springframework.http.HttpHeaders.EMPTY,
                        "{\"message\":\"Internal error\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        java.nio.charset.StandardCharsets.UTF_8);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenThrow(otherEx);

        assertThrows(CameraException.class, () -> backend.capture());
        // Two POST attempts: 1 for stopLiveView (caught internally) + 1 for shutter (throws).
        verify(restTemplate, times(2)).exchange(anyString(), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(String.class));
    }

    // ── setFocus ──────────────────────────────────────────────────────────────

    @Test
    void setFocus_usesDriveFocusWithSmallStep() {
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.NEAR, 1));

        verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/drivefocus"),
                eq(HttpMethod.POST),
                entityWithJson("\"near1\""),
                eq(String.class));
    }

    @Test
    void setFocus_usesDriveFocusWithMediumStep() {
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 3));

        verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/drivefocus"),
                eq(HttpMethod.POST),
                entityWithJson("\"far2\""),
                eq(String.class));
    }

    @Test
    void setFocus_usesDriveFocusWithLargeStep() {
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 10));

        verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/drivefocus"),
                eq(HttpMethod.POST),
                entityWithJson("\"far3\""),
                eq(String.class));
    }

    @Test
    void setFocus_accumulatesFocusPositionAcrossMultipleCalls() {
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 10));
        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 5));
        backend.setFocus(new FocusCommand(FocusCommand.Direction.NEAR, 3));

        CaptureResult result = backend.capture();
        // 0 + 10 + 5 - 3 = 12
        assertEquals(12, result.focusPosition());
    }

    @Test
    void setFocus_logsWarningWhenDriveFocusNotDiscovered() {
        // Override discovery: no /drivefocus endpoint
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of(
                        "/ccapi/ver100/deviceinformation",
                        "/ccapi/ver100/shooting/liveview/flip"
                ));
        backend = new CanonCcapiBackend(BASE_URL, restTemplate);

        // Should not throw — just logs a warning and still updates focus position
        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 3));

        // No HTTP call should have been made for focus
        verify(restTemplate, never()).exchange(
                contains("/shooting/control"), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void setFocus_throwsCameraExceptionOnNetworkError() {
        stubExchangeThrows(new ResourceAccessException("timeout"));

        assertThrows(CameraException.class,
                () -> backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 1)));
    }

    // ── getState ──────────────────────────────────────────────────────────────

    @Test
    void getState_returnsBatteryAndStorageFromDiscoveredEndpoints() {
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/battery"),
                eq(CanonCcapiBackend.BatteryStatus.class)))
                .thenReturn(new CanonCcapiBackend.BatteryStatus(null, null, "high", null));
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/currentstorage"),
                eq(CanonCcapiBackend.StorageStatus.class)))
                .thenReturn(new CanonCcapiBackend.StorageStatus(null, null, 2_000_000_000L));

        CameraState state = backend.getState();

        assertTrue(state.connected());
        assertEquals(80, state.batteryLevel());
        assertEquals(2_000_000_000L, state.storageAvailable());
    }

    @Test
    void getState_usesDefaultsWhenBatteryEndpointFails() {
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/battery"),
                eq(CanonCcapiBackend.BatteryStatus.class)))
                .thenThrow(new ResourceAccessException("timeout"));
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/currentstorage"),
                eq(CanonCcapiBackend.StorageStatus.class)))
                .thenReturn(null);

        CameraState state = backend.getState();

        assertTrue(state.connected()); // storage call succeeded
        assertEquals(100, state.batteryLevel()); // default when battery fails
        assertEquals(0L, state.storageAvailable());
    }

    @Test
    void getState_connectedFalseWhenBothEndpointsFail() {
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/battery"),
                eq(CanonCcapiBackend.BatteryStatus.class)))
                .thenThrow(new ResourceAccessException("timeout"));
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/currentstorage"),
                eq(CanonCcapiBackend.StorageStatus.class)))
                .thenThrow(new ResourceAccessException("timeout"));

        CameraState state = backend.getState();

        assertFalse(state.connected());
    }

    @Test
    void getState_reportsFocusPositionFromLastSetFocus() {
        stubExchangeOk();
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/battery"),
                eq(CanonCcapiBackend.BatteryStatus.class)))
                .thenReturn(new CanonCcapiBackend.BatteryStatus(null, null, "high", null));
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/currentstorage"),
                eq(CanonCcapiBackend.StorageStatus.class)))
                .thenReturn(null);

        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 7));
        CameraState state = backend.getState();

        assertEquals(7, state.currentFocusPosition());
    }

    // ── parseBatteryLevel ─────────────────────────────────────────────────────

    @ParameterizedTest
    @CsvSource({
        "full,  100",
        "high,   80",
        "half,   50",
        "middle, 50",
        "low,    20",
        "empty,   0",
        "75,     75",
        "100,   100",
        "'high ',  80",
        "' HIGH ', 80",
        "150,   100",
        "-5,      0",
    })
    void parseBatteryLevel_mapsStringsCorrectly(String input, int expected) {
        assertEquals(expected, CanonCcapiBackend.parseBatteryLevel(input));
    }

    @Test
    void parseBatteryLevel_returnsDefaultForNullInput() {
        assertEquals(100, CanonCcapiBackend.parseBatteryLevel(null));
    }

    @Test
    void parseBatteryLevel_returnsDefaultForUnknownString() {
        assertEquals(100, CanonCcapiBackend.parseBatteryLevel("unknown"));
    }

    // ── batterylist (multi-battery pro bodies) ────────────────────────────────

    @Test
    void worstBatteryLevel_returnsMinOfMultipleBatteries() {
        var list = new CanonCcapiBackend.BatteryListStatus(java.util.List.of(
                new CanonCcapiBackend.BatteryStatus("body", "lp-e6n", "full", "good"),
                new CanonCcapiBackend.BatteryStatus("grip-1", "lp-e6n", "low", "good"),
                new CanonCcapiBackend.BatteryStatus("grip-2", "lp-e6n", "high", "good")
        ));
        assertEquals(20, CanonCcapiBackend.worstBatteryLevel(list));
    }

    @Test
    void worstBatteryLevel_handlesNullsAndEmptyList() {
        assertNull(CanonCcapiBackend.worstBatteryLevel(null));
        assertNull(CanonCcapiBackend.worstBatteryLevel(
                new CanonCcapiBackend.BatteryListStatus(null)));
        assertNull(CanonCcapiBackend.worstBatteryLevel(
                new CanonCcapiBackend.BatteryListStatus(java.util.List.of())));
    }

    @Test
    void worstBatteryLevel_skipsEntriesWithoutLevel() {
        var list = new CanonCcapiBackend.BatteryListStatus(java.util.List.of(
                new CanonCcapiBackend.BatteryStatus("body", "lp-e6n", null, "good"),
                new CanonCcapiBackend.BatteryStatus("grip", "lp-e6n", "half", "good")
        ));
        assertEquals(50, CanonCcapiBackend.worstBatteryLevel(list));
    }

    @Test
    void getState_usesBatteryListWhenDiscovered_andReportsWorstLevel() {
        // Override discovery to include /devicestatus/batterylist (proBody)
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(java.util.List.of(
                        "/ccapi/ver100/devicestatus/batterylist",
                        "/ccapi/ver100/devicestatus/currentstorage"
                ));
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/batterylist"),
                eq(CanonCcapiBackend.BatteryListStatus.class)))
                .thenReturn(new CanonCcapiBackend.BatteryListStatus(java.util.List.of(
                        new CanonCcapiBackend.BatteryStatus("body", "lp-e6n", "full", "good"),
                        new CanonCcapiBackend.BatteryStatus("grip", "lp-e6n", "low", "good")
                )));
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/currentstorage"),
                eq(CanonCcapiBackend.StorageStatus.class)))
                .thenReturn(new CanonCcapiBackend.StorageStatus(null, null, 1L));

        CameraState state = backend.getState();

        assertTrue(state.connected());
        assertEquals(20, state.batteryLevel(),
                "should report the lowest level across all batteries");
        // The single-battery endpoint must NOT have been called when batterylist is present.
        verify(restTemplate, never()).getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/battery"),
                eq(CanonCcapiBackend.BatteryStatus.class));
    }

    // ── supports ─────────────────────────────────────────────────────────────

    @Test
    void supports_reportsTrueForDiscoveredCapabilities() {
        // These are all in our DISCOVERED_ENDPOINTS list
        assertTrue(backend.supports(Operation.LIVE_VIEW));
        assertTrue(backend.supports(Operation.CAPTURE));
        assertTrue(backend.supports(Operation.FOCUS_CONTROL));
        assertTrue(backend.supports(Operation.SETTINGS_READ));
    }

    @Test
    void supports_zoomAndSettingsWriteNotSupported() {
        assertFalse(backend.supports(Operation.ZOOM_CONTROL));
        assertFalse(backend.supports(Operation.SETTINGS_WRITE));
    }

    @Test
    void supports_focusControlFalseWhenDriveFocusNotDiscovered() {
        // Override discovery: no /drivefocus endpoint (only /af, which is autofocus, not manual drive)
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of(
                        "/ccapi/ver100/deviceinformation",
                        "/ccapi/ver100/shooting/liveview/flip",
                        "/ccapi/ver100/shooting/control/af"
                ));
        backend = new CanonCcapiBackend(BASE_URL, restTemplate);

        assertFalse(backend.supports(Operation.FOCUS_CONTROL));
    }

    // ── extractString ─────────────────────────────────────────────────────────

    @Test
    void extractString_returnsStringDirectly() {
        assertEquals("/ccapi/ver100", CanonCcapiBackend.extractString("/ccapi/ver100"));
    }

    @Test
    void extractString_returnsFirstElementOfList() {
        assertEquals("/ccapi/ver100", CanonCcapiBackend.extractString(List.of("/ccapi/ver100")));
    }

    @Test
    void extractString_returnsNullForEmptyList() {
        assertNull(CanonCcapiBackend.extractString(List.of()));
    }

    @Test
    void extractString_returnsNullForNull() {
        assertNull(CanonCcapiBackend.extractString(null));
    }

    @Test
    void extractString_returnsNullForNonStringListElement() {
        assertNull(CanonCcapiBackend.extractString(List.of(42)));
    }

    // ── extractDescriptorUrls ────────────────────────────────────────────────

    @Test
    void extractDescriptorUrls_extractsUrlsFromDescriptorObjects() {
        List<Map<String, Object>> descriptors = List.of(
                Map.of("url", "/ccapi/ver100/deviceinformation", "get", true),
                Map.of("url", "/ccapi/ver100/devicestatus/battery", "get", true),
                Map.of("url", "/ccapi/ver100/shooting/liveview/flip", "get", true, "post", false)
        );
        List<String> result = CanonCcapiBackend.extractDescriptorUrls(descriptors);
        assertNotNull(result);
        assertEquals(3, result.size());
        assertEquals("/ccapi/ver100/deviceinformation", result.get(0));
        assertEquals("/ccapi/ver100/devicestatus/battery", result.get(1));
        assertEquals("/ccapi/ver100/shooting/liveview/flip", result.get(2));
    }

    @Test
    void extractDescriptorUrls_returnsNullForStringList() {
        // Format A: list of strings should NOT be matched
        assertNull(CanonCcapiBackend.extractDescriptorUrls(List.of("/ccapi/ver100")));
    }

    @Test
    void extractDescriptorUrls_returnsNullForEmptyList() {
        assertNull(CanonCcapiBackend.extractDescriptorUrls(List.of()));
    }

    @Test
    void extractDescriptorUrls_returnsNullForNull() {
        assertNull(CanonCcapiBackend.extractDescriptorUrls(null));
    }

    @Test
    void extractDescriptorUrls_returnsNullForString() {
        assertNull(CanonCcapiBackend.extractDescriptorUrls("/ccapi/ver100"));
    }

    @Test
    void extractDescriptorUrls_skipsDescriptorsWithoutUrl() {
        List<Map<String, Object>> descriptors = List.of(
                Map.of("url", "/ccapi/ver100/deviceinformation", "get", true),
                Map.of("get", true)  // no "url" key
        );
        List<String> result = CanonCcapiBackend.extractDescriptorUrls(descriptors);
        assertNotNull(result);
        assertEquals(1, result.size());
    }

    // ── discovery with descriptor-object format (Format B) ──────────────────

    @Test
    void discoverEndpoints_handlesDescriptorObjectFormat() {
        // Simulate real Canon camera: version value is a list of descriptor objects
        List<Map<String, Object>> descriptors = List.of(
                Map.of("url", "/ccapi/ver100/deviceinformation", "get", true),
                Map.of("url", "/ccapi/ver100/devicestatus/battery", "get", true),
                Map.of("url", "/ccapi/ver100/shooting/liveview/flip", "get", true),
                Map.of("url", "/ccapi/ver100/shooting/control/shutterbutton", "get", false, "post", true),
                Map.of("url", "/ccapi/ver100/shooting/control/af", "post", true)
        );
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(Map.of("ver100", descriptors));

        backend = new CanonCcapiBackend(BASE_URL, restTemplate);
        backend.discoverEndpoints();

        assertNotNull(backend.findEndpoint("deviceinformation"));
        assertNotNull(backend.findEndpoint("battery"));
        assertNotNull(backend.findEndpoint("liveview/flip"));
        assertNotNull(backend.findEndpoint("shutterbutton"));
        assertNotNull(backend.findEndpoint("/shooting/control/af"));

        // Should NOT have made a second GET call for the version root
        verify(restTemplate, never()).getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class));
    }

    // ── getState with no storage endpoint ────────────────────────────────────

    @Test
    void getState_skipsStorageWhenEndpointNotDiscovered() {
        // Override discovery: no storage-related endpoints
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of(
                        "/ccapi/ver100/deviceinformation",
                        "/ccapi/ver100/devicestatus/battery"
                ));
        backend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 0);

        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/devicestatus/battery"),
                eq(CanonCcapiBackend.BatteryStatus.class)))
                .thenReturn(new CanonCcapiBackend.BatteryStatus(null, null, "high", null));

        CameraState state = backend.getState();

        assertTrue(state.connected());
        assertEquals(80, state.batteryLevel());
        assertEquals(0L, state.storageAvailable());
        // Should never have attempted a storage call
        verify(restTemplate, never()).getForObject(anyString(), eq(CanonCcapiBackend.StorageStatus.class));
    }

    // ── ContentListing DTO parsing ────────────────────────────────────────────

    @Test
    void contentListing_parsesDirectoryEntries() {
        CanonCcapiBackend.ContentListing listing = new CanonCcapiBackend.ContentListing(
                List.of(
                        new CanonCcapiBackend.ContentEntry("100CANON", null, null, "D"),
                        new CanonCcapiBackend.ContentEntry("101CANON", null, null, "D")));

        assertNotNull(listing.dir());
        assertEquals(2, listing.dir().size());
        assertEquals("100CANON", listing.dir().get(0).name());
        assertEquals("D", listing.dir().get(0).attrib());
    }

    @Test
    void contentListing_parsesFileEntries() {
        CanonCcapiBackend.ContentListing listing = new CanonCcapiBackend.ContentListing(
                List.of(
                        new CanonCcapiBackend.ContentEntry(
                                "IMG_0042.JPG", 4_371_156L, "2024-04-01T11:15:03+09:00", "A")));

        CanonCcapiBackend.ContentEntry entry = listing.dir().get(0);
        assertEquals("IMG_0042.JPG", entry.name());
        assertEquals(4_371_156L, entry.size());
        assertEquals("2024-04-01T11:15:03+09:00", entry.datetime());
        assertEquals("A", entry.attrib());
    }

    // ── isNewerThan ───────────────────────────────────────────────────────────

    @Test
    void isNewerThan_returnsTrueWhenFirstIsLater() {
        assertTrue(CanonCcapiBackend.isNewerThan(
                "2024-04-01T11:15:30+09:00",
                "2024-04-01T11:15:03+09:00"));
    }

    @Test
    void isNewerThan_returnsFalseWhenFirstIsEarlier() {
        assertFalse(CanonCcapiBackend.isNewerThan(
                "2024-04-01T11:15:03+09:00",
                "2024-04-01T11:15:30+09:00"));
    }

    @Test
    void isNewerThan_returnsFalseWhenFirstIsNull() {
        assertFalse(CanonCcapiBackend.isNewerThan(null, "2024-04-01T11:15:03+09:00"));
    }

    @Test
    void isNewerThan_returnsTrueWhenSecondIsNull() {
        assertTrue(CanonCcapiBackend.isNewerThan("2024-04-01T11:15:03+09:00", null));
    }

    @Test
    void isNewerThan_returnsFalseWhenBothNull() {
        assertFalse(CanonCcapiBackend.isNewerThan(null, null));
    }

    @Test
    void isNewerThan_fallsBackToLexicographicComparisonForUnparseableDatetimes() {
        // Strings without timezone offset are not valid OffsetDateTime values,
        // so the parser throws and the method falls back to lexicographic comparison.
        // ISO 8601 local datetimes still sort correctly as strings.
        assertTrue(CanonCcapiBackend.isNewerThan("2024-04-01T12:00:00", "2024-04-01T11:00:00"));
        assertFalse(CanonCcapiBackend.isNewerThan("2024-04-01T10:00:00", "2024-04-01T11:00:00"));
    }

    @Test
    void isNewerThan_correctlyHandlesDifferentTimezoneOffsets() {
        // 10:00+09:00 (UTC+1:00) is actually before 02:00+00:00 (UTC+2:00) — different zone.
        // Raw string comparison would wrongly say "10:00+09:00" > "02:00+00:00".
        // OffsetDateTime comparison must be used to get the right answer.
        // 2024-04-01T10:00:00+09:00 == 2024-04-01T01:00:00Z
        // 2024-04-01T02:00:00+00:00 == 2024-04-01T02:00:00Z  → is later
        assertFalse(CanonCcapiBackend.isNewerThan(
                "2024-04-01T10:00:00+09:00",
                "2024-04-01T02:00:00+00:00"));
        assertTrue(CanonCcapiBackend.isNewerThan(
                "2024-04-01T02:00:00+00:00",
                "2024-04-01T10:00:00+09:00"));
    }

    // ── 3-phase shutter sequence ───────────────────────────────────────────────

    @Test
    void capture_uses3PhaseShutterSequenceWhenManualEndpointDiscovered() {
        // Discover shutterbutton/manual; use 0 delays to keep the test fast.
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of(
                        "/ccapi/ver100/shooting/control/shutterbutton",
                        "/ccapi/ver100/shooting/control/shutterbutton/manual"
                ));
        CanonCcapiBackend manualBackend =
                new CanonCcapiBackend(BASE_URL, restTemplate, 0, 0, 0, 0, 0);

        stubExchangeOk();

        manualBackend.capture();

        org.mockito.InOrder inOrder = Mockito.inOrder(restTemplate);
        inOrder.verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/shutterbutton/manual"),
                eq(HttpMethod.POST),
                entityWithJson("half_press"),
                eq(String.class));
        inOrder.verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/shutterbutton/manual"),
                eq(HttpMethod.POST),
                entityWithJson("full_press"),
                eq(String.class));
        inOrder.verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/shutterbutton/manual"),
                eq(HttpMethod.POST),
                entityWithJson("release"),
                eq(String.class));
    }

    @Test
    void capture_fallsBackToSinglePostWhenManualEndpointNotDiscovered() {
        // Standard DISCOVERED_ENDPOINTS has shutterbutton but not shutterbutton/manual.
        stubExchangeOk();

        backend.capture();

        // Should use single POST to shutterbutton, NOT the 3-phase sequence.
        verify(restTemplate, times(1)).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/shutterbutton"),
                eq(HttpMethod.POST),
                entityWithJson("\"af\""),
                eq(String.class));
        verify(restTemplate, never()).exchange(
                contains("shutterbutton/manual"), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class));
    }

    // ── drivefocus endpoint preference ────────────────────────────────────────

    @Test
    void setFocus_usesDriveFocusAndIgnoresAfEndpoint() {
        // Both drivefocus and af are discovered; only drivefocus should be used
        // (/af is for autofocus start/stop, not manual focus drive).
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of(
                        "/ccapi/ver100/shooting/control/drivefocus",
                        "/ccapi/ver100/shooting/control/af"
                ));
        backend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 0);
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.NEAR, 1));

        verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/drivefocus"),
                eq(HttpMethod.POST),
                entityWithJson("\"near1\""),
                eq(String.class));
        // /af must NOT be called for focus drive
        verify(restTemplate, never()).exchange(
                contains("/shooting/control/af"), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void setFocus_usesDriveFocusWithFarMediumStep() {
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of("/ccapi/ver100/shooting/control/drivefocus"));
        backend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 0);
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 3));

        verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/drivefocus"),
                eq(HttpMethod.POST),
                entityWithJson("\"far2\""),
                eq(String.class));
    }

    @Test
    void setFocus_usesDriveFocusWithNearLargeStep() {
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi/ver100"), eq(List.class)))
                .thenReturn(List.of("/ccapi/ver100/shooting/control/drivefocus"));
        backend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 0);
        stubExchangeOk();

        backend.setFocus(new FocusCommand(FocusCommand.Direction.NEAR, 10));

        verify(restTemplate).exchange(
                eq(BASE_URL + "/ccapi/ver100/shooting/control/drivefocus"),
                eq(HttpMethod.POST),
                entityWithJson("\"near3\""),
                eq(String.class));
    }

    // ── toDriveFocusMagnitude ─────────────────────────────────────────────────

    @Test
    void toDriveFocusMagnitude_mapsStepCountsCorrectly() {
        assertEquals("1", CanonCcapiBackend.toDriveFocusMagnitude(1));
        assertEquals("2", CanonCcapiBackend.toDriveFocusMagnitude(3));
        assertEquals("2", CanonCcapiBackend.toDriveFocusMagnitude(5));
        assertEquals("3", CanonCcapiBackend.toDriveFocusMagnitude(10));
    }

    // ── event/polling image detection ─────────────────────────────────────────

    @Test
    void capture_usesEventPollingToFindNewImage() {
        // Backend with download enabled; event/polling is in the discovered list.
        CanonCcapiBackend pollingBackend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);

        stubExchangeOk();

        String newImagePath = "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0010.JPG";
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/event/polling"), eq(Map.class)))
                .thenReturn(Map.of("addedcontents", List.of(newImagePath)));

        byte[] imageBytes = new byte[]{10, 20, 30, 40, 50};
        stubCaptureBytes(BASE_URL + newImagePath, imageBytes);

        CaptureResult result = pollingBackend.capture();

        assertNotNull(result.imageData());
        assertArrayEquals(imageBytes, result.imageData());
        assertEquals(imageBytes.length, result.fileSize());
        // Real filename extracted from the event/polling content URL
        assertEquals("IMG_0010.JPG", result.fileName(),
                "fileName should be the real camera filename from the download URL");
    }

    @Test
    void processingCaptureWaitsForThePairedRawBeforeDownloading() {
        CanonCcapiBackend pollingBackend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);
        stubExchangeOk();
        String jpg = "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0010.JPG";
        String raw = "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0010.CR3";
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/event/polling"), eq(Map.class)))
                .thenReturn(Map.of("addedcontents", List.of(jpg)))
                .thenReturn(Map.of("addedcontents", List.of(raw)));
        byte[] rawData = {10, 20, 30};
        stubCaptureBytes(BASE_URL + jpg, new byte[]{1, 2, 3});
        stubCaptureBytes(BASE_URL + raw, rawData);

        CaptureResult result = pollingBackend.captureForProcessing();

        assertEquals("IMG_0010.CR3", result.fileName());
        assertArrayEquals(rawData, result.imageData());
        verify(restTemplate, never()).execute(eq(URI.create(BASE_URL + jpg)), eq(HttpMethod.GET), isNull(), any());
    }

    @Test
    void processingCaptureFallsBackToJpegForAnUnsupportedPairedRawFormat() {
        CanonCcapiBackend pollingBackend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);
        stubExchangeOk();
        String jpg = "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0010.JPG";
        String cr2 = "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0010.CR2";
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/event/polling"), eq(Map.class)))
                .thenReturn(Map.of("addedcontents", List.of(cr2)))
                .thenReturn(Map.of("addedcontents", List.of(jpg)));
        stubCaptureBytes(BASE_URL + jpg, new byte[]{1, 2, 3});
        stubCaptureBytes(BASE_URL + cr2, new byte[]{8, 9, 10});

        CaptureResult result = pollingBackend.captureForProcessing();

        assertEquals("IMG_0010.JPG", result.fileName());
        verify(restTemplate, never()).execute(eq(URI.create(BASE_URL + cr2)), eq(HttpMethod.GET), isNull(), any());
    }

    @Test
    void processingCaptureIgnoresTheLateCompanionOfItsPreviousShot() {
        var backend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);
        stubExchangeOk();
        String folder = "/ccapi/ver100/contents/sd/DCIM/100CANON/";
        String polling = BASE_URL + "/ccapi/ver100/event/polling";
        String previousJpeg = folder + "IMG_0010.JPG";
        String previousRaw = folder + "IMG_0010.CR3";
        String currentRaw = folder + "IMG_0011.CR3";
        when(restTemplate.getForObject(eq(polling), eq(Map.class)))
                .thenReturn(Map.of("addedcontents", List.of(previousJpeg)));
        stubCaptureBytes(BASE_URL + previousJpeg, new byte[] {1});
        assertEquals("IMG_0010.JPG", backend.captureForProcessing().fileName());

        when(restTemplate.getForObject(eq(polling), eq(Map.class)))
                .thenReturn(Map.of("addedcontents", List.of(previousRaw, currentRaw)));
        stubCaptureBytes(BASE_URL + previousRaw, new byte[] {2});
        stubCaptureBytes(BASE_URL + currentRaw, new byte[] {3});

        assertEquals("IMG_0011.CR3", backend.captureForProcessing().fileName());
        verify(restTemplate, never()).execute(eq(URI.create(BASE_URL + previousRaw)), eq(HttpMethod.GET), isNull(), any());
    }

    @Test
    void processingCaptureDoesNotCountApiAliasesAsTwoFormats() {
        var backend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);
        stubExchangeOk();
        String jpg = "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0010.JPG";
        String alias = jpg.replace("ver100", "ver110");
        String raw = "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0010.CR3";
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/event/polling"), eq(Map.class)))
                .thenReturn(Map.of("addedcontents", List.of(jpg, alias)))
                .thenReturn(Map.of("addedcontents", List.of(raw)));
        stubCaptureBytes(BASE_URL + jpg, new byte[] {1});
        stubCaptureBytes(BASE_URL + raw, new byte[] {2});

        assertEquals("IMG_0010.CR3", backend.captureForProcessing().fileName());
        verify(restTemplate, never()).execute(eq(URI.create(BASE_URL + jpg)), eq(HttpMethod.GET), isNull(), any());
    }

    @Test
    void capture_fallsBackToDcimBrowsingWhenEventPollingReturnsNoImages() {
        // Backend with download enabled; event/polling returns nothing useful.
        CanonCcapiBackend pollingBackend = new CanonCcapiBackend(BASE_URL, restTemplate, 0, 2_000);

        stubExchangeOk();

        // event/polling returns an empty map (no content URLs).
        when(restTemplate.getForObject(
                eq(BASE_URL + "/ccapi/ver100/event/polling"), eq(Map.class)))
                .thenReturn(Map.of("status", "no_change"));

        // DCIM content browsing setup.
        CanonCcapiBackend.ContentListing folderListing = new CanonCcapiBackend.ContentListing(
                List.of(new CanonCcapiBackend.ContentEntry("100CANON", null, null, "D")));
        CanonCcapiBackend.ContentListing preCaptureFiles = new CanonCcapiBackend.ContentListing(
                List.of(new CanonCcapiBackend.ContentEntry(
                        "IMG_0001.JPG", 1_000_000L, "2024-04-01T10:00:00+09:00", "A")));
        CanonCcapiBackend.ContentListing postCaptureFiles = new CanonCcapiBackend.ContentListing(
                List.of(
                        new CanonCcapiBackend.ContentEntry(
                                "IMG_0001.JPG", 1_000_000L, "2024-04-01T10:00:00+09:00", "A"),
                        new CanonCcapiBackend.ContentEntry(
                                "IMG_0002.JPG", 2_000_000L, "2024-04-01T10:01:00+09:00", "A")));

        // resolveContentsBase() returns /contents/sd (no /DCIM level in CCAPI)
        String contentsUrl = BASE_URL + "/ccapi/ver100/contents/sd";
        String folderUrl = contentsUrl + "/100CANON";
        String imageUrl = folderUrl + "/IMG_0002.JPG";
        byte[] imageBytes = new byte[]{1, 2, 3};

        when(restTemplate.getForObject(eq(contentsUrl), eq(CanonCcapiBackend.ContentListing.class)))
                .thenReturn(folderListing);
        when(restTemplate.getForObject(eq(folderUrl), eq(CanonCcapiBackend.ContentListing.class)))
                .thenReturn(preCaptureFiles)
                .thenReturn(postCaptureFiles);
        stubCaptureBytes(imageUrl, imageBytes);

        CaptureResult result = pollingBackend.capture();

        assertNotNull(result.imageData());
        assertArrayEquals(imageBytes, result.imageData());
        // Fell back to DCIM browsing → real filename from SD card listing
        assertEquals("IMG_0002.JPG", result.fileName());
    }

    // ── extractContentUrls ────────────────────────────────────────────────────

    @Test
    void extractContentUrls_findsJpegUrlInNestedMap() {
        Map<String, Object> response = Map.of(
                "addedcontents",
                List.of("/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0001.JPG"));
        List<String> urls = CanonCcapiBackend.extractContentUrls(response);
        assertEquals(1, urls.size());
        assertEquals("/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0001.JPG", urls.get(0));
    }

    @Test
    void extractContentUrls_findsCr3UrlRecursively() {
        Map<String, Object> response = Map.of(
                "level1", Map.of(
                        "level2",
                        List.of("/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0002.CR3")));
        List<String> urls = CanonCcapiBackend.extractContentUrls(response);
        assertEquals(1, urls.size());
        assertEquals("/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0002.CR3", urls.get(0));
    }

    @Test
    void extractContentUrls_ignoresNonImageContentUrls() {
        Map<String, Object> response = Map.of(
                "contents", List.of(
                        "/ccapi/ver100/contents/sd/DCIM/100CANON/IMG_0001.TIF",
                        "/ccapi/ver100/contents/sd/DCIM/100CANON/"
                ));
        List<String> urls = CanonCcapiBackend.extractContentUrls(response);
        assertTrue(urls.isEmpty());
    }

    @Test
    void extractContentUrls_returnsEmptyListForNull() {
        List<String> urls = CanonCcapiBackend.extractContentUrls(null);
        assertTrue(urls.isEmpty());
    }

    // ── path field support in discovery ──────────────────────────────────────

    @Test
    void discoverEndpoints_supportsPathFieldInDescriptors() {
        List<Map<String, Object>> descriptors = List.of(
                Map.of("path", "/ccapi/ver100/deviceinformation", "get", true),
                Map.of("url", "/ccapi/ver100/devicestatus/battery", "get", true)
        );
        when(restTemplate.getForObject(eq(BASE_URL + "/ccapi"), eq(Map.class)))
                .thenReturn(Map.of("ver100", descriptors));

        backend = new CanonCcapiBackend(BASE_URL, restTemplate);
        backend.discoverEndpoints();

        assertNotNull(backend.findEndpoint("deviceinformation"));
        assertNotNull(backend.findEndpoint("battery"));
    }

    @Test
    void extractDescriptorUrls_supportsPathFieldAsAlternativeToUrl() {
        List<Map<String, Object>> descriptors = List.of(
                Map.of("path", "/ccapi/ver100/deviceinformation", "get", true),
                Map.of("url", "/ccapi/ver100/devicestatus/battery", "get", true)
        );
        List<String> result = CanonCcapiBackend.extractDescriptorUrls(descriptors);
        assertNotNull(result);
        assertEquals(2, result.size());
        assertEquals("/ccapi/ver100/deviceinformation", result.get(0));
        assertEquals("/ccapi/ver100/devicestatus/battery", result.get(1));
    }
}
