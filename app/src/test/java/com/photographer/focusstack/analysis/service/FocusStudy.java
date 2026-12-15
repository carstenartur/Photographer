package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.controller.AnalysisController;
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import de.regelsuche.measurement.MinimumCover;
import ij.IJ;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.imageio.ImageIO;

/** Immutable capture plan. Coordinates refer to the first developed frame, then to its fixed crop. */
record FocusStudy(String revision, String machine, String qualityCriteria, String fijiRecipe, List<Series> series) {
    enum Split { CALIBRATION, HELD_OUT }

    record Settings(int blockSize, double threshold, int maxSearchNodes, int repetitions, int uploadMiB) {
        Settings {
            require(blockSize >= 16 && blockSize <= 1024 && threshold > 0 && threshold <= 1
                    && maxSearchNodes >= 1 && maxSearchNodes <= 100_000, "Invalid coverage settings");
            require(repetitions >= 3 && repetitions % 2 == 1, "Use an odd number of at least three trials");
            require(uploadMiB > 0 && uploadMiB <= 256, "Invalid request limit");
        }
    }

    record Capture(String model, String firmware, String connection, String focalLength, String aperture,
                   String exposure, int iso, String lighting, String focusOrder) {
        Capture {
            nonBlank(model, firmware, connection, focalLength, aperture, exposure, lighting, focusOrder);
            require(iso > 0, "Missing ISO");
        }
    }

    record Box(int x, int y, int width, int height) {
        Box {
            require(x >= 0 && y >= 0 && width > 0 && height > 0
                    && (long) x + width <= Integer.MAX_VALUE && (long) y + height <= Integer.MAX_VALUE,
                    "Invalid rectangle");
        }

        void inside(int w, int h) {
            require(x + width <= w && y + height <= h, "Rectangle outside image");
        }

        BufferedImage extract(BufferedImage image) {
            inside(image.getWidth(), image.getHeight());
            return image.getSubimage(x, y, width, height);
        }

        double mean(BufferedImage image) {
            double sum = 0;
            for (int j = y; j < y + height; j++) {
                for (int i = x; i < x + width; i++) {
                    int rgb = image.getRGB(i, j);
                    sum += 0.2126 * (rgb >> 16 & 255) + 0.7152 * (rgb >> 8 & 255) + 0.0722 * (rgb & 255);
                }
            }
            return sum / width / height;
        }
    }

    record Target(Box light, Box dark) {}
    record Detail(String criterion, Box box, Target target) {
        Detail {
            nonBlank(criterion);
            if (target != null) {
                target.light.inside(box.width, box.height);
                target.dark.inside(box.width, box.height);
            }
        }

        Double contrast(BufferedImage patch) {
            if (target == null) return null;
            double a = target.light.mean(patch), b = target.dark.mean(patch);
            return a + b == 0 ? null : (a - b) / (a + b);
        }
    }

    /** Source coordinates = reference coordinates * scale + (dx, dy), from current and first frame only. */
    record Frame(String file, String exposureId, String step, double scale, double dx, double dy) {
        Frame {
            nonBlank(file, exposureId, step);
            require(Double.isFinite(scale) && scale > 0 && Double.isFinite(dx) && Double.isFinite(dy),
                    "Invalid registration");
        }

        boolean raw() {
            return file.toLowerCase(Locale.ROOT).endsWith(".cr3");
        }

        BufferedImage registered(Path dir, Box crop) throws Exception {
            Path path = dir.resolve(file);
            BufferedImage image;
            if (raw()) {
                try (var decoder = new Cr3Decoder()) {
                    decoder.setInput(path);
                    image = decoder.decode(Cr3DecodeOptions.rawProcessed());
                }
            } else {
                image = ImageIO.read(path.toFile());
                require(image != null, "Undecodable raster");
            }
            double x = crop.x * scale + dx, y = crop.y * scale + dy;
            require(x >= 0 && y >= 0 && x + crop.width * scale <= image.getWidth()
                    && y + crop.height * scale <= image.getHeight(), "Registration would pad the crop");
            var out = new BufferedImage(crop.width, crop.height, BufferedImage.TYPE_INT_RGB);
            var graphics = out.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(image, new AffineTransform(1 / scale, 0, 0, 1 / scale, -x / scale, -y / scale), null);
            } finally {
                graphics.dispose();
            }
            return out;
        }
    }

    record Series(String id, String subject, Split split, String condition, Capture capture, Box crop,
                  List<Frame> frames, List<Detail> details, boolean fiji) {
        Series {
            nonBlank(id, subject, condition);
            require(id.matches("[A-Za-z0-9_-]+") && split != null && capture != null, "Invalid series " + id);
            require(!details.isEmpty() && !frames.isEmpty() && frames.size() <= FocusStackCoverage.MAX_FRAMES,
                    "Require details and 1..48 frames");
            require(!fiji || frames.size() >= 2, "Fiji requires at least two frames");
            Frame first = frames.getFirst();
            require(first.scale == 1 && first.dx == 0 && first.dy == 0, "Register to frame zero");
            require(frames.stream().allMatch(f -> f.raw() == first.raw()), "Mixed RAW/raster series");
            require(frames.stream().map(Frame::exposureId).distinct().count() == frames.size(), "Repeated exposure");
            for (Detail detail : details) detail.box.inside(crop.width, crop.height);
        }

        List<Integer> tiles(int block) {
            int columns = Math.ceilDiv(crop.width, block);
            require((long) columns * Math.ceilDiv(crop.height, block) <= FocusStackCoverage.MAX_TILES, "Grid too large");
            var tiles = new TreeSet<Integer>();
            for (Detail detail : details) {
                Box b = detail.box;
                for (int row = b.y / block; row <= (b.y + b.height - 1) / block; row++) {
                    for (int col = b.x / block; col <= (b.x + b.width - 1) / block; col++) {
                        tiles.add(row * columns + col);
                    }
                }
            }
            return List.copyOf(tiles);
        }
    }

    record Inputs(FocusStudy plan, Map<String, List<String>> sha256, String java, String imageJ,
                  String measurementJarSha256, String implementationSha256, String rawOptions,
                  String os, int cpus, long heap) {}

    Inputs inspect(Path dir) throws Exception {
        nonBlank(revision, machine, qualityCriteria);
        require(!series.isEmpty(), "Empty study");
        var subjects = new HashMap<String, Split>();
        var owners = new HashMap<String, String>();
        var hashes = new TreeMap<String, List<String>>();
        for (Series s : series) {
            require(subjects.computeIfAbsent(s.subject, k -> s.split) == s.split, "Subject crosses splits");
            if (s.fiji) nonBlank(fijiRecipe);
            var ordered = new ArrayList<String>();
            var unique = new HashSet<String>();
            for (Frame f : s.frames) {
                String sha = hash(dir.resolve(f.file));
                require(unique.add(sha), "Duplicate image within series");
                for (String key : List.of("file:" + sha, "exposure:" + f.exposureId)) {
                    require(owners.computeIfAbsent(key, k -> s.subject).equals(s.subject), "Input crosses subjects");
                }
                ordered.add(sha);
            }
            require(hashes.put(s.id, ordered) == null, "Duplicate series id");
        }
        var runtime = Runtime.getRuntime();
        Path jar = Path.of(MinimumCover.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return new Inputs(this, hashes, Runtime.version().toString(), IJ.getVersion(), hash(jar),
                implementationHash(), Cr3DecodeOptions.rawProcessed().toString(),
                System.getProperty("os.name") + " " + System.getProperty("os.arch"),
                runtime.availableProcessors(), runtime.maxMemory());
    }

    private static String implementationHash() throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Class<?> type : List.of(FocusStudy.class, FocusPilot.class, FocusReplay.class, FocusReview.class,
                FocusResults.class, AnalysisController.class, FocusStackCoverage.class, ImageJProcessor.class,
                Cr3Decoder.class, ImageJStackMerger.class)) {
            digestClass(digest, type);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void digestClass(MessageDigest digest, Class<?> type) throws IOException {
        try (var in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            if (in == null) throw new IOException("Missing class for protocol hash: " + type.getName());
            digest.update(in.readAllBytes());
        }
        Class<?>[] classes = type.getDeclaredClasses();
        Arrays.sort(classes, Comparator.comparing(Class::getName));
        for (Class<?> nested : classes) digestClass(digest, nested);
    }

    static String hash(Path path) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(path)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) != -1;) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void nonBlank(String... fields) {
        for (String field : fields) require(field != null && !field.isBlank(), "Missing protocol field");
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
