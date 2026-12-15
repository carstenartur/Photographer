package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusStudy.Series;
import com.photographer.focusstack.analysis.service.FocusStudy.Split;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import javax.imageio.ImageIO;

import static com.photographer.focusstack.analysis.service.FocusStudy.hash;
import static com.photographer.focusstack.analysis.service.FocusStudy.require;

/** Only the packet directory goes to the readers. The decoding key stays with the coordinator. */
final class FocusReview {
    enum Finding { SHARP, BLURRED, INDETERMINATE, OK, LOST_LINE, LOST_LETTERING, LOST_DETAIL, HALO, SEAM, DOUBLE_EDGE }

    record Item(String series, int detail, String variant, String token, String pngSha256,
                String referenceSha256, Double contrast) {
        String id() {
            return key(series, detail, variant);
        }
    }

    record Vote(Set<Finding> first, Set<Finding> second) {
        Set<Finding> consensus() {
            return first.equals(second) ? first : Set.of(Finding.INDETERMINATE);
        }

        boolean has(Finding finding) {
            return consensus().contains(finding);
        }
    }

    record Sheet(Map<String, Set<Finding>> ratings) {}
    record Packet(String parentSha256, List<Item> items) {}

    private final Path folder;
    private final Path staging;
    private final List<Item> items = new ArrayList<>();
    private final Map<String, String> criteria = new TreeMap<>();

    FocusReview(Path folder) throws Exception {
        this.folder = Files.createDirectory(folder);
        this.staging = Files.createTempDirectory(folder.getParent(), ".crops-");
    }

    static String key(String series, int detail, String variant) {
        return series + "/" + detail + "/" + variant;
    }

    void add(Series s, int detail, String variant, BufferedImage image, Path reference) throws Exception {
        add(s.id(), detail, s.details().get(detail), variant, image, reference);
    }

    void add(String series, int detail, FocusStudy.Detail region, String variant,
             BufferedImage image, Path reference) throws Exception {
        var patch = region.box().extract(image);
        String token = UUID.randomUUID().toString();
        Path crop = Files.write(staging.resolve(token + ".png"), FocusReplay.png(patch));
        String referenceHash = reference == null ? null : hash(Files.copy(reference, staging.resolve(token + "-ref.png")));
        criteria.put(token, region.criterion());
        items.add(new Item(series, detail, variant, token, hash(crop), referenceHash, region.contrast(patch)));
    }

    Packet finish(String parent) throws Exception {
        // Recreate in random order so file timestamps and directory order cannot recover the acquisition order.
        var shuffled = new ArrayList<>(items);
        Collections.shuffle(shuffled, new SecureRandom());
        var blank = new TreeMap<String, Set<Finding>>();
        for (var item : shuffled) {
            blank.put(item.token, Set.of());
            for (String suffix : List.of(".png", "-ref.png")) {
                Path file = staging.resolve(item.token + suffix);
                if (Files.exists(file)) {
                    Path dest = Files.copy(file, folder.resolve(file.getFileName()));
                    Files.setLastModifiedTime(dest, java.nio.file.attribute.FileTime.fromMillis(0));
                    Files.delete(file);
                }
            }
        }
        Files.delete(staging);
        FocusPilot.write(folder.resolve("criteria.json"), criteria);
        for (int i = 1; i <= 2; i++) FocusPilot.write(folder.resolve("reader-" + i + ".json"), new Sheet(blank));
        return new Packet(parent, items);
    }

    static Map<String, Vote> read(Path folder, Packet packet, boolean source) throws Exception {
        var first = FocusPilot.read(folder.resolve("reader-1.json"), Sheet.class).ratings;
        var second = FocusPilot.read(folder.resolve("reader-2.json"), Sheet.class).ratings;
        var votes = new TreeMap<String, Vote>();
        require(first.size() == packet.items.size() && first.keySet().equals(second.keySet()), "Mismatched reader sheets");
        for (Item item : packet.items) {
            require(hash(folder.resolve(item.token + ".png")).equals(item.pngSha256), "Changed crop");
            if (item.referenceSha256 != null) {
                require(hash(folder.resolve(item.token + "-ref.png")).equals(item.referenceSha256), "Changed reference");
            }
            Vote vote = new Vote(first.get(item.token), second.get(item.token));
            validate(vote.first, source);
            validate(vote.second, source);
            require(votes.put(item.id(), vote) == null, "Duplicate review item");
        }
        return votes;
    }

    private static void validate(Set<Finding> values, boolean source) {
        require(values != null && !values.isEmpty(), "Missing reader judgment");
        var sourceLabels = Set.of(Finding.SHARP, Finding.BLURRED, Finding.INDETERMINATE);
        if (source) {
            require(values.size() == 1 && sourceLabels.containsAll(values), "Invalid sharpness label");
        } else {
            require(!values.contains(Finding.SHARP) && !values.contains(Finding.BLURRED)
                    && (values.size() == 1 || !(values.contains(Finding.OK) || values.contains(Finding.INDETERMINATE))),
                    "Invalid fusion findings");
        }
    }

    static Packet comparisons(Path dir, FocusStudy study, Packet sources, Map<String, Vote> labels,
                              Map<String, FocusReplay.Run> runs, String parent) throws Exception {
        for (Series s : study.series()) {
            if (s.split() != Split.HELD_OUT || !s.fiji()) continue;
            Path folder = dir.resolve("results").resolve(s.id());
            require(Files.isRegularFile(folder.resolve("fiji.png")), "Missing Fiji result for " + s.id());
            var exported = runs.get(s.id()).exportedSha256();
            try (var files = Files.list(folder.resolve("frames"))) {
                var pngs = files.filter(p -> p.toString().endsWith(".png")).sorted().toList();
                require(pngs.size() == exported.size(), "Fiji input count changed");
                for (int i = 0; i < pngs.size(); i++) {
                    require(hash(pngs.get(i)).equals(exported.get(i)), "Fiji input changed");
                }
            }
        }
        var packet = new FocusReview(dir.resolve("comparison"));
        var references = new HashMap<String, Path>();
        for (Item item : sources.items) {
            if (labels.get(item.id()).has(Finding.SHARP)) {
                references.putIfAbsent(key(item.series, item.detail, "ref"), dir.resolve("source/" + item.token + ".png"));
            }
        }
        for (Series s : study.series()) {
            if (s.split() != Split.HELD_OUT) continue;
            var workflows = runs.get(s.id()).workflows();
            var names = new ArrayList<>(workflows.keySet());
            if (s.fiji()) names.add("fiji");
            for (String name : names) {
                Path file = dir.resolve("results").resolve(s.id()).resolve(name + ".png");
                if (!name.equals("fiji")) require(hash(file).equals(workflows.get(name).pngSha256()), "Changed merge");
                var image = ImageIO.read(file.toFile());
                require(image.getWidth() == s.crop().width() && image.getHeight() == s.crop().height(),
                        "Fused dimensions changed");
                for (int d = 0; d < s.details().size(); d++) {
                    packet.add(s, d, name, image, references.get(key(s.id(), d, "ref")));
                }
            }
        }
        return packet.finish(parent);
    }
}
