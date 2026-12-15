package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Time original JPEGs through the file service, including development, selection, re-reading and PNG encoding. */
@EnabledIfSystemProperty(named = "focus.area.replay", matches = ".+")
class FocusAreaReplayTest {
    static FocusRegions quadrants(FocusRegions areas) {
        int stride = areas.columns() * 2;
        var ids = new ArrayList<Integer>();
        for (int tile : areas.tiles()) {
            int start = 2 * (tile / areas.columns() * stride + tile % areas.columns());
            for (int offset : new int[]{0, 1, stride, stride + 1}) ids.add(start + offset);
        }
        return new FocusRegions(stride, areas.rows() * 2, ids);
    }

    @Test
    void compareWithPilot() throws Exception {
        Path input = Path.of(System.getProperty("focus.area.replay"));
        var processor = new StackFileProcessor(new RawDecodeBudget(0, 512L << 20));
        var rows = new ArrayList<String>();
        rows.add("scene,trial,grid,nanoseconds,frames,adjusted,indices,clearDetails");
        int number = 0;
        for (var scene : FocusSuite.readScenes(input.resolve("suite.json"))) {
            var dir = input.resolve(scene.id());
            var plan = scene.plan();
            assertEquals(new FocusStudy.Box(0, 0, 640, 896), plan.crop());
            var exact = new FocusRegions(10, 14, plan.regions().stream().map(b -> b.y() / 64 * 10 + b.x() / 64).toList());
            var coarse = new FocusRegions(8, 8, plan.regions().stream()
                    .map(b -> (b.y() + 32) / 112 * 8 + (b.x() + 32) / 80).toList());
            boolean split = Boolean.getBoolean("focus.quarters");
            var alternative = split ? quadrants(exact) : coarse;
            var report = FocusPilot.read(dir.resolve("report.json"), FocusBenchmark.Report.class);
            var expected = report.methods().get("SML").decision().selected();
            var files = new ArrayList<OriginalFrame>();
            for (var frame : plan.frames()) {
                var path = input.getParent().resolve(frame.file());
                assertEquals(frame.sha256(), FocusStudy.hash(path));
                files.add(new OriginalFrame(frame.file(), path));
            }
            byte[][] previous = new byte[3][];
            for (int trial = 0; trial <= 3; trial++) {
                for (int k = 0; k < 3; k++) {
                    int variant = (number + trial + k) % 3;
                    var grid = variant == 0 ? null : variant == 1 ? exact : alternative;
                    long start = System.nanoTime();
                    var result = processor.merge(files, FocusFusion.ADAPTIVE_AUTO, grid);
                    long elapsed = System.nanoTime() - start;
                    var indices = grid == null ? FocusDecisions.all(files.size()) : result.selection().indices();
                    if (variant == 1) assertEquals(expected, indices, scene.id());
                    if (trial > 0) {
                        assertArrayEquals(previous[variant], result.png());
                        long clear = plan.labels().stream().filter(row -> indices.stream()
                                .anyMatch(i -> row.get(i) == FocusBenchmarkPlan.Label.SHARP)).count();
                        rows.add(String.join(",", scene.id(), Integer.toString(trial),
                                List.of("all", "exact", split ? "quarters" : "coarse").get(variant), Long.toString(elapsed),
                                Integer.toString(result.frameCount()), Integer.toString(result.adjustedFrames()),
                                indices.stream().map(String::valueOf).collect(Collectors.joining(" ")), Long.toString(clear)));
                    }
                    previous[variant] = result.png();
                }
            }
            number++;
        }
        Path output = Files.createTempDirectory(Path.of("target"), "areas-").resolve("areas.csv");
        Files.write(output, rows);
        System.out.println("Area comparison " + output.toAbsolutePath());
    }
}
