import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

public class Measure {
    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(Path.of(args[1]));
            var image = switch (args[0]) {
                case "raw" -> decoder.decode(Cr3DecodeOptions.rawSensor());
                case "rgb" -> decoder.decode(Cr3DecodeOptions.cameraRendered());
                case "preview" -> decoder.decodeCellPreview(Cr3DecodeOptions.cameraRendered(), 1600);
                default -> throw new IllegalArgumentException(args[0]);
            };
            double ms = (System.nanoTime() - start) / 1e6;
            String peak = Files.readAllLines(Path.of("/proc/self/status")).stream()
                    .filter(s -> s.startsWith("VmHWM:")).findFirst().orElseThrow();
            System.out.printf(Locale.ROOT, "Java %s %dx%d %.1f %.1f%n", args[0], image.getWidth(),
                    image.getHeight(), ms, Long.parseLong(peak.split("\\s+")[1]) / 1024.);
        }
    }
}
