import com.photographer.focusstack.dng.imageio.Cr2Decoder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.stream.ImageInputStreamImpl;

/** Local sensor benchmark. Use benchmark-cr2.sh to check both implementations. */
public final class BenchmarkCR2 {
    // Serve one already-resident file. MemoryCacheImageInputStream would
    // retain a second copy of the input during each timed invocation.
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

    private static void run(byte[] bytes, int trial) throws IOException {
        try (var input = new Input(bytes)) {
            long start = System.nanoTime();
            var reader = new Cr2Decoder(input);
            short[] samples = reader.mosaic();
            long elapsed = System.nanoTime() - start;
            long hash = 0xcbf29ce484222325L;
            for (short sample : samples) hash = (hash ^ (sample & 0xffffL)) * 0x100000001b3L;
            System.out.printf("Java %d %d %d %016x %d%n",
                    trial, reader.sensorWidth(), reader.sensorHeight(), hash, elapsed);
        }
    }

    public static void main(String[] args) throws IOException {
        byte[] bytes = Files.readAllBytes(Path.of(args[0]));
        for (int trial = -1; trial <= 5; trial++) run(bytes, trial);
    }
}
