package com.photographer.focusstack.camera.preview;

import com.photographer.focusstack.camera.backend.CameraBackendFactory;
import com.photographer.focusstack.camera.service.CameraProfileService;
import com.photographer.focusstack.camera.session.*;
import com.photographer.focusstack.common.camera.*;
import com.photographer.focusstack.common.model.CameraProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CameraPreviewServiceTest {
    final CameraBackendFactory factory = mock(CameraBackendFactory.class);
    final CameraProfileService profiles = mock(CameraProfileService.class);
    final CameraBackend backend = mock(CameraBackend.class);
    final CameraSessionLeaseManager leases = new InMemoryCameraSessionLeaseManager(Duration.ofHours(6), 16);
    final AtomicLong now = new AtomicLong();
    final CameraPreviewService previews = new CameraPreviewService(profiles, factory,
            new DefaultCameraLeaseIdentityProvider(), leases, now::get);
    final CountDownLatch stopped = new CountDownLatch(1);
    final CameraProfile usb = profile("one", "canon-usb");

    CameraProfile profile(String id, String type) {
        var profile = new CameraProfile(id, id, type, "localhost", 1, 10, 0.1);
        when(profiles.getProfile(id)).thenReturn(profile);
        return profile;
    }

    void ready() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 6, BufferedImage.TYPE_INT_RGB), "png", output);
        when(factory.getBackend(usb)).thenReturn(backend);
        when(backend.supports(Operation.LIVE_VIEW)).thenReturn(true);
        when(backend.getLiveView()).thenReturn(new LiveViewFrame(output.toByteArray(), 50, 50, Instant.EPOCH, "image/png"));
        doAnswer(i -> {
            assertThat(leases.metrics().activeLeases()).isOne();
            stopped.countDown();
            return null;
        }).when(backend).stopLiveView();
    }

    @AfterEach void close() { previews.requestCameraShutdown(); }

    @Test void aliasesAndViewersShareOneProducerAndLastViewerStopsIt() throws Exception {
        ready();
        profile("two", "canon-usb");
        previews.poll("one", "viewer-a", "");
        var frame = awaitFrame("two", "viewer-b");
        assertThat(frame.frame().width()).isEqualTo(8);
        assertThat(frame.frame().height()).isEqualTo(6);
        previews.detach("one", "viewer-a");
        assertThat(previews.activeCameraExecutions()).isOne();
        previews.detach("two", "viewer-b");
        assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
        verify(factory, times(1)).getBackend(any());
        awaitReleased();
    }

    @Test void demandExpiryAndShutdownReleaseOwnershipAfterStop() throws Exception {
        ready();
        awaitFrame("one", "viewer");
        now.addAndGet(Duration.ofSeconds(6).toNanos());
        previews.expire();
        assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
        awaitReleased();
        awaitFrame("one", "viewer");
        previews.requestCameraShutdown();
        awaitReleased();
        verify(backend,times(2)).stopLiveView();
        assertThat(previews.poll("one","viewer","").state()).isEqualTo("disconnected");
    }

    @Test void unsupportedAndInvalidFramesReleaseTheLeaseWithoutPublishingBytes() throws Exception {
        ready();
        when(backend.getLiveView()).thenReturn(new LiveViewFrame(new byte[]{1,2},1,1,Instant.EPOCH,"image/jpeg"));
        previews.poll("one","reader","");
        assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
        awaitReleased();
        var result = previews.poll("one","reader","");
        assertThat(result.state()).isEqualTo("disconnected");
        assertThat(result.frame()).isNull();
    }

    @Test void anUninterruptibleReadKeepsTheLeaseUntilTransportCleanupCompletes() throws Exception {
        ready();
        var entered = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        when(backend.getLiveView()).thenAnswer(invocation -> {
            entered.countDown();
            while (unblock.getCount() > 0) {
                try { unblock.await(); } catch (InterruptedException ignored) { /* native operation still in progress */ }
            }
            return null;
        });
        previews.poll("one", "viewer", "");
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        try {
            previews.detach("one", "viewer");
            assertThat(previews.poll("one","replacement","").state()).isEqualTo("busy");
            assertThat(leases.metrics().activeLeases()).isOne();
            verify(backend,never()).stopLiveView();
        } finally {
            unblock.countDown();
        }
        awaitReleased();
        verify(backend).stopLiveView();
    }

    @Test void overviewSnapshotBorrowsBytesWithoutExtendingDemand() throws Exception {
        ready();
        var frame = awaitFrame("one","viewer");
        assertThat(previews.cachedSnapshot(usb).data()).containsExactly(frame.frame().data());
        now.addAndGet(Duration.ofSeconds(4).toNanos());
        previews.cachedSnapshot(usb);
        now.addAndGet(Duration.ofSeconds(2).toNanos());
        previews.expire();
        awaitReleased();
        assertThat(previews.cachedSnapshot(usb)).isNull();
    }

    @Test void fourIndependentCamerasRunAndTheFifthWaits() throws Exception {
        ready();
        for (int i = 0; i < 4; i++) {
            var profile = profile("mock" + i, "mock");
            when(factory.getBackend(profile)).thenReturn(backend);
            awaitFrame(profile.id(), "viewer");
        }
        profile("fifth","mock");
        assertThat(previews.poll("fifth","viewer","").state()).isEqualTo("busy");
        assertThat(leases.metrics().activeLeases()).isEqualTo(4);
        // All four workers share the test double; each has its own real profile lease.
        doNothing().when(backend).stopLiveView();
        previews.requestCameraShutdown();
        awaitReleased();
    }

    @Test void unsupportedBackendReleasesOwnershipWithoutStartingLiveView() throws Exception {
        when(factory.getBackend(usb)).thenReturn(backend);
        assertThat(previews.poll("one","viewer","").state()).isEqualTo("waiting");
        awaitReleased();
        assertThat(previews.poll("one","viewer","").state()).isEqualTo("unsupported");
        verify(backend,never()).getLiveView();
    }

    @Test void busyLeasePreventsOpeningTransport() {
        var key = new DefaultCameraLeaseIdentityProvider().resolve(usb).orElseThrow();
        try (var lease = leases.acquire(new CameraLeaseRequest(key,CameraWorkflowType.DIRECT_CONTROL,"d","owner",Duration.ofMinutes(1)))) {
            assertThat(previews.poll("one","viewer","").state()).isEqualTo("busy");
            verifyNoInteractions(factory);
        }
    }

    private CameraPreviewService.Result awaitFrame(String id, String viewer) throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            var result = previews.poll(id, viewer, "");
            if (result.frame() != null) return result;
            Thread.sleep(10);
        }
        throw new AssertionError("no frame");
    }
    private void awaitReleased() throws InterruptedException {
        for (int i = 0; i < 200 && previews.activeCameraExecutions() != 0; i++) Thread.sleep(10);
        assertThat(previews.activeCameraExecutions()).isZero();
        assertThat(leases.metrics().activeLeases()).isZero();
    }
}
