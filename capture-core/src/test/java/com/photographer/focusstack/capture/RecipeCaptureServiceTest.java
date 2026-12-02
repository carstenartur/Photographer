package com.photographer.focusstack.capture;

import com.photographer.focusstack.common.camera.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class RecipeCaptureServiceTest {
    @Test
    void composesFocusAndRampedExposureAndPersistsEveryCaptureBeforeContinuing() {
        var camera = new RecipeCamera();
        var recipe = new CaptureRecipe("ramp", List.of(new CaptureRecipe.Step(-1, 0, 0),
                new CaptureRecipe.Step(0, 2, 0)), 2, 0, 1, false);
        var frames = new ArrayList<RecipeCaptureService.Frame>();
        new RecipeCaptureService().execute(camera, recipe, () -> false, frame -> {
            frames.add(frame);
            camera.events.add("saved:" + frame.index());
        });
        assertEquals(List.of("set:-1.0", "capture:-1.0", "saved:0", "focus:FAR:2",
                "set:0.0", "capture:0.0", "saved:1", "set:0.0", "capture:0.0", "saved:2",
                "focus:FAR:2", "set:1.0", "capture:1.0", "saved:3", "set:0.0"), camera.events);
        assertEquals(List.of(-1.0, 0.0, 0.0, 1.0), frames.stream().map(RecipeCaptureService.Frame::evOffset).toList());
        assertEquals(0, camera.ev);
    }

    @Test
    void cancellationRetainsAlreadyDeliveredFramesAndRestoresExposure() {
        var camera = new RecipeCamera();
        var cancelled = new AtomicBoolean();
        var frames = new ArrayList<RecipeCaptureService.Frame>();
        var recipe = new CaptureRecipe("cancel", List.of(new CaptureRecipe.Step(-1, 0, 0)), 10, 0, 0, true);
        assertThrows(CancellationException.class, () -> new RecipeCaptureService().execute(camera, recipe,
                cancelled::get, frame -> { frames.add(frame); cancelled.set(true); }));
        assertEquals(1, frames.size());
        assertEquals(0, camera.ev);
    }

    @Test
    void validatesAllRampTargetsBeforeAnyFocusMovement() {
        var camera = new RecipeCamera();
        var recipe = new CaptureRecipe("bad ramp", List.of(new CaptureRecipe.Step(0, 2, 0)), 10, 0, 1, false);
        assertThrows(IllegalArgumentException.class,
                () -> new RecipeCaptureService().execute(camera, recipe, () -> false, frame -> fail()));
        assertTrue(camera.events.isEmpty());
    }

    static class RecipeCamera extends ExposureBracketTest.ExposingCamera {
        RecipeCamera() { ev = 0; }
        @Override public ExposureCompensationState getExposureCompensation() {
            return new ExposureCompensationState(ev, List.of(-2.0, -1.0, 0.0, 1.0, 2.0));
        }
        @Override public void setFocus(FocusCommand command) {
            events.add("focus:" + command.direction() + ":" + command.steps());
        }
    }
}
