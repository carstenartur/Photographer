package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.analysis.service.PortraitProcessor;
import com.photographer.focusstack.camera.backend.CameraBackendFactory;
import com.photographer.focusstack.camera.backend.MockCameraBackend;
import com.photographer.focusstack.camera.service.CameraProfileService;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.session.DefaultCameraLeaseIdentityProvider;
import com.photographer.focusstack.camera.session.InMemoryCameraSessionLeaseManager;
import com.photographer.focusstack.common.camera.*;
import com.photographer.focusstack.common.model.CameraProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PortraitCaptureControllerTest {
    private static final String BASE = "/api/v1/portrait-capture";
    private static final String GRID = """
            {"cameraId":"cam","positions":3,"focusStep":1,"offsets":[0,1],"settleMillis":0}
            """;
    private static final String BUDGET = """
            {"maxMillis":3000,"maxFrames":4}
            """;
    private static final String FINAL = """
            {"maxMillis":3000,"maxFrames":4,"confirmed":true,"indices":[0,1,4,5]}
            """;
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();
    private final PortraitProcessor processor = mock(PortraitProcessor.class);
    private final Camera camera = new Camera();

    private static final class Camera extends MockCameraBackend implements DeferredCaptureProvider {
        final List<String> events = new ArrayList<>();
        int shots;
        Camera() { super(0); }
        @Override public boolean supports(Operation op) { return op != Operation.LIVE_VIEW; }
        @Override public void setFocus(FocusCommand command) {
            events.add("focus " + command.steps());
            super.setFocus(command);
        }
        @Override public DeferredSequence prepareDeferredCapture(int expected, boolean preferRaw) {
            assertTrue(preferRaw);
            return new DeferredSequence() {
                final List<CaptureResult> onCard = new ArrayList<>();
                @Override public void trigger() {
                    events.add("trigger " + getExposureCompensation().currentEv());
                    int id = ++shots;
                    onCard.add(new CaptureResult("id" + id, "photo" + id + ".CR3", null, Instant.now(), 0, 1,
                            new byte[]{(byte) id}));
                }
                @Override public void transfer(Consumer<CaptureResult> sink) {
                    events.add("transfer " + onCard.size());
                    onCard.forEach(sink);
                }
                @Override public void close() { }
            };
        }
    }

    private CaptureRecipeService service() {
        var profiles = mock(CameraProfileService.class);
        var backends = mock(CameraBackendFactory.class);
        var profile = new CameraProfile("cam", "Camera", "canon-ccapi", "http://camera:8080", 10, 30, .1);
        when(profiles.getProfile("cam")).thenReturn(profile);
        when(backends.getBackend(profile)).thenReturn(camera);
        return new CaptureRecipeService(profiles, backends, new InMemoryCameraSessionLeaseManager(Duration.ofHours(6), 100),
                new DefaultCameraLeaseIdentityProvider(true), new FrameDataStore(temp.resolve("frames").toString(), 1000000),
                temp.resolve("journal").toString());
    }

    private MockMvc endpoint(CaptureRecipeService captures) {
        return MockMvcBuilders.standaloneSetup(new PortraitCaptureController(captures, processor, json)).build();
    }

    private String start(MockMvc mvc, CaptureRecipeService service, String url, String request, String phase)
            throws Exception {
        var response = mvc.perform(post(BASE + url).principal(() -> "owner").contentType("application/json")
                        .content(request)).andExpect(status().isAccepted()).andExpect(jsonPath("$.portraitPhase").value(phase))
                .andReturn().getResponse();
        String id = json.readTree(response.getContentAsByteArray()).required("id").asString();
        for (int i = 0; i < 500 && service.get("owner", id).status().equals("RUNNING"); i++) Thread.sleep(10);
        return id;
    }

    @Test
    void calibratedPlanSurvivesRestartAndNeverRendersTestFrames() throws Exception {
        String id;
        try (var service = service()) {
            id = start(endpoint(service), service, "/calibrations", GRID, "CALIBRATION");
            assertEquals("COMPLETED", service.get("owner", id).status());
            assertEquals(6, camera.events.stream().filter("transfer 1"::equals).count());
            assertEquals(0, camera.getExposureCompensation().currentEv());
        }
        String finalId;
        try (var service = service()) {
            var mvc = endpoint(service);
            String base = BASE + "/calibrations/" + id;
            mvc.perform(post(BASE + "/runs/" + id + "/render").principal(() -> "owner")).andExpect(status().isNotFound());
            mvc.perform(post(base + "/plan").principal(() -> "other").contentType("application/json").content(BUDGET))
                    .andExpect(status().isNotFound());
            mvc.perform(post(base + "/final").principal(() -> "owner").contentType("application/json").content(FINAL))
                    .andExpect(status().isConflict());
            verifyNoInteractions(processor);
            when(processor.format(any())).thenReturn(new PortraitProcessor.Format(640, 480, "RAW"));
            when(processor.measure(anyList())).thenReturn(PortraitPlannerTest.bracket());
            mvc.perform(post(base + "/plan").principal(() -> "owner").contentType("application/json").content(BUDGET))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.ready").value(true))
                    .andExpect(jsonPath("$.deferred").value(true)).andExpect(jsonPath("$.shots[2].index").value(4));
            for (String invalid : List.of(FINAL.replace("true", "false"), FINAL.replace("4,5", "2,3"))) {
                mvc.perform(post(base + "/final").principal(() -> "owner").contentType("application/json").content(invalid))
                        .andExpect(status().isConflict());
            }
            assertEquals(6, camera.shots);
            camera.events.clear();
            finalId = start(mvc, service, "/calibrations/" + id + "/final", FINAL, "FINAL");
            assertEquals("COMPLETED", service.get("owner", finalId).status());
            assertEquals(List.of("trigger 0.0", "trigger 1.0", "focus 1", "focus 1",
                    "trigger 0.0", "trigger 1.0", "transfer 4"), camera.events);
            assertEquals(0, camera.getExposureCompensation().currentEv());
            assertNotNull(service.get("owner", finalId).windowMillis());
            assertEquals(2, service.get("owner", finalId).frames().get(2).timing().driveCommands());
            verify(processor, times(1)).measure(anyList());
        }
        try (var service = service()) {
            doAnswer(call -> {
                List<PortraitProcessor.Shot> frames = call.getArgument(0);
                assertEquals(List.of(0, 0, 2, 2), frames.stream().map(PortraitProcessor.Shot::focus).toList());
                for (int i = 0; i < frames.size(); i++) {
                    assertEquals(7 + i, Files.readAllBytes(frames.get(i).original().path())[0]);
                }
                return Files.write((Path) call.getArgument(1), new byte[]{5, 6});
            }).when(processor).renderBurst(anyList(), any(), any(), anyMap());
            var mvc = endpoint(service);
            mvc.perform(post(BASE + "/runs/" + finalId + "/render").principal(() -> "other")).andExpect(status().isNotFound());
            mvc.perform(post(BASE + "/runs/" + finalId + "/render").principal(() -> "owner"))
                    .andExpect(status().isOk()).andExpect(content().bytes(new byte[]{5, 6}));
            when(processor.format(any())).thenReturn(new PortraitProcessor.Format(640, 480, "RASTER"));
            mvc.perform(post(BASE + "/runs/" + finalId + "/render").principal(() -> "owner"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void changedExposureFailsBeforeAnyFocusOrShutterAndUnsupportedGridDoesNotStart() throws Exception {
        try (var service = service()) {
            var mvc = endpoint(service);
            String id = start(mvc, service, "/calibrations", GRID, "CALIBRATION");
            when(processor.format(any())).thenReturn(new PortraitProcessor.Format(640, 480, "RAW"));
            when(processor.measure(anyList())).thenReturn(PortraitPlannerTest.bracket());
            mvc.perform(post(BASE + "/calibrations/" + id + "/plan").principal(() -> "owner")
                    .contentType("application/json").content(BUDGET)).andExpect(status().isOk());
            camera.events.clear();
            camera.setExposureCompensation(-1);
            String result = start(mvc, service, "/calibrations/" + id + "/final", FINAL, "FINAL");
            assertEquals("PORTRAIT_SETTINGS_CHANGED", service.get("owner", result).failureCode());
            assertTrue(camera.events.isEmpty());
            assertEquals(-1, camera.getExposureCompensation().currentEv());
            mvc.perform(post(BASE + "/calibrations").principal(() -> "owner").contentType("application/json")
                    .content(GRID.replace("[0,1]", "[0,0]"))).andExpect(status().isBadRequest());
            assertEquals(2, service.listRuns("owner").size());
        }
    }

    @Test
    void cancellationCollectsOnlyTheTriggeredPrefixAndRestoresExposure() {
        var spec = new PortraitSequence.Spec(new PortraitSequence.Grid(2, 1, List.of(0., 1.), 0),
                "test", List.of(1, 2), 500, 0., "cam", true, null, java.util.Map.of(), null);
        var kept = new ArrayList<Integer>();
        var sequence = new PortraitSequence(spec, () -> camera.shots == 1, (frame, time) -> kept.add(time.gridIndex()));
        assertThrows(CancellationException.class, () -> sequence.execute(camera));
        assertEquals(List.of(1), kept);
        assertEquals(0, camera.getExposureCompensation().currentEv());
        assertEquals(1, camera.shots);
    }

    @Test
    void windowExhaustionStopsBeforeNextTriggerAndTransfersThePrefix() {
        var spec = new PortraitSequence.Spec(new PortraitSequence.Grid(2, 1, List.of(0., 1.), 110),
                "test", List.of(1, 2), 100, 0., "cam", true, null, java.util.Map.of(), null);
        var kept = new ArrayList<Integer>();
        var sequence = new PortraitSequence(spec, () -> false, (frame, time) -> kept.add(time.gridIndex()));
        var failure = assertThrows(PortraitSequence.Stopped.class, () -> sequence.execute(camera));
        assertEquals("PORTRAIT_WINDOW_EXCEEDED", failure.getMessage());
        assertEquals(List.of(1), kept);
        assertEquals(0, camera.getExposureCompensation().currentEv());
        assertEquals(1, camera.shots);
    }

    @Test
    void fourFailedTrialFusionsKeepTheCameraDisarmed() throws Exception {
        try (var service = service()) {
            var mvc = endpoint(service);
            String id = start(mvc, service, "/calibrations", GRID, "CALIBRATION");
            String base = BASE + "/calibrations/" + id;
            var usable = PortraitPlannerTest.probe(PortraitPlannerTest.BOTH, PortraitPlannerTest.BOTH);
            when(processor.measure(anyList())).thenReturn(java.util.Collections.nCopies(6, usable));
            when(processor.checkBurst(anyList(), anyMap())).thenReturn(List.of("MOUTH"));
            mvc.perform(post(base + "/plan").principal(() -> "owner").contentType("application/json").content(BUDGET))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.ready").value(false))
                    .andExpect(jsonPath("$.shots").isEmpty()).andExpect(jsonPath("$.missing[0]").value("MOUTH"));
            verify(processor, times(4)).checkBurst(anyList(), anyMap());
            mvc.perform(post(base + "/final").principal(() -> "owner").contentType("application/json").content(FINAL))
                    .andExpect(status().isConflict());
            assertEquals(6, camera.shots);
        }
    }

    @Test
    void checksPositionDistanceRollAndBrightnessBeforeFinal() {
        var start = new PortraitPreview(.5, .4, .18, 0, 0, 110);
        assertTrue(PortraitPreview.compatible(start, new PortraitPreview(.51, .41, .18, .01, 0, 111)));
        assertFalse(PortraitPreview.compatible(start, new PortraitPreview(.60, .4, .18, 0, 0, 110)));
        assertFalse(PortraitPreview.compatible(start, new PortraitPreview(.5, .4, .15, 0, 0, 110)));
        assertFalse(PortraitPreview.compatible(start, new PortraitPreview(.5, .4, .18, .2, 0, 110)));
        assertFalse(PortraitPreview.compatible(start, new PortraitPreview(.5, .4, .18, 0, 0, 160)));
        assertFalse(PortraitPreview.compatible(start, null));
    }
}
