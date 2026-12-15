package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** Offline replay on locally supplied research images. Only measurements leave the test directory. */
@EnabledIfSystemProperty(named = "portrait.data", matches = ".+")
class PortraitReplayTest {
    private static final Settings DEFAULTS = new Settings(35, 0, 70, false);
    // Manually marked eye and mouth centres in original 640 x 480 FEI references 11..15.
    private static final int[][] CENTRES = {
            {293, 210, 377, 211, 332, 292}, {282, 204, 370, 201, 328, 295},
            {292, 201, 382, 207, 332, 301}, {274, 214, 365, 217, 313, 305},
            {273, 202, 358, 199, 321, 290}
    };
    private final Path data = Path.of(System.getProperty("portrait.data"));
    private final RawDecodeBudget budget = new RawDecodeBudget(2, 1024L << 20);
    private final PortraitProcessor processor = new PortraitProcessor(new StackFileProcessor(budget), budget);
    @TempDir Path temp;

    @Test
    void replay() throws IOException {
        try (var out = new PrintWriter(Files.newBufferedWriter(Path.of("target/portrait-replay.csv")))) {
            out.println("series,outcome,reference,donors,blended,edgeSamples,blocked,clipped,changed,cornerChanges,manualChanges,mseBefore,mseAfter");
            for (int id = 1; id <= Integer.getInteger("portrait.count", 50); id++) {
                String prefix = "fei/" + id + "-";
                var files = List.of("11", "12", "13", "14", "05").stream()
                        .map(number -> frame(data.resolve(prefix + number + ".jpg"))).toList();
                replay(out, "fei-" + id, files, 1, id, null, DEFAULTS);
                var clean = ImageIO.read(files.getFirst().path().toFile());
                for (String kind : List.of("noise", "blur", "phase")) {
                    var controlled = new ArrayList<OriginalFrame>();
                    var random = new Random(20261215L + id);
                    for (int i = 0; i < (kind.equals("phase") ? 4 : kind.equals("blur") ? 2 : 5); i++) {
                        var path = temp.resolve(i + ".png");
                        ImageIO.write(perturb(clean, kind, i, random), "png", path.toFile());
                        controlled.add(frame(path));
                    }
                    replay(out, kind + "-" + id, controlled, 1, 0, clean, new Settings(0, 0, 70, kind.equals("phase")));
                }
                out.flush();
            }
            for (String dir : List.of("default", "2015-10-15-15-14", "changeLighting", "multi_face")) {
                for (int i = 0; i < (dir.equals("changeLighting") ? 2 : 3); i++) {
                    var files = IntStream.rangeClosed(5 * i + 1, 5 * i + 5)
                            .mapToObj(k -> frame(data.resolve(dir).resolve(String.format(Locale.ROOT, "%02d.png", k)))).toList();
                    replay(out, dir + "-" + i, files, 0, 0, null, DEFAULTS);
                }
            }
            assertFalse(out.checkError());
        }
    }

    private static OriginalFrame frame(Path file) {
        assertTrue(Files.isRegularFile(file), file.toString());
        return new OriginalFrame(file.getFileName().toString(), file);
    }

    private void replay(PrintWriter out, String name, List<OriginalFrame> files, int pin, int id,
                        BufferedImage truth, Settings settings) throws IOException {
        try {
            processor.process(files, pin, settings, (original, result, report) -> {
                assertFalse(name.startsWith("multi_face"), name);
                if (pin > 0) assertEquals(pin, report.reference());
                int changed = 0, corners = 0;
                long before = 0, after = 0;
                for (int y = 0; y < result.getHeight(); y++) {
                    for (int x = 0; x < result.getWidth(); x++) {
                        int a = settings.doubleSize() ? bilinear(original, x, y) : original.getRGB(x, y);
                        int b = result.getRGB(x, y);
                        if (a != b) {
                            changed++;
                            if ((x < 50 || x >= result.getWidth() - 50) && (y < 50 || y >= result.getHeight() - 50)) corners++;
                        }
                        if (truth != null && x >= 220 && x < 420 && y >= 120 && y < 340) {
                            int target = truth.getRGB(x, y);
                            before += squaredError(target, a);
                            after += squaredError(target, b);
                        }
                    }
                }
                int manual = -1;
                if (id >= 11 && id <= 15) {
                    manual = 0;
                    var centres = CENTRES[id - 11];
                    for (int i = 0; i < centres.length; i += 2) {
                        for (int y = centres[i + 1] - 5; y < centres[i + 1] + 5; y++) {
                            for (int x = centres[i] - 8; x < centres[i] + 8; x++) {
                                if (original.getRGB(x, y) != result.getRGB(x, y)) manual++;
                            }
                        }
                    }
                }
                long donors = report.frames().stream().filter(f -> f.use() == Use.CONTRIBUTED).count();
                out.printf(Locale.ROOT, "%s,ok,%d,%d,%d,%d,%d,%d,%d,%d,%s,%s,%s%n", name, report.reference(), donors,
                        report.blendedPixels(), report.rejectedEdges(), report.rejectedChanges(), report.clippedPixels(), changed, corners,
                        manual < 0 ? "" : manual, truth == null ? "" : before / 132000., truth == null ? "" : after / 132000.);
                if (id > 0) assertEquals(0, corners, name);
                if (manual >= 0) assertEquals(0, manual, name);
            });
        } catch (IllegalArgumentException ex) {
            String message = ex.getMessage();
            if (name.startsWith("multi_face")) assertTrue(message.startsWith("Multiple faces"), message);
            else if (!message.startsWith("No usable") && !message.startsWith("Too little subpixel")) throw ex;
            out.println(name + "," + message + ",,,,,,,,,,,");
        }
    }

    private static BufferedImage perturb(BufferedImage image, String kind, int i, Random random) {
        int step = kind.equals("phase") ? 2 : 1;
        var result = new BufferedImage(image.getWidth() / step, image.getHeight() / step, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < result.getHeight(); y++) {
            for (int x = 0; x < result.getWidth(); x++) {
                int rgb = step == 2 ? image.getRGB(2 * x + i % 2, 2 * y + i / 2) : image.getRGB(x, y);
                if (kind.equals("noise")) {
                    int noisy = 0;
                    for (int s = 0; s <= 16; s += 8) {
                        int level = (rgb >> s & 255) + (int) Math.round(6 * random.nextGaussian());
                        noisy |= Math.clamp(level, 0, 255) << s;
                    }
                    rgb = noisy;
                } else if (kind.equals("blur") && i == 0 && x > 0 && y > 0
                        && x < image.getWidth() - 1 && y < image.getHeight() - 1) {
                    rgb = 0;
                    for (int s = 0; s <= 16; s += 8) {
                        int sum = 0;
                        for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++)
                            sum += image.getRGB(x + k, y + j) >> s & 255;
                        rgb |= (sum + 4) / 9 << s;
                    }
                }
                result.setRGB(x, y, rgb);
            }
        }
        return result;
    }

    private static int squaredError(int a, int b) {
        int sum = 0;
        for (int s = 0; s <= 16; s += 8) {
            int d = (a >> s & 255) - (b >> s & 255);
            sum += d * d;
        }
        return sum;
    }

    private static int bilinear(BufferedImage image, int x, int y) {
        int u = x / 2, v = y / 2;
        int a = Math.min(image.getWidth() - 1, u + x % 2), b = Math.min(image.getHeight() - 1, v + y % 2);
        return mean(mean(image.getRGB(u, v), image.getRGB(a, v)), mean(image.getRGB(u, b), image.getRGB(a, b)));
    }

    private static int mean(int a, int b) {
        return (a | b) - (((a ^ b) & 0xfefefe) >>> 1);
    }
}
