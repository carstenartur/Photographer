import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.sun.management.OperatingSystemMXBean;
import java.awt.image.DataBufferUShort;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.stream.ImageInputStreamImpl;

/** Linux process probe for benchmark-cr3.py. All samples stay in native sensor units. */
public final class BenchmarkCR3 {
    private static final OperatingSystemMXBean OS =
            (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();

    // Random access without the extra copy a MemoryCacheImageInputStream would retain.
    private static final class Input extends ImageInputStreamImpl {
        private final byte[] bytes;

        Input(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override public int read() throws IOException {
            checkClosed();
            bitOffset = 0;
            return streamPos >= bytes.length ? -1 : bytes[(int) streamPos++] & 255;
        }

        @Override public int read(byte[] dst, int offset, int count) throws IOException {
            checkClosed();
            bitOffset = 0;
            if (count == 0) return 0;
            if (streamPos >= bytes.length) return -1;
            int n = Math.min(count, bytes.length - (int) streamPos);
            System.arraycopy(bytes, (int) streamPos, dst, offset, n);
            streamPos += n;
            return n;
        }
    }

    private static long memoryKiB(String key) throws IOException {
        for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
            if (line.startsWith(key)) return Long.parseLong(line.split("\\s+")[1]);
        }
        throw new IOException("Missing " + key);
    }

    private static void run(byte[] bytes, int workers, int trial) throws Exception {
        try (var input = new Input(bytes)) {
            long cpuStart = OS.getProcessCpuTime();
            long start = System.nanoTime();
            var reader = new Cr3Decoder();
            try (reader) {
                reader.setSensorInput(input, true);
                var image = reader.decode(Cr3DecodeOptions.rawSensor().maxWorkers(workers));
                short[] samples = ((DataBufferUShort) image.getRaster().getDataBuffer()).getData();
                long wall = System.nanoTime() - start;
                long cpu = OS.getProcessCpuTime() - cpuStart;
                if (cpuStart < 0 || samples.length != Math.multiplyExact(image.getWidth(), image.getHeight())) {
                    throw new IllegalStateException("Missing CPU time or unexpected raster dimensions");
                }
                long hash = 0xcbf29ce484222325L;
                for (short sample : samples) hash = (hash ^ (sample & 0xffffL)) * 0x100000001b3L;
                System.out.printf("%d %d %d %016x %d %d %d%n", trial, image.getWidth(), image.getHeight(),
                        hash, wall, cpu, memoryKiB("VmHWM:"));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int workers = Integer.parseInt(args[1]);
        int warmup = Integer.parseInt(args[2]);
        int trials = Integer.parseInt(args[3]);
        byte[] bytes = Files.readAllBytes(Path.of(args[0]));
        System.out.println(memoryKiB("VmRSS:"));
        for (int trial = 1 - warmup; trial <= trials; trial++) run(bytes, workers, trial);
    }
}
