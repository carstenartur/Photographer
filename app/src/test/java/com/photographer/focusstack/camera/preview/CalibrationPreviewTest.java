package com.photographer.focusstack.camera.preview;

import com.photographer.focusstack.camera.backend.CalibrationExposure;
import com.photographer.focusstack.camera.backend.CameraBackendFactory;
import com.photographer.focusstack.camera.service.CameraProfileService;
import com.photographer.focusstack.camera.service.CalibrationProfiles.Key;
import com.photographer.focusstack.camera.session.CameraSessionLeaseManager;
import com.photographer.focusstack.common.camera.*;
import com.photographer.focusstack.common.model.CameraProfile;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CalibrationPreviewTest {
    interface Camera extends CameraBackend, CalibrationExposure {}

    @Test void activeReaderSamplesOnDemandAndDropsStaleMatches() throws Exception {
        var clock = new AtomicLong();
        var factory = mock(CameraBackendFactory.class);
        var profiles = mock(CameraProfileService.class);
        var profile = new CameraProfile("cam","test","mock",null,1,1,0);
        when(profiles.getProfile("cam")).thenReturn(profile);
        var camera = mock(Camera.class);
        when(factory.getBackend(profile)).thenReturn(camera);
        when(camera.supports(Operation.LIVE_VIEW)).thenReturn(true);
        var info = new CameraInfo("serial","name","G5","mock","","");
        when(camera.getInfo()).thenReturn(info);
        var png = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new BufferedImage(4,4,BufferedImage.TYPE_INT_RGB),"png",png);
        var sampled = new CountDownLatch(1);
        when(camera.current()).thenReturn(new CalibrationExposure.Exposure(125, 4));
        when(camera.getLiveView()).thenAnswer(call -> {
            sampled.countDown();
            return new LiveViewFrame(png.toByteArray(),4,4,Instant.now(),"image/png");
        });
        var service = new CameraPreviewService(profiles, factory, ignored -> Optional.empty(),
                mock(CameraSessionLeaseManager.class), clock::get);
        try {
            service.poll("cam","viewer","");
            assertTrue(sampled.await(5,TimeUnit.SECONDS));
            verify(camera, never()).current();
            assertNull(service.calibrationKey("cam"));
            verify(camera, timeout(5000)).current();
            for (int i = 0; i < 100 && service.calibrationKey("cam") == null; i++) Thread.sleep(10);
            assertEquals(Key.of("cam",info,125,4), service.calibrationKey("cam"));
            clock.set(TimeUnit.SECONDS.toNanos(3));
            assertNull(service.calibrationKey("cam"));
            service.detach("cam","viewer");
            assertNull(service.calibrationKey("cam"));
        } finally {
            service.requestCameraShutdown();
        }
    }
}
