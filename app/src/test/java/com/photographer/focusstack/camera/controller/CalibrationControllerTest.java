package com.photographer.focusstack.camera.controller;

import com.photographer.focusstack.camera.backend.CalibrationExposure;
import com.photographer.focusstack.camera.controller.CalibrationController.Command;
import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import com.photographer.focusstack.common.camera.*;
import com.photographer.focusstack.cr3.cli.CalibrationSeries;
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
    private final CalibrationController wizard;

    CalibrationControllerTest() {
        var control = mock(DirectCameraControlExecutor.class);
        when(control.withBackend(eq("cam"), any())).thenAnswer(call ->
                call.<Function<CameraBackend, Object>>getArgument(1).apply(camera));
        when(camera.settings()).thenAnswer(call -> new CalibrationExposure.Settings(speed, 125, 4,
                Set.of("1/2000","1/1000","1/500","1/250","1/125","1/60","1/30","1/15","1/8","1/4")));
        doAnswer(call -> { speed = call.getArgument(0); return null; }).when(camera).shutter(anyString());
        when(camera.captureForProcessing()).thenAnswer(call -> shot(++count));
        wizard = new CalibrationController(control);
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
}
