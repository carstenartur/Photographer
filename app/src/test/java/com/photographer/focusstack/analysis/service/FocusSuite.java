package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusBenchmarkPlan.Label;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockMultipartFile;

import static com.photographer.focusstack.analysis.service.FocusStudy.require;

/** Local, explicitly requested comparison on short ordered series. Never downloads study data. */
final class FocusSuite {
    record Scene(String id, List<String> criteria, FocusBenchmarkPlan plan) {
        Scene {
            require(id.matches("[a-zA-Z0-9][a-zA-Z0-9_-]*"), "Invalid scene ID");
            require(criteria.size() == plan.regions().size(), "One criterion per region");
            require(plan.frames().size() <= FocusStackCoverage.MAX_FRAMES, "Use benchmark for long series");
        }
    }

    static Scene[] readScenes(Path source) throws Exception {
        var scenes = FocusPilot.read(source, Scene[].class);
        require(scenes.length > 0, "Empty suite");
        var ids = new HashSet<String>();
        var hashes = new HashSet<String>();
        for (var scene : scenes) {
            require(ids.add(scene.id), "Duplicate scene");
            for (var frame : scene.plan.frames()) require(hashes.add(frame.sha256()), "Image reused across scenes");
        }
        return scenes;
    }

    static Path run(Path source) throws Exception {
        var scenes = readScenes(source);
        Path root = source.toAbsolutePath().getParent();
        Path out = Files.createTempDirectory(root, "suite-");
        Path protocol = Files.copy(source, out.resolve("suite.json"));
        var sourcePacket = new FocusReview(out.resolve("source"));
        var comparison = new FocusReview(out.resolve("comparison"));
        var runner = new FocusReplay(out, new FocusStudy.Settings(64, FocusScan.THRESHOLD, 10_000, 3, 50));
        var timings = new ArrayList<String>();
        timings.add("scene,mode,selection,fullCount,selectedCount,fullMedianNs,selectedTotalMedianNs,savingNs");
        var table = new ArrayList<String>();
        table.add("scene,method,frames,advice,status,subset,missing,uncertain,output");
        for (var scene : scenes) {
            Path dir = Files.createDirectory(out.resolve(scene.id));
            FocusBenchmark.run(scene.plan, root, dir, true);
            var report = FocusPilot.read(dir.resolve("report.json"), FocusBenchmark.Report.class);
            verifyPrefixes(scene, dir, runner, report);
            for (var entry : report.methods().entrySet()) {
                var method = entry.getValue();
                var d = method.decision();
                var name = method.outputs().get("selected");
                var f = name == null ? null : report.fusions().get(name);
                table.add(String.join(",", scene.id, entry.getKey(), Integer.toString(d.observed().size()),
                        Objects.toString(d.advice(), ""), d.status(), Integer.toString(d.selected().size()),
                        f == null ? "" : Integer.toString(f.missingDetails().size()),
                        f == null ? "" : Integer.toString(f.uncertainDetails().size()), Objects.toString(name, "")));
            }
            timings(scene, report, timings);
            crops(scene, dir, report, sourcePacket, comparison);
            FocusRegionScores.write(scene.plan(), dir, report);
        }
        Files.write(out.resolve("selections.csv"), table);
        Files.write(out.resolve("timings.csv"), timings);
        String hash = FocusStudy.hash(protocol);
        FocusPilot.write(out.resolve("source-key.json"), sourcePacket.finish(hash));
        FocusPilot.write(out.resolve("comparison-key.json"), comparison.finish(hash));
        return out;
    }

    private static void timings(Scene scene, FocusBenchmark.Report report, List<String> rows) {
        for (var mode : List.of(FocusFusion.PIXEL, FocusFusion.REGIONAL, FocusFusion.ADAPTIVE)) {
            boolean pixel = mode == FocusFusion.PIXEL;
            var full = report.fusions().get(pixel ? "full" : mode.name() + "-full");
            for (String name : List.of("SML", "SML_BRACKET")) {
                var method = report.methods().get(name);
                String output = pixel ? method.outputs().get("selected") : mode.name() + "-" + name;
                var selected = output == null ? null : report.fusions().get(output);
                Long total = selected == null ? null : FocusBenchmark.selectedTotal(method, selected);
                rows.add(String.join(",", scene.id, mode.name(), name, Integer.toString(full.frames().size()),
                        Integer.toString(method.decision().selected().size()), Long.toString(full.medianNs()),
                        Objects.toString(total, ""), total == null ? "" : Long.toString(full.medianNs() - total)));
            }
        }
    }

    private static Map<String, FocusReview.Vote> votes(Path out, String name) throws Exception {
        var key = FocusPilot.read(out.resolve(name + "-key.json"), FocusReview.Packet.class);
        require(key.parentSha256().equals(FocusStudy.hash(out.resolve("suite.json"))), "Suite changed");
        return FocusReview.read(out.resolve(name), key, name.equals("source"));
    }

    /** Reuse the original input directory so relative frame paths still resolve. Never replace a plan. */
    static Path labels(Path out) throws Exception {
        var ratings = votes(out, "source");
        var reviewed = new ArrayList<Scene>();
        for (var scene : FocusPilot.read(out.resolve("suite.json"), Scene[].class)) {
            var plan = scene.plan;
            var rows = new ArrayList<List<Label>>();
            for (int d = 0; d < plan.regions().size(); d++) {
                var row = new ArrayList<Label>();
                for (int i = 0; i < plan.frames().size(); i++) {
                    var vote = ratings.get(FocusReview.key(scene.id, d, Integer.toString(i)));
                    require(vote != null, "Missing source");
                    row.add(Label.valueOf(vote.consensus().iterator().next().name()));
                }
                rows.add(row);
            }
            reviewed.add(new Scene(scene.id, scene.criteria, new FocusBenchmarkPlan(plan.revision(), plan.frames(),
                    plan.crop(), plan.regions(), plan.trials(), rows, plan.targets())));
        }
        Path path = out.resolveSibling(out.getFileName() + "-reviewed.json");
        FocusPilot.write(path, reviewed);
        return path;
    }

    /** Keep both votes. A comparison without a positive source cannot establish preservation. */
    static void review(Path out) throws Exception {
        var findings = votes(out, "comparison");
        var key = FocusPilot.read(out.resolve("comparison-key.json"), FocusReview.Packet.class);
        var consensus = new TreeMap<String, Set<FocusReview.Finding>>();
        for (var item : key.items()) {
            var value = findings.get(item.id()).consensus();
            require(item.referenceSha256() != null || value.contains(FocusReview.Finding.INDETERMINATE),
                    "Missing sharp reference requires INDETERMINATE");
            consensus.put(item.id(), value);
        }
        FocusPilot.write(out.resolve("review.json"), Map.of("votes", findings, "consensus", consensus));
    }

    /** Exercise the production controller on each prefix and cross-check the offline tile baseline. */
    private static void verifyPrefixes(Scene scene, Path dir, FocusReplay runner, FocusBenchmark.Report report)
            throws Exception {
        var tiles = Arrays.stream(FocusScan.indices(scene.plan, 64)).boxed().toList();
        var images = new ArrayList<MockMultipartFile>();
        var prefixes = new ArrayList<FocusStackCoverage.Report>();
        var baseline = report.methods().get("TILE_64").decision();
        long bytes = 0;
        for (int i = 0; i < scene.plan.frames().size(); i++) {
            Path path = FocusBenchmarkPlan.image(dir.resolve("frames"), i);
            bytes += Files.size(path);
            require(bytes <= 50L * 1024 * 1024, "Reduce crop size to stay within the pilot budget");
            images.add(new MockMultipartFile("images", "frame.png", "image/png", Files.readAllBytes(path)));
            var prefix = runner.request(images, tiles);
            prefixes.add(prefix);
            Integer expected = baseline.advice() != null && baseline.advice() <= i + 1 ? baseline.advice() : null;
            require(Objects.equals(expected, prefix.firstCoveredPrefixLength()), "Prefix differs from offline scan");
        }
        var full = prefixes.getLast();
        require(full.subsetStatus().equals(baseline.status())
                && full.selectedFrames().stream().sorted().toList().equals(baseline.selected())
                && full.greedyFrames().stream().sorted().toList().equals(baseline.greedy()), "Subset mismatch");
        FocusPilot.write(dir.resolve("prefixes.json"), prefixes);
    }

    private static void crops(Scene scene, Path dir, FocusBenchmark.Report report,
                              FocusReview sources, FocusReview outputs) throws Exception {
        var details = new ArrayList<FocusStudy.Detail>();
        var refs = new ArrayList<Path>();
        var plan = scene.plan;
        for (int d = 0; d < plan.regions().size(); d++) {
            var box = plan.regions().get(d);
            details.add(new FocusStudy.Detail(scene.criteria.get(d), box, null));
            int first = plan.labels() == null ? -1 : plan.labels().get(d).indexOf(Label.SHARP);
            Path ref = null;
            if (first >= 0) {
                var image = ImageIO.read(FocusBenchmarkPlan.image(dir.resolve("frames"), first).toFile());
                ref = Files.write(dir.resolve("reference-" + d + ".png"), FocusReplay.png(box.extract(image)));
            }
            refs.add(ref);
        }
        for (int i = 0; i < plan.frames().size(); i++) {
            var image = ImageIO.read(FocusBenchmarkPlan.image(dir.resolve("frames"), i).toFile());
            for (int d = 0; d < details.size(); d++) {
                sources.add(scene.id, d, details.get(d), Integer.toString(i), image, null);
            }
        }
        for (var entry : report.fusions().entrySet()) {
            String name = entry.getKey();
            Path file = dir.resolve(name + ".png");
            require(FocusStudy.hash(file).equals(entry.getValue().pngSha256()), "Fusion changed");
            BufferedImage image = ImageIO.read(file.toFile());
            for (int d = 0; d < details.size(); d++) {
                outputs.add(scene.id, d, details.get(d), name, image, refs.get(d));
            }
        }
    }
}
