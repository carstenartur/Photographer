package com.photographer.focusstack.face.analysis;

import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.Area;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.State;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PortraitFocusStackTest {
    private static final PortraitFace FACE = new PortraitFace(new Point(120, 144), new Point(200, 144),
            new Point(160, 185), new Point(130, 222), new Point(190, 222));
    private static final Settings NEUTRAL = new Settings(0, 0, 100, false, true, Map.of());

    // Low and high spatial frequencies, with an independently blurred half on either side.
    private static BufferedImage pattern(boolean softLeft, boolean softRight) {
        var image = new BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 320; y++) {
            for (int x = 0; x < 320; x++) {
                double fine = (x < 160 ? softLeft : softRight) ? 2 : 18;
                int level = (int) Math.round(130 + 35 * Math.sin(.16 * x) + 35 * Math.cos(.12 * y)
                        + fine * Math.sin(1.5 * x) + fine * Math.cos(1.5 * y));
                image.setRGB(x, y, level * 0x10101);
            }
        }
        return image;
    }

    private static long error(BufferedImage actual, BufferedImage truth, Point p) {
        long error = 0;
        for (int y = (int) p.y() - 8; y < (int) p.y() + 8; y++) {
            for (int x = (int) p.x() - 8; x < (int) p.x() + 8; x++) {
                error += Math.abs((actual.getRGB(x, y) & 255) - (truth.getRGB(x, y) & 255));
            }
        }
        return error;
    }

    @Test
    void combinesOppositeFocusPlanesWithoutSofteningTheOtherEye() {
        var truth = pattern(false, false);
        var anchor = pattern(true, false);
        var stack = new PortraitFocusStack(anchor, FACE, NEUTRAL, 1);
        assertEquals(Use.CONTRIBUTED, stack.add(pattern(false, true), FACE, 2));
        var answer = stack.finish();
        assertEquals(Set.of(2), answer.contributors());
        var left = answer.areas().stream().filter(a -> a.area() == Area.LEFT_EYE).findFirst().orElseThrow();
        assertEquals(State.IMPROVED, left.state());
        assertEquals(2, left.peakFrame());
        var out = answer.result().image();
        assertTrue(error(out, truth, FACE.left()) < .25 * error(anchor, truth, FACE.left()));
        assertEquals(0, error(out, truth, FACE.right()));
        assertEquals(anchor.getRGB(15, 15), out.getRGB(15, 15));
        assertEquals(8, answer.areas().size());
    }

    @Test
    void changedLidAndMouthAreLockedEvenIfTheDonorIsSharperElsewhere() {
        var anchor = pattern(true, true);
        var other = pattern(false, false);
        for (int y = 120; y < 246; y++) {
            for (int x = 90; x < 195; x++) {
                if (y < 160 || y > 200) other.setRGB(x, y, 0);
            }
        }
        var stack = new PortraitFocusStack(anchor, FACE, NEUTRAL, 1);
        stack.add(other, FACE, 2);
        var out = stack.finish();
        assertEquals(0, error(out.result().image(), anchor, FACE.left()));
        assertEquals(0, error(out.result().image(), anchor, new Point(160, 222)));
        assertTrue(out.areas().stream().filter(a -> a.area() == Area.LEFT_EYE || a.area() == Area.MOUTH)
                .allMatch(a -> a.state() == State.MOTION));
    }

    @Test
    void duplicatesAndMissingTextureDoNotProveCoverage() {
        for (var image : new BufferedImage[]{pattern(false, false), new BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB)}) {
            var stack = new PortraitFocusStack(image, FACE, NEUTRAL, 2);
            assertEquals(Use.NOT_SHARPER, stack.add(image, FACE, 1));
            var answer = stack.finish();
            assertTrue(answer.contributors().isEmpty());
            assertEquals(0, answer.result().blendedPixels());
            assertTrue(answer.areas().stream().allMatch(a -> a.state() == State.NO_PEAK || a.state() == State.LOW_DETAIL));
        }
    }

    @Test
    void finishingDoesNotChangeTheCoverageDecision() {
        var original = pattern(true, false);
        var other = pattern(false, true);
        var neutral = new PortraitFocusStack(original, FACE, NEUTRAL, 1);
        var styled = new PortraitFocusStack(original, FACE, new Settings(90, 30, 100, false, true, Map.of()), 1);
        neutral.add(other, FACE, 2);
        styled.add(other, FACE, 2);
        assertEquals(neutral.finish().areas(), styled.finish().areas());
    }

    @Test
    void pinsEditedMarkersAndRejectsImplausibleOrIncompatibleInputs() {
        var original = pattern(true, false);
        var adjusted = new Settings(0, 0, 100, false, true, Map.of(Area.HAIR, new Point(172, 48)));
        var stack = new PortraitFocusStack(original, FACE, adjusted, 1);
        assertEquals(172, stack.finish().areas().stream().filter(a -> a.area() == Area.HAIR).findFirst().orElseThrow().x());
        assertThrows(InvalidPortrait.class, () -> new PortraitFocusStack(original, FACE,
                new Settings(0, 0, 100, false, true, Map.of(Area.NOSE, new Point(4, 4))), 1));
        assertThrows(InvalidPortrait.class, () -> new Settings(0, 0, 100, true, true, Map.of()));
        assertThrows(InvalidPortrait.class, () -> new Settings(0, 0, 0, false, true, Map.of()));
        assertEquals(Use.NO_FACE, stack.add(original, null, 2));
    }
}
