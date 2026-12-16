package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.SeriesProcessor.Mode;
import com.sun.management.ThreadMXBean;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in comparison of exactly the pinned public inputs; it never downloads data.
 * Timings cover constructing an accumulator, adding decoded frames, finalising/extracting
 * depth and confidence, and one refocus render.
 * Input decode, diagnostics and output encoding are excluded. Allocation is current-thread
 * allocation volume, not peak resident memory; workingBytes is a conservative buffer estimate.
 */
class FocusPlanesReplayTest {
    private static final int WIDTH = 552, HEIGHT = 309;
    private static final float KNOWN_CONFIDENCE = .1f;
    private static final int SAMPLE_STEP = 4;
    private static final ThreadMXBean ALLOCATIONS = allocationBean();
    private static volatile int sink;

    private enum Variant {
        LEGACY_12_BOX, SINGLE_SCALE, MULTISCALE, EDGE_AWARE_BOX_RGB16, EDGE_AWARE, REGISTERED,
        REGISTERED_MULTISCALE;

        State create(int width, int height) {
            if (this == LEGACY_12_BOX) return new Legacy(new LegacyFocusPlanes(width, height));
            return new Modern(new FocusPlanes(width, height, this != SINGLE_SCALE,
                    this == EDGE_AWARE_BOX_RGB16 || this == EDGE_AWARE || this == REGISTERED,
                    this == REGISTERED || this == REGISTERED_MULTISCALE), this == EDGE_AWARE_BOX_RGB16);
        }

        long workingBytes(int width, int height) {
            if (this == LEGACY_12_BOX) return LegacyFocusPlanes.workingBytes(width, height);
            return FocusPlanes.workingBytes(width, height) + (this == EDGE_AWARE_BOX_RGB16 ? 6L * width * height : 0);
        }
    }

    private interface State {
        void add(BufferedImage image);
        BufferedImage render(Mode mode, int plane);
        float[] depth();
        float[] confidence();
        BufferedImage sharp();
        int adjusted();
    }

    private static final class Modern implements State {
        private final FocusPlanes value;
        private final boolean box;
        private float[] depth, confidence;

        Modern(FocusPlanes value, boolean box) { this.value = value; this.box = box; }
        public void add(BufferedImage image) { value.add(image); depth = confidence = null; }
        public BufferedImage render(Mode mode, int plane) {
            return box && mode == Mode.REFOCUS ? BoxRefocus.render(value.sharpImage(), depth(), confidence(), plane)
                    : value.render(mode, plane);
        }
        public float[] depth() { if (depth == null) depth = value.depthValues(); return depth; }
        public float[] confidence() { if (confidence == null) confidence = value.confidenceValues(); return confidence; }
        public BufferedImage sharp() { return value.sharpImage(); }
        public int adjusted() { return value.adjustedFrames(); }
    }

    private record Legacy(LegacyFocusPlanes value) implements State {
        public void add(BufferedImage image) { value.add(image); }
        public BufferedImage render(Mode mode, int plane) { return value.render(mode, plane); }
        public float[] depth() { return value.depthValues(); }
        public float[] confidence() { return value.confidenceValues(); }
        public BufferedImage sharp() { return value.sharpImage(); }
        public int adjusted() { return 0; }
    }

    private record Measured(State state, BufferedImage image, long estimationNs, long renderNs, long allocatedBytes) {}
    private record Tile(int x, int y, int width, int height, double sourceMaximum, boolean selectedSharp) {}
    private record Detail(int x, int y, String detail, String screen) {}
    private record PublicScene(String id, String folder, List<String> sha256, List<Detail> details) {}

    @Test
    @EnabledIfSystemProperty(named = "focus.planes.replay", matches = ".+")
    void compareReferenceDepthScenes() throws Exception {
        Path cache = Path.of(System.getProperty("focus.planes.replay"));
        var hashes = Files.readAllLines(Path.of("../examples/focus-pilot/mdff.sha256"), StandardCharsets.US_ASCII);
        assertEquals(42, hashes.size());
        for (String line : hashes) {
            String[] fields = line.trim().split("\\s+");
            assertEquals(fields[0], FocusStudy.hash(cache.resolve(fields[1])), fields[1]);
        }
        Path output = output("mdff");
        int limit = Math.clamp(Integer.getInteger("focus.planes.sceneLimit", 21), 1, 21);
        var metrics = new ArrayList<String>();
        var timings = new ArrayList<String>();
        headers(metrics, timings);
        for (int scene = 0; scene < limit; scene++) {
            float[] depth = readDepth(cache.resolve("disp" + scene + ".bin"));
            var frames = readStack(cache.resolve("stack" + scene + ".bin"));
            runScene(output, "mdff" + scene, scene, frames, depth, metrics, timings);
            flush(output, metrics, timings);
        }
        System.out.println("Focus planes mDFF comparison " + output.toAbsolutePath());
    }

    @Test
    @EnabledIfSystemProperty(named = "focus.planes.jpeg", matches = ".+")
    void comparePublicJpegScenes() throws Exception {
        Path cache = Path.of(System.getProperty("focus.planes.jpeg"));
        var scenes = FocusPilot.read(Path.of("../examples/focus-pilot/public-scenes.json"), PublicScene[].class);
        assertEquals(10, scenes.length);
        Path output = output("jpeg");
        var metrics = new ArrayList<String>();
        var timings = new ArrayList<String>();
        headers(metrics, timings);
        int limit = Math.clamp(Integer.getInteger("focus.planes.sceneLimit", scenes.length), 1, scenes.length);
        for (int s = 0; s < limit; s++) {
            var scene = scenes[s];
            assertEquals(9, scene.sha256.size());
            var frames = new ArrayList<BufferedImage>();
            for (int i = 0; i < scene.sha256.size(); i++) {
                Path input = cache.resolve(scene.id).resolve("frame" + i + ".jpg");
                assertEquals(scene.sha256.get(i), FocusStudy.hash(input), input.toString());
                var image = ImageIO.read(input.toFile());
                assertNotNull(image);
                assertEquals(640, image.getWidth());
                assertEquals(896, image.getHeight());
                frames.add(image);
            }
            runScene(output, scene.id, s, frames, null, metrics, timings);
            flush(output, metrics, timings);
        }
        System.out.println("Focus planes JPEG comparison " + output.toAbsolutePath());
    }

    private static Path output(String dataset) throws Exception {
        Path parent = Path.of(System.getProperty("focus.planes.output", "target"));
        Files.createDirectories(parent);
        Path output = Files.createTempDirectory(parent, "planes-" + dataset + "-");
        String metadata = "base=e195c338a9d04b0f5cc0128240cc09446931eedc\n"
                + "java=" + System.getProperty("java.runtime.version") + "\n"
                + "vm=" + System.getProperty("java.vm.name") + "\n"
                + "os=" + System.getProperty("os.name") + " " + System.getProperty("os.arch") + "\n"
                + "processors=" + Runtime.getRuntime().availableProcessors() + "\n"
                + "maxHeapBytes=" + Runtime.getRuntime().maxMemory() + "\n"
                + "warmupsPerSceneAndVariant=1\ntrials=" + trials() + "\n"
                + "timed=construct+add decoded frames+finalise/extract depth and confidence+one refocus render; no decode, metrics, hash or PNG encode\n"
                + "allocation=current-thread allocated bytes, including constructor; not live heap or RSS\n"
                + "workingBytes=conservative analytical work buffers; excludes caller-owned input stack, diagnostic map copies and JVM\n"
                + "boxAblation=identical new depth/sharp result, RGB16 original unmasked gamma-space box; includes sharp-image copy\n"
                + "trialOrder=rotated by scene index plus trial number\n"
                + "depthMask=finite 0.1 <= z <= 4 metres; exclude four-pixel image border\n"
                + "sampleStep=" + SAMPLE_STEP + "\nconfidenceThreshold=" + KNOWN_CONFIDENCE + "\n"
                + "depthBoundary=adjacent valid depth jump > max(0.1m,10% of nearer depth), dilated 3px\n"
                + "boundaryF1=any change of rounded focus index, matched within 3px on common valid reference support\n"
                + "detailProxy=median RMS Sobel ratio in fixed 32px cells vs best input; ratios>1 may be artifacts\n"
                + "focusedDetail=only cells where selected input reaches at least 95% of the best input gradient\n"
                + "boundaryMetrics=render vs actual selected source; envelope across all sources; proxies, not halo truth\n"
                + "sourceMetricMask=suppress source-image comparisons if registration adjusted any frame; references were not warped\n"
                + "photoPrecision=both public datasets contain 8bit samples; RGB16 preservation requires generated controls\n";
        Files.writeString(output.resolve("run.properties"), metadata, StandardCharsets.UTF_8);
        return output;
    }

    private static void headers(List<String> metrics, List<String> timings) {
        timings.add("scene,variant,trial,order,estimationNs,renderNs,totalNs,allocatedBytes");
        metrics.add("scene,variant,width,height,frames,selectedPlane,registrationAdjustments,sourceMetricsComparable,knownFraction,workingBytes,"
                + "planeBoundaryPrecision,planeBoundaryRecall,planeBoundaryF1,sharpGradientRatio,focusedGradientRatio,focusedTiles,sourceBoundaryPixels,boundaryReferenceMae,boundaryEnvelopeExcess,"
                + "boundaryExcursionFraction,fullReferenceMae,sharpSha256,refocusSha256");
    }

    private static void flush(Path output, List<String> metrics, List<String> timings) throws Exception {
        Files.write(output.resolve("metrics.csv"), metrics, StandardCharsets.UTF_8);
        Files.write(output.resolve("trials.csv"), timings, StandardCharsets.UTF_8);
    }

    private static int trials() {
        return Math.clamp(Integer.getInteger("focus.planes.trials", 3), 1, 9);
    }

    private static void runScene(Path output, String name, int scene, List<BufferedImage> frames, float[] referenceDepth,
                                 List<String> metrics, List<String> timings) throws Exception {
        int width = frames.getFirst().getWidth(), height = frames.getFirst().getHeight();
        int plane = (frames.size() + 1) / 2;
        var sources = frames.stream().map(DepthMetrics::luma).toList();
        var tiles = tiles(sources, width, height, plane);
        boolean[] boundary = referenceDepth == null ? null : DepthMetrics.boundaryBand(referenceDepth, width, height, 3);
        Map<Variant, String> hashes = new EnumMap<>(Variant.class);
        var variants = Variant.values();
        for (int index = 0; index < variants.length; index++) {
            var warmup = measure(variants[(scene + index) % variants.length], frames, plane);
            sink = warmup.image.getRGB(width / 2, height / 2);
        }
        for (int trial = 0; trial < trials(); trial++) {
            for (int index = 0; index < variants.length; index++) {
                var variant = variants[(scene + trial + index) % variants.length];
                var result = measure(variant, frames, plane);
                timings.add(name + "," + variant + "," + trial + "," + index + "," + result.estimationNs + ","
                        + result.renderNs + "," + (result.estimationNs + result.renderNs) + ","
                        + (result.allocatedBytes < 0 ? "" : result.allocatedBytes));
                String hash = imageHash(result.image);
                if (trial > 0) {
                    assertEquals(hashes.get(variant), hash, name + " " + variant + " reproducibility");
                } else {
                    hashes.put(variant, hash);
                    diagnostics(output, name, variant, frames.size(), plane, result, sources, tiles,
                            referenceDepth, boundary, hash, metrics);
                }
            }
        }
        System.out.println("Focus planes completed " + name + " (" + variants.length + " variants, " + trials() + " trials)");
    }

    private static Measured measure(Variant variant, List<BufferedImage> frames, int plane) {
        long before = allocated();
        long start = System.nanoTime();
        var state = variant.create(frames.getFirst().getWidth(), frames.getFirst().getHeight());
        frames.forEach(state::add);
        state.depth();
        state.confidence();
        long estimated = System.nanoTime();
        var image = state.render(Mode.REFOCUS, plane);
        long end = System.nanoTime();
        long after = allocated();
        return new Measured(state, image, estimated - start, end - estimated, before < 0 ? -1 : after - before);
    }

    private static void diagnostics(Path output, String name, Variant variant, int frames, int plane, Measured result,
                                    List<float[]> sources, List<Tile> tiles, float[] referenceDepth, boolean[] boundary,
                                    String hash, List<String> metrics) throws Exception {
        int width = result.image.getWidth(), height = result.image.getHeight();
        float[] depth = result.state.depth(), confidence = result.state.confidence();
        assertEquals(width * height, depth.length);
        assertEquals(depth.length, confidence.length);
        int known = 0;
        for (int i = 0; i < depth.length; i++) {
            assertTrue(Float.isFinite(depth[i]) && depth[i] >= 1 && depth[i] <= frames, "Raw winner range");
            assertTrue(Float.isFinite(confidence[i]) && confidence[i] >= 0 && confidence[i] <= 1, "Confidence range");
            if (confidence[i] >= KNOWN_CONFIDENCE) known++;
        }
        var sharp = result.state.sharp();
        var sharpLuma = DepthMetrics.luma(sharp);
        var rendered = DepthMetrics.luma(result.image);
        boolean comparable = result.state.adjusted() == 0;
        var all = new boolean[depth.length];
        for (int y = 4; y < height - 4; y++) {
            for (int x = 4; x < width - 4; x++) all[y * width + x] = true;
        }
        if (boundary != null) {
            boundary = boundary.clone();
            for (int i = 0; i < boundary.length; i++) boundary[i] &= all[i];
        }
        double boundaryMae = boundary == null || !comparable ? Double.NaN
                : DepthMetrics.maskedMae(rendered, sources.get(plane - 1), boundary);
        double excess = 0;
        int boundaryCount = 0, excursions = 0;
        if (boundary != null && comparable) {
            for (int i = 0; i < depth.length; i++) {
                if (!boundary[i] || !all[i]) continue;
                float min = Float.POSITIVE_INFINITY, max = Float.NEGATIVE_INFINITY;
                for (var source : sources) {
                    min = Math.min(min, source[i]);
                    max = Math.max(max, source[i]);
                }
                double error = DepthMetrics.envelopeExcess(rendered[i], min, max);
                excess += error;
                if (error > 2) excursions++;
                boundaryCount++;
            }
        }
        double sharpRatio = comparable ? ratio(sharpLuma, width, tiles, false) : Double.NaN;
        double focusedRatio = comparable ? ratio(rendered, width, tiles, true) : Double.NaN;
        var edges = referenceDepth == null ? new DepthMetrics.Edges(Double.NaN, Double.NaN, Double.NaN)
                : DepthMetrics.edgeScores(referenceDepth, depth, width, height, 3);
        String focusedCount = comparable ? Long.toString(tiles.stream().filter(Tile::selectedSharp).count()) : "";
        metrics.add(name + "," + variant + "," + width + "," + height + "," + frames + "," + plane + ","
                + result.state.adjusted() + "," + comparable + "," + ((double) known / depth.length) + "," + variant.workingBytes(width, height) + ","
                + number(edges.precision()) + "," + number(edges.recall()) + "," + number(edges.f1()) + ","
                + number(sharpRatio) + "," + number(focusedRatio) + "," + focusedCount + "," + boundaryCount + "," + number(boundaryMae) + ","
                + (boundaryCount == 0 ? "" : excess / boundaryCount) + ","
                + (boundaryCount == 0 ? "" : (double) excursions / boundaryCount) + ","
                + number(comparable ? DepthMetrics.maskedMae(rendered, sources.get(plane - 1), all) : Double.NaN)
                + "," + imageHash(sharp) + "," + hash);
        if (referenceDepth != null) writeSamples(output, name, variant, width, height, referenceDepth, depth, confidence, boundary);
        if (Boolean.parseBoolean(System.getProperty("focus.planes.images", "true"))) {
            Path folder = output.resolve("images").resolve(name);
            Files.createDirectories(folder);
            writePng(folder.resolve(variant + "-sharp.png"), sharp);
            writePng(folder.resolve(variant + "-refocus.png"), result.image);
            writePng(folder.resolve(variant + "-depth.png"), result.state.render(Mode.DEPTH, plane));
            writePng(folder.resolve(variant + "-confidence.png"), result.state.render(Mode.CONFIDENCE, plane));
        }
    }

    private static void writeSamples(Path output, String name, Variant variant, int width, int height,
                                     float[] referenceDepth, float[] depth, float[] confidence, boolean[] boundary) throws Exception {
        Path folder = output.resolve("samples");
        Files.createDirectories(folder);
        try (var writer = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(
                Files.newOutputStream(folder.resolve(name + "-" + variant + ".csv.gz"))), StandardCharsets.UTF_8))) {
            writer.write("x,y,depthM,plane,confidence,boundary\n");
            for (int y = 4; y < height - 4; y += SAMPLE_STEP) {
                for (int x = 4; x < width - 4; x += SAMPLE_STEP) {
                    int p = y * width + x;
                    if (!DepthMetrics.validDepth(referenceDepth[p])) continue;
                    writer.write(x + "," + y + "," + referenceDepth[p] + "," + depth[p] + "," + confidence[p]
                            + "," + (boundary[p] ? 1 : 0) + "\n");
                }
            }
        }
    }

    private static List<Tile> tiles(List<float[]> sources, int width, int height, int plane) {
        var result = new ArrayList<Tile>();
        for (int y = 4; y + 32 <= height - 4; y += 32) {
            for (int x = 4; x + 32 <= width - 4; x += 32) {
                double best = 0;
                for (var source : sources) best = Math.max(best, DepthMetrics.tenengrad(source, width, x, y, 32, 32));
                if (best <= 1) continue;
                double selected = DepthMetrics.tenengrad(sources.get(plane - 1), width, x, y, 32, 32);
                result.add(new Tile(x, y, 32, 32, best, selected >= .95 * best));
            }
        }
        return result;
    }

    private static double ratio(float[] image, int width, List<Tile> tiles, boolean focusedOnly) {
        double[] ratios = tiles.stream().filter(t -> !focusedOnly || t.selectedSharp)
                .mapToDouble(t -> DepthMetrics.tenengrad(image, width, t.x, t.y, t.width, t.height) / t.sourceMaximum)
                .sorted().toArray();
        return ratios.length == 0 ? Double.NaN : (ratios[(ratios.length - 1) / 2] + ratios[ratios.length / 2]) / 2;
    }

    private static String number(double value) { return Double.isFinite(value) ? Double.toString(value) : ""; }

    private static void writePng(Path path, BufferedImage image) throws Exception {
        assertTrue(ImageIO.write(image, "PNG", path.toFile()), "PNG encoder");
    }

    private static String imageHash(BufferedImage image) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        int bits = image.getColorModel().getComponentSize(0);
        digest.update(ByteBuffer.allocate(12).putInt(image.getWidth()).putInt(image.getHeight()).putInt(bits).array());
        byte[] row = new byte[image.getWidth() * 6];
        var raster = image.getRaster();
        for (int y = 0; y < image.getHeight(); y++) {
            int p = 0;
            for (int x = 0; x < image.getWidth(); x++) {
                for (int c = 0; c < 3; c++) {
                    int sample = raster.getSample(x, y, c);
                    row[p++] = (byte) (sample >>> 8);
                    row[p++] = (byte) sample;
                }
            }
            digest.update(row);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static float[] readDepth(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        assertEquals(WIDTH * HEIGHT * Float.BYTES, bytes.length);
        var values = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        var depth = new float[WIDTH * HEIGHT];
        values.get(depth);
        return depth;
    }

    private static List<BufferedImage> readStack(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        assertEquals(10 * WIDTH * HEIGHT * 3 * Float.BYTES, bytes.length);
        var values = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        var frames = new ArrayList<BufferedImage>();
        for (int frame = 0; frame < 10; frame++) {
            var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
            int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            for (int i = 0; i < rgb.length; i++) rgb[i] = (int) values.get() << 16 | (int) values.get() << 8 | (int) values.get();
            frames.add(image);
        }
        return frames;
    }

    private static ThreadMXBean allocationBean() {
        var bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof ThreadMXBean allocation && allocation.isThreadAllocatedMemorySupported()) {
            if (!allocation.isThreadAllocatedMemoryEnabled()) allocation.setThreadAllocatedMemoryEnabled(true);
            return allocation;
        }
        return null;
    }

    private static long allocated() {
        return ALLOCATIONS == null ? -1 : ALLOCATIONS.getThreadAllocatedBytes(Thread.currentThread().threadId());
    }
}
