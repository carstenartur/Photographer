package com.photographer.focusstack.camera.controller;

import com.photographer.focusstack.camera.backend.CalibrationExposure;
import com.photographer.focusstack.camera.controller.CalibrationController.Command;
import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import com.photographer.focusstack.common.camera.*;
import com.photographer.focusstack.cr3.cli.CalibrationSeries;
import com.photographer.focusstack.camera.service.CalibrationProfiles;
import com.photographer.focusstack.camera.service.CalibrationProfiles.Key;
import java.time.Instant;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CalibrationControllerTest {
    interface Camera extends CameraBackend, CalibrationExposure, ProcessingCaptureProvider {}
    private final Camera camera = mock(Camera.class);
    private String speed = "1/125";
    private int count;
    private int iso = 125;
    private final CalibrationProfiles store = mock(CalibrationProfiles.class);
    private final CalibrationController wizard;

    CalibrationControllerTest() {
        var control = mock(DirectCameraControlExecutor.class);
        when(control.withBackend(eq("cam"), any())).thenAnswer(call ->
                call.<Function<CameraBackend, Object>>getArgument(1).apply(camera));
        when(camera.settings()).thenAnswer(call -> new CalibrationExposure.Settings(speed, iso, 4,
                Set.of("1/2000","1/1000","1/500","1/250","1/125","1/60","1/30","1/15","1/8","1/4")));
        doAnswer(call -> { speed = call.getArgument(0); return null; }).when(camera).shutter(anyString());
        when(camera.isoChoices()).thenReturn(Set.of(250,125,0));
        doAnswer(call -> { iso = call.getArgument(0); return null; }).when(camera).iso(anyInt());
        when(camera.captureForProcessing()).thenAnswer(call -> shot(++count));
        wizard = new CalibrationController(control, store, null);
        when(camera.getInfo()).thenReturn(new CameraInfo("body","name","G5","test","",""));
    }

    private CaptureResult shot(int i) {
        return new CaptureResult("id"+i, i+".CR3", null, Instant.now(), 0, 1, new byte[]{(byte)i});
    }

    @Test void linksSettledFrameToFirstCr3AndRejectsReplaysAndOtherOwners() throws Exception {
        try (var series = mockConstruction(CalibrationSeries.class)) {
            var plan = wizard.plan("cam", () -> "owner");
            var dark = new Command(plan.token(), 0);
            assertThrows(IllegalArgumentException.class, () -> wizard.pair("cam", () -> "other", dark));
            wizard.pair("cam", () -> "owner", dark);
            assertThrows(IllegalArgumentException.class, () -> wizard.pair("cam", () -> "owner", dark));
            verify(camera, never()).getLiveView();
            assertEquals("1/125", speed);
            byte[] frame = {99};
            when(camera.getLiveView()).thenReturn(null, new LiveViewFrame(frame, 1, 1, Instant.now(), "image/jpeg"));
            var result = wizard.pair("cam", () -> "owner", new Command(plan.token(), 1));
            assertEquals("3.CR3", result.first());
            assertEquals("4.CR3", result.second());
            assertEquals("1/125", speed);
            verify(series.constructed().getFirst()).add(frame, new byte[]{3}, new byte[]{4}, 125, 4, .0005);
            wizard.cancel("cam", () -> "owner", dark);
            assertThrows(IllegalArgumentException.class, () -> wizard.pair("cam", () -> "owner", new Command(plan.token(), 2)));
        }
    }

    @Test void duplicateDownloadsAbortAndRestoreEvenOnFailure() {
        doReturn(shot(1)).when(camera).captureForProcessing();
        var command = new Command(wizard.plan("cam", null).token(), 0);
        assertEquals("Repeated CR3", assertThrows(IllegalArgumentException.class,
                () -> wizard.pair("cam", null, command)).getMessage());
        assertEquals("1/125", speed);
        assertThrows(IllegalArgumentException.class, () -> wizard.pair("cam", null, command));
        verify(camera, times(2)).captureForProcessing();
    }

    @Test void allDarksFirstThenValidatedProfilesSurviveAnotherIsoFailure() throws Exception {
        var result = new CalibrationSeries.Profiles("sensor", "live");
        try (var series = mockConstruction(CalibrationSeries.class)) {
            var plan = wizard.planAll("cam", null);
            assertEquals(java.util.List.of(125, 250), plan.isos());
            assertTrue(plan.steps().subList(0, 2).stream().allMatch(CalibrationController.Step::dark));
            assertTrue(plan.steps().stream().skip(2).noneMatch(CalibrationController.Step::dark));
            when(series.constructed().getFirst().finish("cam")).thenReturn(result);
            when(series.constructed().getLast().finish("cam")).thenThrow(new IllegalArgumentException("Low coverage"));
            when(camera.getLiveView()).thenReturn(new LiveViewFrame(new byte[]{1}, 1, 1, Instant.now(), "image/jpeg"));
            for (int i = 0; i < plan.steps().size(); i++) {
                var response = wizard.pair("cam", null, new Command(plan.token(), i));
                assertEquals(i+1, response.next());
                assertEquals(125, iso);
                assertEquals("1/125", speed);
                if (i == plan.steps().size()-1) assertEquals("Low coverage", response.rejection());
            }
            verify(store).save(Key.of("cam", camera.getInfo(), 125, 4), result);
            verifyNoMoreInteractions(store);
        }
    }

    @Test void persistentExactMatchOnly(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var first = new CalibrationProfiles(dir);
        var key = Key.of("../cam", camera.getInfo(), 125, 4);
        var profiles = new CalibrationSeries.Profiles("sensor", "live");
        first.save(key, profiles);
        var restarted = new CalibrationProfiles(dir);
        assertEquals(profiles, restarted.find(key));
        assertNull(restarted.find(Key.of("../cam", camera.getInfo(), 250, 4)));
        assertNull(restarted.find(Key.of("../cam", camera.getInfo(), 125, 4.5)));
        assertNull(restarted.find(Key.of("other", camera.getInfo(), 125, 4)));
        assertNull(restarted.find(Key.of("../cam", new CameraInfo("body2","name","G5","test","",""), 125, 4)));
        var updated = new CalibrationSeries.Profiles("sensor2", "live2");
        restarted.save(key, updated);
        assertEquals(updated, first.find(key));
    }

    @Test void lowIsoUsesLongerTimes() {
        var settings = new CalibrationExposure.Settings("1/125", 125, 4,
                Set.of("1/60","1/30","1/25","1/15","1/8","1/4","0\"5","1\"","2\"","4\"","8\""));
        assertEquals("8\"", CalibrationController.shiftedLevels(settings, 80).getLast());
        assertEquals(0.5, CalibrationController.seconds("0.5\""));
        assertEquals(0.5, CalibrationController.seconds("0\"5"));
    }

    @Test void zoomKeysSeparateVersionsAndRollbackPreservesCurrent(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var library = new CalibrationProfiles(dir);
        var key = Key.of("cam", camera.getInfo(), 125, 4, 25);
        var first = new CalibrationSeries.Profiles("""
                {"model":"Canon","bits":14,"channels":[{"dynamicRangeEv":9},{"dynamicRangeEv":10},
                {"dynamicRangeEv":10},{"dynamicRangeEv":11}]}
                """, """
                {"errors":[0.01,0.02,0.03]}
                """);
        var second = new CalibrationSeries.Profiles(first.sensor(), first.live().replace("0.03","0.05"));
        library.save(key,first);
        library.save(key,second);
        assertNull(library.find(Key.of("cam", camera.getInfo(),125,4,50)));
        var revisions = library.library("cam");
        assertEquals(2,revisions.size());
        var old = revisions.stream().filter(r -> !r.active()).findFirst().orElseThrow();
        assertEquals(0.03, old.metrics().fitError());
        assertThrows(IllegalArgumentException.class, () -> library.restore("other",old.version()));
        assertThrows(IllegalArgumentException.class, () -> library.download("cam","../outside.json"));
        library.restore("cam",old.version());
        assertEquals(first,library.find(key));
        assertEquals(3,library.library("cam").size());
    }

    @Test void plansSelectedLensCombinationsAndRejectsUnsupportedZoom() {
        when(camera.zoom()).thenReturn(new CalibrationExposure.Zoom(10,0,50,5));
        when(camera.apertures()).thenReturn(Set.of(4.,5.6));
        var selection = new CalibrationController.Selection(false,false,java.util.List.of(4.,5.6),java.util.List.of(10,20));
        var plan = wizard.prepare("cam",null,selection);
        assertEquals(4,plan.steps().stream().filter(CalibrationController.Step::dark).count());
        assertEquals(12,plan.steps().stream().filter(s -> s.control() >= 0).count());
        assertThrows(IllegalArgumentException.class, () -> wizard.prepare("cam",null,
                new CalibrationController.Selection(false,false,null,java.util.List.of(23))));
        verify(camera,never()).captureForProcessing();
    }
}
