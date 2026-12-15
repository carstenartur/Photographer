package com.photographer.focusstack.analysis.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Optional geometric diagnostic on an ordered directory of independent camera JPEGs. */
@EnabledIfSystemProperty(named = "focus.registration.replay", matches = ".+")
class FocusRegistrationReplayTest {
    @Test
    void measureMatchedPixelsBeforeAndAfterRegistration() throws Exception {
        try (var paths = Files.list(Path.of(System.getProperty("focus.registration.replay")))) {
            var files = paths.filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jpg"))
                    .sorted().toList();
            assertTrue(files.size() >= 2);
            var first = ImageIO.read(files.getFirst().toFile());
            int w = first.getWidth(), h = first.getHeight();
            int[] reference = first.getRGB(0, 0, w, h, null, 0, w);
            var registration = new FocusRegistration(w, h);
            registration.estimate(reference);
            double sumBefore = 0, sumAfter = 0;
            int adjusted = 0;
            for (var file : files.subList(1, files.size())) {
                var image = ImageIO.read(file.toFile());
                assertEquals(w, image.getWidth());
                assertEquals(h, image.getHeight());
                int[] rgb = image.getRGB(0, 0, w, h, null, 0, w);
                var map = registration.estimate(rgb);
                int[] local = registration.locallyAdjusted() ? new int[w] : null;
                if (local != null || !map.equals(FocusRegistration.Mapping.IDENTITY)) adjusted++;
                double before = 0, after = 0;
                long count = 0;
                for (int y = 0; y < h; y += 3) {
                    if (local != null) {
                        System.arraycopy(rgb, y * w, local, 0, w);
                        registration.correctRow(rgb, local, y);
                    }
                    double v = map.sourceY(y, h);
                    if (v < 0 || v > h - 1) continue;
                    for (int x = 0; x < w; x += 3) {
                        double u = map.sourceX(x, w);
                        if (u < 0 || u > w - 1) continue;
                        int p = y * w + x;
                        double expected = grey(reference[p]);
                        before += Math.abs(expected - grey(rgb[p]));
                        after += Math.abs(expected - (local == null ? sample(rgb, u, v, w, h) : grey(local[x])));
                        count++;
                    }
                }
                assertTrue(count > 0);
                sumBefore += before / count;
                sumAfter += after / count;
                System.out.printf(Locale.ROOT, "%s %s %.4f -> %.4f%n", file.getFileName(), local == null ? map : "local",
                        before / count, after / count);
            }
            int pairs = files.size() - 1;
            System.out.printf(Locale.ROOT, "Adjusted %d/%d, mean absolute luma difference %.4f -> %.4f%n",
                    adjusted, pairs, sumBefore / pairs, sumAfter / pairs);
        }
    }

    private static double sample(int[] rgb, double x, double y, int width, int height) {
        int i = (int) y * width + (int) x;
        int right = x < width - 1 ? i + 1 : i;
        int down = y < height - 1 ? width : 0;
        double u = x - (int) x, v = y - (int) y;
        return (1 - v) * ((1 - u) * grey(rgb[i]) + u * grey(rgb[right]))
                + v * ((1 - u) * grey(rgb[i + down]) + u * grey(rgb[right + down]));
    }

    private static int grey(int rgb) {
        return (int) Math.round(.299 * (rgb >> 16 & 255) + .587 * (rgb >> 8 & 255) + .114 * (rgb & 255));
    }
}
