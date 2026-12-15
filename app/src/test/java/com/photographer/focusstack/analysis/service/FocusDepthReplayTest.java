package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in test on the 21 mDFF test stacks. Depth chooses regions independently of RGB and focus scores. */
@EnabledIfSystemProperty(named = "focus.depth.replay", matches = ".+")
class FocusDepthReplayTest {
    private static final int WIDTH = 552, HEIGHT = 309;
    private static final int[] PERCENTILES = {10, 50, 90};
    private record Region(int tile, FocusStudy.Box box, float depth) {}

    @Test
    void compareAcrossDepths() throws Exception {
        Path input = Path.of(System.getProperty("focus.depth.replay"));
        var sums = Files.readAllLines(Path.of("../examples/focus-pilot/mdff.sha256"));
        assertEquals(42, sums.size());
        for (String line : sums) {
            var fields = line.split("  ");
            assertEquals(fields[0], FocusStudy.hash(input.resolve(fields[1])), fields[1]);
        }
        Path output = Files.createTempDirectory(Path.of("target"), "depth-").resolve("depth.csv");
        boolean split = Boolean.getBoolean("focus.quarters");
        var rows = new ArrayList<String>();
        rows.add("scene,grid,percentile,tile,medianDepth,status,selected,retainedGradient,mode,"
                + "adjusted,shiftAdjusted,shiftMae");
        for (int scene = 0; scene < 21; scene++) {
            var depth = read(input.resolve("disp" + scene + ".bin"));
            var stack = read(input.resolve("stack" + scene + ".bin"));
            var frames = IntStream.range(0, 10).mapToObj(i -> frame(stack)).toList();
            var layouts = List.of(regions(depth, 8, 8), regions(depth, 18, 10));
            var selections = new ArrayList<FocusRegions.Selection>();
            for (var layout : layouts) {
                var ids = layout.regions().stream().map(Region::tile).toList();
                var cells = new FocusRegions(layout.columns(), layout.rows(), ids);
                var grid = split ? FocusAreaReplayTest.quadrants(cells) : cells;
                selections.add(grid.select(frames.stream().map(grid::measure).toArray(double[][]::new)));
            }
            for (var mode : List.of(FocusFusion.ADAPTIVE, FocusFusion.ADAPTIVE_AUTO, FocusFusion.ADAPTIVE_FIXED)) {
                var base = mode.accumulator(frames.getFirst());
                var moved = mode.accumulator(frames.getFirst());
                for (int i = 0; i < frames.size(); i++) {
                    var image = frames.get(i);
                    base.add(image);
                    moved.add(i == 0 ? image : shift(image, i % 2 == 1 ? 3 : -3));
                }
                var original = base.image();
                var result = moved.image();
                for (int index = 0; index < layouts.size(); index++) {
                    var layout = layouts.get(index);
                    var selection = selections.get(index);
                    for (int d = 0; d < layout.regions().size(); d++) {
                        var r = layout.regions().get(d);
                        double retained = retained(frames, selection.indices(), r.box());
                        String grid = layout.columns() + "x" + layout.rows() + (split ? "/4" : "");
                        rows.add(String.join(",", Integer.toString(scene), grid,
                                Integer.toString(PERCENTILES[d]), Integer.toString(r.tile()), Float.toString(r.depth()),
                                selection.status().name(), Integer.toString(selection.indices().size()),
                                Double.toString(retained), mode.name(), Integer.toString(base.adjustedFrames()),
                                Integer.toString(moved.adjustedFrames()), Double.toString(error(original, result, r.box()))));
                    }
                }
            }
        }
        Files.write(output, rows);
        System.out.println("Depth comparison " + output.toAbsolutePath());
    }

    private static FloatBuffer read(Path path) throws Exception {
        return ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
    }

    private static BufferedImage frame(FloatBuffer values) {
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                image.setRGB(x, y, (int) values.get() << 16 | (int) values.get() << 8 | (int) values.get());
            }
        }
        return image;
    }

    private record Layout(int columns, int rows, List<Region> regions) {}

    private static Layout regions(FloatBuffer depth, int columns, int rows) {
        var eligible = new ArrayList<Region>();
        for (int i = 0; i < columns * rows; i++) {
            int x = i % columns, y = i / columns;
            int left = x * WIDTH / columns, top = y * HEIGHT / rows;
            var box = new FocusStudy.Box(left, top, (x + 1) * WIDTH / columns - left, (y + 1) * HEIGHT / rows - top);
            float[] values = new float[box.width() * box.height()];
            int n = 0;
            for (int row = box.y(); row < box.y() + box.height(); row++) {
                for (int col = box.x(); col < box.x() + box.width(); col++) {
                    float value = depth.get(row * WIDTH + col);
                    if (value > 0 && Float.isFinite(value)) values[n++] = value;
                }
            }
            if (5 * n < 4 * values.length) continue;
            Arrays.sort(values, 0, n);
            eligible.add(new Region(i, box, (values[(n - 1) / 2] + values[n / 2]) / 2));
        }
        assertTrue(eligible.size() >= 5);
        eligible.sort(Comparator.comparingDouble(Region::depth));
        var selected = Arrays.stream(PERCENTILES)
                .mapToObj(p -> eligible.get(Math.round(p * (eligible.size() - 1) / 100f))).toList();
        return new Layout(columns, rows, selected);
    }

    // Secondary source diagnostic only. This is neither an optical label nor a rating of the fused output.
    private static double retained(List<BufferedImage> frames, List<Integer> indices, FocusStudy.Box box) {
        double[] scores = frames.stream().mapToDouble(f ->
                FocusMeasures.TENENGRAD.score(FocusMeasures.luma(f, box))).toArray();
        return indices.stream().mapToDouble(i -> scores[i]).max().orElseThrow() / Arrays.stream(scores).max().orElseThrow();
    }

    private static BufferedImage shift(BufferedImage source, int offset) {
        var result = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) result.setRGB(x, y, source.getRGB(Math.clamp(x - offset, 0, WIDTH - 1), y));
        }
        return result;
    }

    // Compare each mode with its own unperturbed result, excluding replicated image edges.
    private static double error(BufferedImage first, BufferedImage second, FocusStudy.Box box) {
        double[][] a = FocusMeasures.luma(first, box), b = FocusMeasures.luma(second, box);
        double total = 0;
        for (int y = 0; y < box.height(); y++) {
            for (int x = 3; x < box.width() - 3; x++) total += Math.abs(a[y][x] - b[y][x]);
        }
        return total / (box.height() * (box.width() - 6));
    }
}
