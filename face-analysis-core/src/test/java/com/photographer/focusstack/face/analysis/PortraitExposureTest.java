package com.photographer.focusstack.face.analysis;

import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.Area;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

class PortraitExposureTest {
    private static final PortraitFace FACE = new PortraitFace(new Point(120, 144), new Point(200, 144),
            new Point(160, 185), new Point(130, 222), new Point(190, 222));

    // Known illumination, a dark hair patch, a bright cheek and a softer or sharper neck.
    private static BufferedImage bracket(int ev, boolean sharpNeck) {
        var image = PortraitSamples.create(320, 340);
        for (int y = 0; y < 340; y++) {
            for (int x = 0; x < 320; x++) {
                double smooth = .18 + .035 * Math.sin(.07 * x) + .025 * Math.cos(.08 * y);
                double texture = Math.sin(1.34 * x) * Math.cos(.17 * y);
                double light = smooth + (sharpNeck || y < 270 ? .043 : .002) * texture;
                if (y < 95) light = .006 + .0021 * texture;
                if (x > 215 && y > 175 && y < 211) light = .70 + .17 * texture;
                double exposed = Math.min(1, Math.scalb(light, ev));
                double srgb = exposed <= .0031308 ? exposed * 12.92 : 1.055 * Math.pow(exposed, 1 / 2.4) - .055;
                int value = (int) Math.round(srgb * 65535);
                for (int c = 0; c < 3; c++) image.getRaster().setSample(x, y, c, value);
            }
        }
        return image;
    }

    @Test
    void calibrationDistinguishesRealExposureCoverageAndNormalizesFocusComparison() {
        var shortFrame = new PortraitExposure(bracket(-1, false), -1).measure(FACE);
        var longFrame = new PortraitExposure(bracket(1, true), 1).measure(FACE);
        assertFalse(shortFrame.areas().get(Area.HAIR).shadows());
        assertTrue(longFrame.areas().get(Area.HAIR).shadows());
        assertTrue(longFrame.areas().get(Area.NECK).detail() > 5 * shortFrame.areas().get(Area.NECK).detail());
        assertEquals(shortFrame.areas().get(Area.NOSE).detail(), longFrame.areas().get(Area.NOSE).detail(), .1);
        assertEquals(shortFrame.level(), longFrame.level(), 1);
    }

    @Test
    void recoversNeckTextureWithoutClippingCheekOrReplacingTheBackground() {
        var anchor = bracket(-1, false);
        var donor = bracket(1, true);
        var stack = PortraitFocusStack.burst(anchor, FACE, 1, -1);
        assertEquals(Use.CONTRIBUTED, stack.addExposure(donor, FACE, 2, 1));
        var answer = stack.finish();
        var neck = answer.areas().stream().filter(a -> a.area() == Area.NECK).findFirst().orElseThrow();
        assertTrue(neck.fusedDetail() > .85 * neck.peakDetail(), neck.toString());
        assertTrue(neck.fusedDetail() > neck.referenceDetail() * 4);
        assertEquals(16, answer.result().image().getColorModel().getComponentSize(0));
        assertTrue(stack.liftedPixels() > 500);
        var output = answer.result().image().getRaster();
        var normalized = new PortraitExposure(anchor, -1).normal;
        assertEquals(normalized.getRaster().getSample(0, 0, 0), output.getSample(0, 0, 0));
        assertEquals(65535, donor.getRaster().getSample(218, 180, 0));
        assertTrue(output.getSample(218, 180, 0) < 63000);
        assertNotEquals(output.getSample(218, 180, 0), output.getSample(220, 180, 0));
    }

    @Test
    void recoversQuantizedShadowTextureButLocksAnAlteredExpression() {
        var anchor = bracket(-1, false);
        var donor = bracket(1, true);
        for (int y = 35; y < 88; y++) {
            for (int x = 130; x < 190; x++) anchor.setRGB(x, y, 0x0a0a0a);
        }
        for (int y = 118; y <= 166; y++) {
            for (int x = 82; x <= 158; x++) donor.setRGB(x, y, 0);
        }
        var original = new PortraitExposure(anchor, -1).normal;
        var stack = PortraitFocusStack.burst(anchor, FACE, 1, -1);
        stack.addExposure(donor, FACE, 2, 1);
        var result = stack.finish().result().image();
        assertEquals(original.getRGB(120, 144), result.getRGB(120, 144));
        assertEquals(original.getRGB(154, 60), original.getRGB(156, 60));
        assertTrue(Math.abs((result.getRGB(154, 60) & 255) - (result.getRGB(156, 60) & 255)) > 2);
    }

    @Test
    void preservesNeutralSubByteDifferencesAndTrueBlack() {
        var source = PortraitSamples.create(3, 1);
        source.getRaster().setPixel(1, 0, new int[] {3013, 3013, 3013});
        source.getRaster().setPixel(2, 0, new int[] {3029, 3029, 3029});
        var result = new PortraitExposure(source, 0).normal.getRaster();
        assertEquals(0, result.getSample(0, 0, 0));
        assertEquals(result.getSample(1, 0, 0), result.getSample(1, 0, 2));
        assertTrue(result.getSample(1, 0, 0) > 3013);
        assertTrue(result.getSample(2, 0, 0) > result.getSample(1, 0, 0));
    }
}
