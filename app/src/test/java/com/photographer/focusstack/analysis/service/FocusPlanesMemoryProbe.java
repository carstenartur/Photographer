package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.SeriesProcessor.Mode;
import com.sun.management.ThreadMXBean;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * One cold processing run for a fresh JVM, without JUnit or benchmark libraries.
 * Run under {@code /usr/bin/time -v} to measure whole-process maximum resident size.
 * Allocation volume and the sum of heap-pool peaks printed here are not peak RSS.
 */
public final class FocusPlanesMemoryProbe {
    private static final int WIDTH = 552, HEIGHT = 309, FRAMES = 10, SELECTED_PLANE = 5;
    private static final int PIXELS = WIDTH * HEIGHT;
    private static final int FRAME_BYTES = PIXELS * 3 * Float.BYTES;
    private static volatile List<BufferedImage> retainedInputs;
    private static volatile Object retainedAccumulator;
    private static volatile BufferedImage retainedOutput;

    private FocusPlanesMemoryProbe() {}

    /** Args: cache, legacy|multiscale|edge|registered|registered-multiscale, optional scene. */
    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("Usage: FocusPlanesMemoryProbe <mdffcache> "
                    + "<legacy|multiscale|edge|registered|registered-multiscale> [scene 0..20]");
        }
        String variant = args[1];
        if (!List.of("legacy", "multiscale", "edge", "registered", "registered-multiscale").contains(variant)) {
            throw new IllegalArgumentException("Unknown variant: " + variant);
        }
        int scene = args.length == 3 ? Integer.parseInt(args[2]) : 0;
        if (scene < 0 || scene > 20) throw new IllegalArgumentException("Scene must be in 0..20");
        Path stack = Path.of(args[0]).resolve("stack" + scene + ".bin");
        Path manifest = manifest();
        String verifiedHash = verify(stack, manifest);
        retainedInputs = readStack(stack);

        var memory = ManagementFactory.getMemoryMXBean();
        var pools = ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(pool -> pool.getType() == MemoryType.HEAP && pool.isValid()).toList();
        var allocation = allocationBean();
        // All decoded inputs stay strongly reachable. This request only clears preparation
        // buffers; collectors may ignore it. The external RSS maximum still includes startup.
        System.gc();
        for (var pool : pools) pool.resetPeakUsage();
        long heapBefore = memory.getHeapMemoryUsage().getUsed();
        long allocatedBefore = allocated(allocation);
        long start = System.nanoTime();
        if (variant.equals("legacy")) {
            var value = new LegacyFocusPlanes(WIDTH, HEIGHT);
            retainedAccumulator = value;
            for (var frame : retainedInputs) value.add(frame);
            retainedOutput = value.render(Mode.REFOCUS, SELECTED_PLANE);
        } else {
            var value = new FocusPlanes(WIDTH, HEIGHT, true,
                    variant.equals("edge") || variant.equals("registered"), variant.startsWith("registered"));
            retainedAccumulator = value;
            for (var frame : retainedInputs) value.add(frame);
            retainedOutput = value.render(Mode.REFOCUS, SELECTED_PLANE);
        }
        long elapsed = System.nanoTime() - start;
        long allocatedAfter = allocated(allocation);
        long heapAfter = memory.getHeapMemoryUsage().getUsed();
        long[] peakUsed = pools.stream().map(MemoryPoolMXBean::getPeakUsage)
                .mapToLong(usage -> usage == null ? -1 : usage.getUsed()).toArray();

        print("variant", variant);
        print("scene", scene);
        print("width", WIDTH);
        print("height", HEIGHT);
        print("frames", FRAMES);
        print("selectedPlane", SELECTED_PLANE);
        print("stackSha256", verifiedHash);
        print("javaRuntime", System.getProperty("java.runtime.version"));
        print("javaVm", System.getProperty("java.vm.name"));
        print("os", System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        print("processors", Runtime.getRuntime().availableProcessors());
        print("maxHeapBytes", Runtime.getRuntime().maxMemory());
        print("warmups", 0);
        print("gcRequestedAfterInputDecode", true);
        print("timed", "cold constructor + adding decoded frames + refocus plane 5; includes lazy class initialization; "
                + "excludes input IO/decode/checksum and output hash/encoding");
        print("coreElapsedNs", elapsed);
        print("threadAllocationVolumeBytes", allocatedBefore < 0 || allocatedAfter < 0
                ? "unavailable" : Long.toString(allocatedAfter - allocatedBefore));
        print("threadAllocationMeaning", "current-thread allocation volume during core; not live heap or RSS");
        print("heapUsedBeforeCoreBytes", heapBefore);
        print("heapUsedAfterCoreBytes", heapAfter);
        long sum = 0;
        boolean available = true;
        for (int i = 0; i < pools.size(); i++) {
            print("heapPool" + i + "Name", pools.get(i).getName());
            print("heapPool" + i + "PeakUsedBytes", peakUsed[i]);
            if (peakUsed[i] < 0) available = false;
            else sum += peakUsed[i];
        }
        print("heapPoolPeakUsedSumBytes", available ? Long.toString(sum) : "unavailable");
        print("heapPoolPeakMeaning", "sum of individual heap pool high-water marks since reset; "
                + "peaks need not be simultaneous; not RSS");
        print("retainedInputRgbRasterBytes", (long) FRAMES * PIXELS * Integer.BYTES);
        print("analyticalWorkingBytes", variant.equals("legacy")
                ? LegacyFocusPlanes.workingBytes(WIDTH, HEIGHT) : FocusPlanes.workingBytes(WIDTH, HEIGHT));
        print("analyticalWorkingMeaning", "implementation buffer estimate; excludes decoded input stack and JVM; not measured RSS");
        print("outputComponentBits", retainedOutput.getColorModel().getComponentSize(0));
        print("outputSampleSha256", sampleHash(retainedOutput));
        print("outputHashEncoding", "row-major RGB native sample codes, each unsigned big-endian 16-bit; RGB8 is not expanded");
        print("rss", "obtain whole-process maximum resident set from /usr/bin/time -v; "
                + "includes JVM startup, input preparation, core and reporting");
    }

    private static Path manifest() {
        String root = System.getProperty("focus.planes.repo");
        if (root != null) return Path.of(root).resolve("examples/focus-pilot/mdff.sha256");
        Path fromApp = Path.of("../examples/focus-pilot/mdff.sha256");
        return Files.isRegularFile(fromApp) ? fromApp : Path.of("examples/focus-pilot/mdff.sha256");
    }

    private static String verify(Path stack, Path manifest) throws Exception {
        String expected = null;
        for (String line : Files.readAllLines(manifest, StandardCharsets.US_ASCII)) {
            String[] fields = line.strip().split("\\s+");
            if (fields.length == 2 && fields[1].equals(stack.getFileName().toString())) {
                if (expected != null) throw new IOException("Duplicate stack entry in manifest");
                expected = fields[0];
            }
        }
        if (expected == null || !expected.matches("[0-9a-f]{64}")) {
            throw new IOException("Missing or invalid checksum for " + stack.getFileName());
        }
        if (Files.size(stack) != (long) FRAMES * FRAME_BYTES) throw new IOException("Unexpected stack size");
        var digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(stack)) {
            byte[] buffer = new byte[65536];
            for (int size; (size = input.read(buffer)) != -1;) digest.update(buffer, 0, size);
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        if (!expected.equals(actual)) throw new IOException("Checksum mismatch for " + stack.getFileName());
        return actual;
    }

    private static List<BufferedImage> readStack(Path path) throws IOException {
        var frames = new ArrayList<BufferedImage>(FRAMES);
        var bytes = ByteBuffer.allocate(FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        try (var input = FileChannel.open(path, StandardOpenOption.READ)) {
            for (int frame = 0; frame < FRAMES; frame++) {
                bytes.clear();
                while (bytes.hasRemaining()) {
                    if (input.read(bytes) < 0) throw new IOException("Truncated stack");
                }
                bytes.flip();
                var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
                int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
                for (int p = 0; p < PIXELS; p++) rgb[p] = channel(bytes) << 16 | channel(bytes) << 8 | channel(bytes);
                frames.add(image);
            }
        }
        return List.copyOf(frames);
    }

    private static int channel(ByteBuffer bytes) throws IOException {
        float value = bytes.getFloat();
        if (!Float.isFinite(value) || value < 0 || value > 255) throw new IOException("Invalid RGB8 source sample");
        return (int) value;
    }

    private static ThreadMXBean allocationBean() {
        var bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof ThreadMXBean result && result.isThreadAllocatedMemorySupported()) {
            if (!result.isThreadAllocatedMemoryEnabled()) result.setThreadAllocatedMemoryEnabled(true);
            return result;
        }
        return null;
    }

    private static long allocated(ThreadMXBean bean) {
        return bean == null ? -1 : bean.getThreadAllocatedBytes(Thread.currentThread().threadId());
    }

    private static String sampleHash(BufferedImage image) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        int[] row = new int[WIDTH * 3];
        byte[] codes = new byte[row.length * 2];
        for (int y = 0; y < HEIGHT; y++) {
            image.getRaster().getPixels(0, y, WIDTH, 1, row);
            for (int i = 0; i < row.length; i++) {
                codes[2 * i] = (byte) (row[i] >>> 8);
                codes[2 * i + 1] = (byte) row[i];
            }
            digest.update(codes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void print(String key, Object value) {
        System.out.println(key + "=" + value);
    }
}
