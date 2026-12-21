package com.photographer.focusstack.face.analysis;

import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Fixed geometry isolates the fusion from detector drift. See examples/portrait-studio. */
class PortraitStudioTest {
    private static final PortraitFace FACE = new PortraitFace(new Point(301, 346), new Point(450, 347),
            new Point(392, 411), new Point(345, 495), new Point(438, 495));

    private static BufferedImage frame(int i, int ev) throws IOException {
        String path = "/studio/f" + i + "_" + ev + ".jpg";
        try (var input = PortraitStudioTest.class.getResourceAsStream(path)) {
            assertNotNull(input, path);
            var image = ImageIO.read(input);
            assertEquals(720, image.getWidth());
            assertEquals(864, image.getHeight());
            return image;
        }
    }

    private static BufferedImage stack(String name, boolean tone, boolean bracket, int texture) throws IOException {
        var anchor = frame(2, 0);
        var stack = tone ? PortraitFocusStack.burst(anchor, FACE, 3, 0)
                : new PortraitFocusStack(anchor, FACE, new Settings(texture, 0, 100, false, true, Map.of()), 3);
        for (int i = 0; i < 6; i++) {
            if (i == 2) continue;
            if (tone) stack.addExposure(frame(i, 0), FACE, i + 1, 0);
            else stack.add(frame(i, 0), FACE, i + 1);
        }
        if (bracket) {
            stack.addExposure(frame(2, -1), FACE, 7, -1);
            stack.addExposure(frame(2, 1), FACE, 8, 1);
        }
        var output = stack.finish();
        assertTrue(output.contributors().size() >= 3);
        if (bracket) assertTrue(output.contributors().containsAll(java.util.Set.of(7, 8)));
        var image = output.result().image();
        if (Boolean.getBoolean("portrait.studio.export")) {
            Path dir = Files.createDirectories(Path.of("target", "portrait-studio"));
            assertTrue(ImageIO.write(image, "png", dir.resolve(name + ".png").toFile()));
        }
        return image;
    }

    // Mean absolute RGB error against a separate pinhole render, in hand-marked patches.
    private static double mae(BufferedImage image, BufferedImage truth, int x, int y) {
        long sum = 0;
        for (int j = y - 20; j < y + 20; j++) {
            for (int i = x - 24; i < x + 24; i++) {
                int a = image.getRGB(i, j), b = truth.getRGB(i, j);
                for (int c = 0; c <= 16; c += 8) sum += Math.abs((a >> c & 255) - (b >> c & 255));
            }
        }
        return sum / (48. * 40 * 3);
    }

    @Test
    void improvesNearAndFarFeaturesWithoutSacrificingTheInFocusLid() throws IOException {
        var truth = frame(6, 0);
        var anchor = frame(2, 0);
        var fused = stack("focus2", false, false, 0);
        for (var point : new int[][]{{389, 421}, {296, 340}, {384, 489}, {172, 391}, {500, 384}}) {
            double before = mae(anchor, truth, point[0], point[1]);
            double after = mae(fused, truth, point[0], point[1]);
            assertTrue(after < .85 * before, () -> point[0] + "," + point[1] + " " + before + " -> " + after);
        }
        assertTrue(mae(fused, truth, 446, 344) <= mae(anchor, truth, 446, 344) + .1);
        assertEquals(0, mae(fused, anchor, 55, 55));
        var styled = stack("texture2", false, false, 50);
        assertTrue(mae(styled, fused, 296, 340) > .25);
    }

    @Test
    void separatesExposureContributionsFromTheToneCurve() throws IOException {
        var toned = stack("neutral2", true, false, 0);
        var hdr = stack("hdr2", true, true, 0);
        long changed = 0;
        for (int y = 0; y < hdr.getHeight(); y++) {
            for (int x = 0; x < hdr.getWidth(); x++) {
                if (hdr.getRGB(x, y) != toned.getRGB(x, y)) changed++;
            }
        }
        assertTrue(changed > 10000);
        assertEquals(0, mae(hdr, toned, 55, 55));
        assertEquals(16, hdr.getRaster().getSampleModel().getSampleSize(0));
    }
}
