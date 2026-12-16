package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.analysis.service.PortraitBurstReplayTest;
import com.photographer.focusstack.analysis.service.PortraitProcessor;
import com.photographer.focusstack.analysis.service.RawDecodeBudget;
import com.photographer.focusstack.analysis.service.StackFileProcessor;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/** Compare coverage forecasts with a reduced replay. All command timings and EV changes are synthetic. */
@EnabledIfSystemProperty(named = "portrait.burst.data", matches = ".+")
class PortraitPlanReplayTest {
    @TempDir Path temp;

    @Test
    void forecastAndRecheckReducedSelection() throws IOException {
        var data = Path.of(System.getProperty("portrait.burst.data"));
        var budget = new RawDecodeBudget(2, 256L << 20);
        var processor = new PortraitProcessor(new StackFileProcessor(budget), budget);
        var json = new ObjectMapper();
        var output = Files.createDirectories(Path.of("target/portrait-plan"));
        for (String scene : List.of("scene6", "scene7", "st14")) {
            var grid = new PortraitSequence.Grid(8, 1, List.of(0., -1.), 30);
            var spec = PortraitSequence.Spec.calibration(grid);
            var originals = new ArrayList<PortraitProcessor.Shot>();
            var frames = new ArrayList<CaptureRecipeService.FrameView>();
            for (int i = 0; i < grid.count(); i++) {
                int pos = grid.position(i);
                var input = data.resolve(scene.equals("st14") ? "inputs/st14/" + pos + ".png"
                        : "focus-scenes/" + scene + "/frame" + pos + ".jpg");
                var image = PortraitBurstReplayTest.simulate(ImageIO.read(input.toFile()), (int) grid.ev(i));
                var path = temp.resolve(i + ".png");
                assertTrue(ImageIO.write(image, "png", path.toFile()));
                String name = path.getFileName().toString();
                originals.add(new PortraitProcessor.Shot(new OriginalFrame(name, path), pos, grid.ev(i)));
                var time = new PortraitSequence.Timing(i, pos, i % 2 == 0 ? 1 : 0, 50, 20, 100, i * 500L, true, null);
                frames.add(new CaptureRecipeService.FrameView(name, name, Files.size(path), "", i, 0, i,
                        grid.ev(i), grid.ev(i), time));
            }
            var run = new CaptureRecipeService.RunRecord(scene, "test", "simulation", spec.recipe(), "",
                    "COMPLETED", null, frames, spec);
            var probes = processor.measure(originals);
            var trials = new ArrayList<String>();
            var plan = PortraitPlanner.solve(run, probes, new PortraitPlanner.Limits(3000, 12), indices -> {
                var gaps = processor.checkBurst(indices.stream().map(originals::get).toList(), PortraitPlanner.peaks(probes));
                trials.add(indices + " => " + gaps);
                return gaps;
            });
            Files.write(output.resolve(scene + "-trials.txt"), trials);
            Files.write(output.resolve(scene + ".json"), json.writeValueAsBytes(plan));
            if (!scene.equals("scene6")) {
                assertFalse(plan.ready(), scene);
                assertTrue(plan.missing().contains(scene.equals("st14") ? "NECK_SHADOWS" : "RIGHT_EYE_SHADOWS"));
                continue;
            }
            assertTrue(plan.ready(), plan::toString);
            var reduced = plan.indices().stream().map(originals::get).toList();
            assertTrue(reduced.size() < originals.size());
            var bundle = output.resolve(scene + ".zip");
            processor.renderBurst(reduced, bundle, json, PortraitPlanner.peaks(probes));
            try (var zip = new ZipFile(bundle.toFile()); var in = zip.getInputStream(zip.getEntry("report.json"))) {
                var report = json.readTree(in);
                assertEquals(9, report.required("focusAreas").size());
                assertEquals(reduced.size(), report.required("frames").size());
                assertTrue(report.required("liftedPixels").asLong() > 0);
                assertTrue(report.required("unresolvedAreas").isEmpty());
                Files.write(output.resolve(scene + "-report.json"), json.writeValueAsBytes(report));
            }
        }
    }
}
