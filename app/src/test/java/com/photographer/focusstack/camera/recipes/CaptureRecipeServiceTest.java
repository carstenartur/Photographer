package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.camera.backend.CameraBackendFactory;
import com.photographer.focusstack.camera.backend.MockCameraBackend;
import com.photographer.focusstack.camera.service.CameraProfileService;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.session.DefaultCameraLeaseIdentityProvider;
import com.photographer.focusstack.camera.session.InMemoryCameraSessionLeaseManager;
import com.photographer.focusstack.capture.CaptureRecipe;
import com.photographer.focusstack.common.model.CameraProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CaptureRecipeServiceTest {
    @TempDir Path directory;
    static final CameraProfile PROFILE = new CameraProfile("cam", "Camera", "canon-ccapi", "http://camera:8080", 10, 30, 0.1);
    static final CaptureRecipe RECIPE = new CaptureRecipe("Brackets", List.of(
            new CaptureRecipe.Step(-1, 0, 0), new CaptureRecipe.Step(0, 0, 0),
            new CaptureRecipe.Step(1, 0, 0)), 1, 0, 0, true);

    @Test
    void retainsCapturedOriginalsAndHistoryAcrossRestartWithoutCameraAccess() throws Exception {
        var profiles = mock(CameraProfileService.class);
        var factory = mock(CameraBackendFactory.class);
        when(profiles.getProfile("cam")).thenReturn(PROFILE);
        var camera = new MockCameraBackend(0);
        when(factory.getBackend(PROFILE)).thenReturn(camera);
        var frames = new FrameDataStore(directory.resolve("images").toString(), 1_000_000);
        String runId;
        try (var service = service(profiles, factory, frames)) {
            var saved = service.save("alice", RECIPE);
            var run = service.start("alice", saved.id(), "cam");
            runId = run.id();
            var finished = awaitTerminal(service, runId);
            assertEquals("COMPLETED", finished.status());
            assertEquals(3, finished.frames().size());
            assertEquals(0, camera.getExposureCompensation().currentEv());
            var original = service.original("alice", runId, finished.frames().getFirst().id());
            assertTrue(Files.size(original.path()) > 0);
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> service.original("bob", runId, finished.frames().getFirst().id()));
        }
        clearInvocations(factory, profiles);
        try (var restored = service(profiles, factory, frames)) {
            assertEquals("COMPLETED", restored.get("alice", runId).status());
            assertEquals(1, restored.listRecipes("alice").size());
            assertTrue(restored.listRuns("bob").isEmpty());
            verifyNoInteractions(factory, profiles);
        }
    }

    @Test
    void unknownOwnersCannotStartOtherUsersRecipesOrTouchTheCamera() {
        var profiles = mock(CameraProfileService.class);
        var factory = mock(CameraBackendFactory.class);
        var frames = new FrameDataStore(directory.resolve("images").toString(), 1_000_000);
        try (var service = service(profiles, factory, frames)) {
            var saved = service.save("alice", RECIPE);
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> service.start("bob", saved.id(), "cam"));
            verifyNoInteractions(profiles, factory);
        }
    }

    @Test
    void refusesAnUnmanagedPhysicalPluginBeforeOpeningItsBackend() {
        var profiles = mock(CameraProfileService.class);
        var factory = mock(CameraBackendFactory.class);
        when(profiles.getProfile("plugin")).thenReturn(new CameraProfile(
                "plugin", "Device", "hardware-plugin", "http://camera:8080", 10, 30, 0.1));
        var frames = new FrameDataStore(directory.resolve("images").toString(), 1_000_000);
        try (var service = service(profiles, factory, frames)) {
            var recipe = service.save("alice", RECIPE);
            assertThrows(UnsupportedOperationException.class, () -> service.start("alice", recipe.id(), "plugin"));
            verifyNoInteractions(factory);
        }
    }

    @Test
    void restorationFailureSurvivesUnsupportedCaptureAndCleanupFailure() throws Exception {
        var profiles = mock(CameraProfileService.class);
        var factory = mock(CameraBackendFactory.class);
        when(profiles.getProfile("cam")).thenReturn(PROFILE);
        var camera = spy(new MockCameraBackend(0));
        doThrow(new UnsupportedOperationException("Camera mode changed")).when(camera).capture();
        doThrow(new IllegalStateException("Restore rejected")).when(camera).setExposureCompensation(0);
        doThrow(new IllegalStateException("Cleanup rejected")).when(camera).stopLiveView();
        when(factory.getBackend(PROFILE)).thenReturn(camera);
        var frames = new FrameDataStore(directory.resolve("images").toString(), 1_000_000);
        try (var service = service(profiles, factory, frames)) {
            var recipe = new CaptureRecipe("One stop", List.of(new CaptureRecipe.Step(1, 0, 0)), 1, 0, 0, false);
            var run = service.start("alice", service.save("alice", recipe).id(), "cam");
            var finished = awaitTerminal(service, run.id());
            assertEquals("FAILED", finished.status());
            assertEquals("EXPOSURE_RESTORE_FAILED", finished.failureCode());
        }
    }

    @Test
    void concurrentStartsCannotPublishBeyondTheDurableHistoryLimit() throws Exception {
        var profiles = mock(CameraProfileService.class);
        var factory = mock(CameraBackendFactory.class);
        var other = new CameraProfile("other", "Other", "canon-ccapi", "http://other:8080", 10, 30, 0.1);
        when(profiles.getProfile("cam")).thenReturn(PROFILE);
        when(profiles.getProfile("other")).thenReturn(other);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        when(factory.getBackend(any())).thenAnswer(invocation -> {
            barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return new MockCameraBackend(0);
        });
        Path journals = Files.createDirectories(directory.resolve("recipes/runs"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (int i = 0; i < 999; i++) {
            String id = java.util.UUID.randomUUID().toString();
            json.writeValue(journals.resolve(id + ".json").toFile(), new CaptureRecipeService.RunRecord(
                    id, "alice", "cam", RECIPE, "2026-12-01T12:00:00Z", "COMPLETED", null, List.of()));
        }
        var frames = new FrameDataStore(directory.resolve("images").toString(), 1_000_000);
        try (var service = service(profiles, factory, frames);
             var callers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            String recipeId = service.save("alice", RECIPE).id();
            java.util.function.Function<String, Boolean> start = camera -> {
                try { service.start("alice", recipeId, camera); return true; }
                catch (org.springframework.web.server.ResponseStatusException failure) {
                    assertEquals(429, failure.getStatusCode().value());
                    return false;
                }
            };
            var first = callers.submit(() -> start.apply("cam"));
            var second = callers.submit(() -> start.apply("other"));
            assertNotEquals(first.get(10, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(10, java.util.concurrent.TimeUnit.SECONDS));
        }
        try (var files = Files.list(journals)) { assertEquals(1000, files.count()); }
        try (var restored = service(profiles, factory, frames)) {
            assertFalse(restored.listRuns("alice").isEmpty());
        }
    }

    @Test
    void reconcilesPendingOriginalsAfterCrashWithoutRemovingCommittedCaptures() throws Exception {
        var profiles = mock(CameraProfileService.class);
        var factory = mock(CameraBackendFactory.class);
        var frames = new FrameDataStore(directory.resolve("images").toString(), 1_000_000);
        String retained = java.util.UUID.randomUUID().toString();
        String orphan = java.util.UUID.randomUUID().toString();
        String run = java.util.UUID.randomUUID().toString();
        frames.put(retained, "retained.CR3", new byte[]{1, 2, 3});
        frames.put(orphan, "orphan.CR3", new byte[]{4, 5});
        Path pending = Files.createDirectories(directory.resolve("recipes/pending"));
        Path journals = Files.createDirectories(directory.resolve("recipes/runs"));
        Path staged = Files.write(directory.resolve("recipes/capture-abandoned.part"), new byte[]{9, 8, 7});
        Path stagedJournal = Files.write(journals.resolve("journal-abandoned.part"), new byte[]{1});
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String id : List.of(retained, orphan)) {
            json.writeValue(pending.resolve(id + ".json").toFile(), java.util.Map.of("id", id, "runId", run));
        }
        json.writeValue(journals.resolve(run + ".json").toFile(), new CaptureRecipeService.RunRecord(
                run, "alice", "cam", RECIPE, "2026-12-01T12:00:00Z", "RUNNING", null,
                List.of(new CaptureRecipeService.FrameView(retained, "retained.CR3", 3, "hash", 0, 0, 0, 0, null))));
        try (var restored = service(profiles, factory, frames)) {
            assertEquals("INTERRUPTED", restored.get("alice", run).status());
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(restored.original("alice", run, retained).path()));
            assertFalse(frames.contains(orphan));
            assertFalse(Files.exists(staged));
            assertFalse(Files.exists(stagedJournal));
            try (var files = Files.list(pending)) { assertEquals(0, files.count()); }
            verifyNoInteractions(profiles, factory);
        }
    }

    @Test
    void shutdownRetainsTheInFlightCaptureButPreventsTheNextShutterRelease() throws Exception {
        var profiles = mock(CameraProfileService.class);
        var factory = mock(CameraBackendFactory.class);
        when(profiles.getProfile("cam")).thenReturn(PROFILE);
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var camera = spy(new MockCameraBackend(0));
        doAnswer(call -> {
            started.countDown();
            assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS));
            return call.callRealMethod();
        }).when(camera).capture();
        when(factory.getBackend(PROFILE)).thenReturn(camera);
        var frames = new FrameDataStore(directory.resolve("images").toString(), 1_000_000);
        try (var service = service(profiles, factory, frames)) {
            var recipe = new CaptureRecipe("Two shots", List.of(new CaptureRecipe.Step(0, 0, 0)), 2, 0, 0, false);
            var run = service.start("alice", service.save("alice", recipe).id(), "cam");
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            service.requestCameraShutdown();
            release.countDown();
            var finished = awaitTerminal(service, run.id());
            assertEquals("CANCELLED", finished.status());
            assertEquals(1, finished.frames().size());
            verify(camera, times(1)).capture();
        } finally { release.countDown(); }
    }

    private CaptureRecipeService service(CameraProfileService profiles, CameraBackendFactory factory, FrameDataStore frames) {
        return new CaptureRecipeService(profiles, factory, new InMemoryCameraSessionLeaseManager(java.time.Duration.ofHours(6), 100),
                new DefaultCameraLeaseIdentityProvider(true), frames, directory.resolve("recipes").toString());
    }

    private CaptureRecipeService.RunView awaitTerminal(CaptureRecipeService service, String id) throws Exception {
        for (int attempt = 0; attempt < 300; attempt++) {
            var run = service.get("alice", id);
            if (!run.status().equals("RUNNING")) return run;
            Thread.sleep(10);
        }
        fail("Recipe did not terminate");
        return null;
    }
}
