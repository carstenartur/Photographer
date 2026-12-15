package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.State;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** Local files only. See docs/portrait-focus-stack.md for provenance, hashes and limitations. */
@EnabledIfSystemProperty(named = "portrait.focus.data", matches = ".+")
class PortraitFocusReplayTest {
    private final Path data = Path.of(System.getProperty("portrait.focus.data"));

    private List<OriginalFrame> inputs(String name) {
        if (name.startsWith("scene") || name.equals("st14")) {
            return IntStream.range(0, 9).mapToObj(i -> new OriginalFrame(name, data.resolve(
                    name.equals("st14") ? "inputs/st14/" + i + ".png" : name + "/frame" + i + ".jpg"))).toList();
        }
        String suffix = name.startsWith("aymaz") ? ".bmp" : ".jpg";
        return List.of("A", "B").stream().map(letter -> new OriginalFrame(name,
                data.resolve("pairs/" + name + "_" + letter + suffix))).toList();
    }

    @Test
    void compareAgainstTheSameReferenceWithFinishingOff() throws IOException {
        var budget = new RawDecodeBudget(2, 1024L << 20);
        var processor = new PortraitProcessor(new StackFileProcessor(budget), budget);
        try (var runs = new PrintWriter(Files.newBufferedWriter(Path.of("target/portrait-focus.csv")));
             var patches = new PrintWriter(Files.newBufferedWriter(Path.of("target/portrait-patches.csv")))) {
            runs.println("series,pin,reference,donors,changed,improved,retained,soft,uncertain");
            patches.println("series,pin,mode,region,referenceMAE,outputMAE,referenceSML,outputSML,targetSML");
            for (String name : List.of("aymaz_01", "st14", "lytro_07", "tsai_03", "tsai_04", "aymaz_13", "scene6", "scene7")) {
                var files = inputs(name);
                for (int pin : new int[]{0, 1, files.size()}) {
                    processor.process(files, pin, new Settings(0, 0, 100, false, true, Map.of()), (base, out, report) -> {
                        var areas = report.focusAreas();
                        assertEquals(8, areas.size());
                        long donors = report.frames().stream().filter(f -> f.use() == Use.CONTRIBUTED).count();
                        long gained = areas.stream().filter(a -> a.state() == State.IMPROVED).count();
                        long kept = areas.stream().filter(a -> a.state() == State.RETAINED).count();
                        long soft = areas.stream().filter(a -> a.state() == State.SOFT).count();
                        runs.printf("%s,%d,%d,%d,%d,%d,%d,%d,%d%n", name, pin, report.reference(), donors,
                                report.blendedPixels(), gained, kept, soft, areas.size() - gained - kept - soft);
                        if (name.equals("aymaz_13")) assertEquals(0, report.blendedPixels());
                        measure(patches, name, pin, true, base, out);
                    });
                    if (name.equals("aymaz_01") || name.equals("st14")) {
                        processor.process(files, pin, new Settings(0, 0, 100, false),
                                (base, out, report) -> measure(patches, name, pin, false, base, out));
                    }
                }
            }
            assertFalse(runs.checkError() || patches.checkError());
        }
    }

    // Manually placed patches and fixed comparisons. Do not query the selector or its landmarks.
    private void measure(PrintWriter csv, String name, int pin, boolean stack, BufferedImage base, BufferedImage out)
            throws IOException {
        if (name.equals("aymaz_01")) {
            patch(csv, name, pin, stack, base, out, "left", 261, 216, "pairs/aymaz_01_B.bmp");
            patch(csv, name, pin, stack, base, out, "right", 392, 214, "pairs/aymaz_01_A.bmp");
        } else if (name.equals("st14")) {
            String center = "inputs/st14/4.png";
            patch(csv, name, pin, stack, base, out, "left", 343, 120, center);
            patch(csv, name, pin, stack, base, out, "right", 411, 114, center);
            patch(csv, name, pin, stack, base, out, "nose", 374, 147, center);
            patch(csv, name, pin, stack, base, out, "mouth", 376, 179, center);
            patch(csv, name, pin, stack, base, out, "hair", 384, 40, center);
            patch(csv, name, pin, stack, base, out, "ear", 464, 149, center);
        }
    }

    private void patch(PrintWriter csv, String name, int pin, boolean stack, BufferedImage base, BufferedImage out,
                       String region, int cx, int cy, String comparison) throws IOException {
        var target = ImageIO.read(data.resolve(comparison).toFile());
        double before = 0, after = 0, initial = 0, result = 0, expected = 0;
        for (int y = cy - 8; y < cy + 8; y++) {
            for (int x = cx - 12; x < cx + 12; x++) {
                double level = green(target, x, y);
                before += Math.abs(green(base, x, y) - level);
                after += Math.abs(green(out, x, y) - level);
                initial += laplacian(base, x, y);
                result += laplacian(out, x, y);
                expected += laplacian(target, x, y);
            }
        }
        csv.printf(Locale.ROOT, "%s,%d,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f%n", name, pin, stack ? "stack" : "protected",
                region, before / 384, after / 384, initial / 384, result / 384, expected / 384);
        if (stack && name.equals("aymaz_01")) {
            if (before == 0) assertEquals(0, after);
            else assertTrue(after < .5 * before);
        }
    }

    private static int green(BufferedImage image, int x, int y) {
        return image.getType() == BufferedImage.TYPE_BYTE_GRAY ? image.getRaster().getSample(x, y, 0)
                : image.getRGB(x, y) >> 8 & 255;
    }

    private static int laplacian(BufferedImage image, int x, int y) {
        int twice = 2 * green(image, x, y);
        return Math.abs(twice - green(image, x - 1, y) - green(image, x + 1, y))
                + Math.abs(twice - green(image, x, y - 1) - green(image, x, y + 1));
    }
}
