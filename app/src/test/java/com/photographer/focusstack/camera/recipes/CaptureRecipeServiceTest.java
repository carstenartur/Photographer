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
