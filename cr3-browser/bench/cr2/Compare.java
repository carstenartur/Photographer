import com.photographer.focusstack.dng.imageio.Cr2Decoder;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;

class Compare {
    public static void main(String[] args) throws Exception {
        ImageIO.getReaderFormatNames();
        for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
            if (line.startsWith("VmRSS:")) System.out.println(line.split("\\s+")[1]);
        }
        for (int i=0; i<4; i++) {
            long start = System.nanoTime();
            try (var in = new FileImageInputStream(new File(args[0]))) {
                var decoder = new Cr2Decoder(in);
                int value = switch (args[1]) {
                    case "rgb" -> decoder.develop().getRaster().getSample(0,0,0);
                    case "raw" -> decoder.mosaic()[0];
                    default -> throw new IllegalArgumentException();
                };
                System.out.println((System.nanoTime()-start)/1e6 + " " + value);
            }
        }
    }
}
