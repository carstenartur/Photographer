package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.controller.AnalysisController;
import com.photographer.focusstack.analysis.service.FocusStackCoverage.Report;
import com.photographer.focusstack.analysis.service.FocusStudy.Series;
import com.photographer.focusstack.analysis.service.FocusStudy.Settings;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static com.photographer.focusstack.analysis.service.FocusStudy.require;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Offline multipart dispatch through the production endpoint. No camera, server or credentials. */
final class FocusReplay {
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new AnalysisController(null, null, null, new ImageJProcessor(), null)).build();
    private final Path dir;
    private final Settings settings;

    FocusReplay(Path dir, Settings settings) {
        this.dir = dir;
        this.settings = settings;
    }

    record Timing(long selectionNs, long mergeNs, long totalNs) {}
    record Workflow(List<Integer> frames, List<Timing> trials, long medianTotalNs, String pngSha256) {}
    record Run(List<Integer> tiles, List<Report> prefixes, Integer advice, List<Long> fullSelectionNs,
               List<String> exportedSha256, Map<String, Workflow> workflows) {}
    private record Replay(List<Report> prefixes, Integer advice, long toAdviceNs, long selectAllNs) {}

    private Replay measure(Series series, List<Integer> tiles, Path export) throws Exception {
        var images = new ArrayList<MockMultipartFile>();
        var prefixes = new ArrayList<Report>();
        Integer advice = null;
        long prepare = 0, requests = 0, toAdvice = 0, last = 0, bytes = 0;
        for (var frame : series.frames()) {
            long start = System.nanoTime();
            byte[] data = png(frame.registered(dir, series.crop()));
            bytes += data.length;
            require(bytes <= settings.uploadMiB() * 1024L * 1024, "Crop exceeds the frozen upload limit");
            images.add(new MockMultipartFile("images", "frame.png", "image/png", data));
            prepare += System.nanoTime() - start;

            start = System.nanoTime();
            Report result = request(images, tiles);
            last = System.nanoTime() - start;
            requests += last;
            prefixes.add(result);
            if (advice == null && result.firstCoveredPrefixLength() != null) {
                advice = images.size();
                toAdvice = prepare + requests;
            }
            if (export != null) Files.write(export.resolve("%03d.png".formatted(images.size() - 1)), data);
        }
        return new Replay(prefixes, advice, toAdvice, prepare + last);
    }

    Report request(List<MockMultipartFile> images, List<Integer> tiles) throws Exception {
        var post = multipart("/api/v1/analysis/focus-coverage")
                .param("blockSize", Integer.toString(settings.blockSize()))
                .param("threshold", Double.toString(settings.threshold()))
                .param("maxSearchNodes", Integer.toString(settings.maxSearchNodes()));
        tiles.forEach(tile -> post.param("tiles", tile.toString()));
        images.forEach(post::file);
        var response = mvc.perform(post).andExpect(status().isOk()).andReturn().getResponse();
        return FocusPilot.JSON.readValue(response.getContentAsByteArray(), Report.class);
    }

    static Map<String, List<Integer>> selections(int count, Integer advice, Report full) {
        var result = new LinkedHashMap<String, List<Integer>>();
        var all = IntStream.range(0, count).boxed().toList();
        result.put("full", all);
        if (advice != null) result.put("prefix", all.subList(0, advice));
        if (!"UNCOVERED".equals(full.subsetStatus())) {
            result.put("greedy", full.greedyFrames().stream().sorted().toList());
            result.put("selected", full.selectedFrames().stream().sorted().toList());
        }
        return result;
    }

    Run run(Series series, Path results) throws Exception {
        var tiles = series.tiles(settings.blockSize());
        Path export = series.fiji() && results != null ? Files.createDirectory(results.resolve("frames")) : null;
        var warmup = measure(series, tiles, export);
        if (results == null) return new Run(tiles, warmup.prefixes, warmup.advice, List.of(), List.of(), Map.of());

        var exported = new ArrayList<String>();
        if (export != null) {
            for (int i = 0; i < series.frames().size(); i++) {
                exported.add(FocusStudy.hash(export.resolve("%03d.png".formatted(i))));
            }
        }
        var selectionTimes = new ArrayList<Long>();
        var selections = selections(series.frames().size(), warmup.advice, warmup.prefixes.getLast());
        var hashes = new LinkedHashMap<String, String>();
        var trials = new LinkedHashMap<String, List<Timing>>();
        var order = new ArrayList<>(selections.keySet());
        for (String name : order) {
            var bytes = merge(series, selections.get(name));
            hashes.put(name, FocusStudy.hash(Files.write(results.resolve(name + ".png"), bytes)));
            trials.put(name, new ArrayList<>());
        }
        for (int i = 0; i < settings.repetitions(); i++) {
            var trial = measure(series, tiles, null);
            require(warmup.prefixes.equals(trial.prefixes), "Coverage changed between trials");
            selectionTimes.add(trial.selectAllNs);
            Collections.rotate(order, 1);
            for (String name : order) {
                long overhead = switch (name) {
                    case "full" -> 0;
                    case "prefix" -> trial.toAdviceNs;
                    default -> trial.selectAllNs;
                };
                long start = System.nanoTime();
                byte[] bytes = merge(series, selections.get(name));
                long elapsed = System.nanoTime() - start;
                require(java.util.Arrays.equals(bytes, Files.readAllBytes(results.resolve(name + ".png"))),
                        "Fusion changed between trials");
                trials.get(name).add(new Timing(overhead, elapsed, overhead + elapsed));
            }
        }
        var workflows = new LinkedHashMap<String, Workflow>();
        trials.forEach((name, samples) -> {
            long median = samples.stream().mapToLong(Timing::totalNs).sorted().toArray()[samples.size() / 2];
            workflows.put(name, new Workflow(selections.get(name), samples, median, hashes.get(name)));
        });
        return new Run(tiles, warmup.prefixes, warmup.advice, selectionTimes, exported, workflows);
    }

    // Same streaming colour merger as StackFileProcessor. Register each RAW before adding it.
    private byte[] merge(Series s, List<Integer> frames) throws Exception {
        ImageJStackMerger.ColorAccumulator accumulator = null;
        for (int index : frames) {
            BufferedImage image = s.frames().get(index).registered(dir, s.crop());
            if (accumulator == null) accumulator = new ImageJStackMerger.ColorAccumulator(image);
            accumulator.add(image);
        }
        if (accumulator == null) throw new IllegalArgumentException("Empty selection");
        return png(accumulator.image());
    }

    static byte[] png(BufferedImage image) throws Exception {
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(image, "png", bytes), "No PNG writer");
        return bytes.toByteArray();
    }
}
