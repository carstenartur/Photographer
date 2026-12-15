import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.processing.LensProfiles;
import com.photographer.focusstack.cr3.processing.OpticalCorrection;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferUShort;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;

/** Compare two packaged readers in one JVM. Keep the benchmark outside the production classpath. */
public final class PairedStages {
    private interface Trial {
        default void reset() {}
        int read() throws Exception;
        default String check() { return ""; }
    }

    private static URLClassLoader loader(Path jars) throws Exception {
        List<URL> urls = new ArrayList<>();
        // Include DetailRows next to the probe. Resolve each codec from its own JAR directory.
        urls.add(PairedStages.class.getProtectionDomain().getCodeSource().getLocation());
        try (var files = Files.list(jars)) {
            for (var file : files.filter(p -> p.toString().endsWith(".jar")).sorted().toList()) {
                urls.add(file.toUri().toURL());
            }
        }
        return new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    }

    private static Trial details(ClassLoader loader, Path file) throws Exception {
        var replay = loader.loadClass("com.photographer.focusstack.cr3.raw.codec.DetailRows");
        var bands = replay.getDeclaredMethod("bands", Path.class);
        var verify = replay.getDeclaredMethod("verify", List.class);
        var decode = replay.getDeclaredMethod("decode", List.class);
        for (var method : List.of(bands, verify, decode)) method.setAccessible(true);
        var data = bands.invoke(null, file);
        var digest = (String) verify.invoke(null, data);
        return new Trial() {
            public int read() throws Exception { return (int) decode.invoke(null, data); }
            public String check() { return digest; }
        };
    }

    private static Trial optics(ClassLoader loader, Path file) throws Exception {
        // Develop both inputs with the control reader, then time only the selected correction.
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(file);
            var meta = decoder.getMetadata();
            var options = Cr3DecodeOptions.rawProcessed(Cr3DecodeOptions.BitDepth.SIXTEEN)
                    .applyLensCorrection(false).applyCameraTone(false);
            var image = decoder.decode(options);
            var lens = LensProfiles.find(meta.cameraModel(), meta.lensModel(), meta.focalLengthMm(),
                    meta.fNumber(), meta.focusDistanceMetres(), image.getWidth(), image.getHeight()).orElseThrow();
            var rgb = ((DataBufferUShort) image.getRaster().getDataBuffer()).getBankData();
            var source = new short[][] {rgb[0].clone(), rgb[1].clone(), rgb[2].clone()};
            var type = loader.loadClass(OpticalCorrection.class.getName());
            var constructor = type.getConstructor(double.class, double.class, double.class, double.class,
                    double.class, double.class, double.class, double.class);
            var correction = constructor.newInstance(lens.a(), lens.b(), lens.c(), lens.redScale(),
                    lens.blueScale(), lens.k1(), lens.k2(), lens.k3());
            var apply = type.getMethod("applyToOwned", BufferedImage.class, boolean.class, int.class, double.class);
            return new Trial() {
                public void reset() {
                    for (int i = 0; i < source.length; i++) {
                        System.arraycopy(source[i], 0, rgb[i], 0, source[i].length);
                    }
                }
                public int read() throws Exception {
                    apply.invoke(correction, image, true, 4, options.lensShadingStrength());
                    return 0;
                }
                public String check() { return Integer.toString(Arrays.deepHashCode(rgb)); }
            };
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 6 || !(args[0].equals("optics") || args[0].equals("details"))) {
            throw new IllegalArgumentException("optics|details file warmups trials firstJarDir secondJarDir");
        }
        boolean optics = args[0].equals("optics");
        Path file = Path.of(args[1]);
        int warmups = Integer.parseInt(args[2]), trials = Integer.parseInt(args[3]);
        if (warmups < 0 || trials < 1) throw new IllegalArgumentException("Invalid trial counts");
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        var thread = ManagementFactory.getThreadMXBean();
        LongSupplier cpu = optics ? os::getProcessCpuTime : thread::getCurrentThreadCpuTime;
        try (var first = loader(Path.of(args[4])); var second = loader(Path.of(args[5]))) {
            Trial[] pair = optics ? new Trial[] {optics(first, file), optics(second, file)}
                    : new Trial[] {details(first, file), details(second, file)};
            for (int round = -warmups; round < trials; round++) {
                int previous = 0;
                for (int slot = 0; slot < 2; slot++) {
                    // Start each four-round group with AB, BA, BA, AB.
                    int arm = slot ^ (round & 1) ^ ((round >> 1) & 1);
                    var trial = pair[arm];
                    trial.reset();
                    long before = cpu.getAsLong();
                    long start = System.nanoTime();
                    int value = trial.read();
                    long elapsed = System.nanoTime() - start;
                    long used = cpu.getAsLong() - before;
                    if (slot == 1 && previous != value) throw new AssertionError("Detail row check differs");
                    previous = value;
                    if (round >= 0) System.out.printf("OBS %d %d %d %d%n", round, arm, elapsed, used);
                }
            }
            String check = pair[0].check();
            if (!check.equals(pair[1].check())) throw new AssertionError("Output check differs");
            System.out.println("CHECK " + check);
        }
    }
}
