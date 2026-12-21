import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import java.nio.file.Path;

/** Reopen the original each pass. Do not retain decoded images or calibration between passes. */
public final class Full {
    private Full() {}

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < 4; i++) {
            long start = System.nanoTime();
            try (var decoder = new Cr3Decoder()) {
                decoder.setInput(Path.of(args[0]));
                var image = decoder.decode(Cr3DecodeOptions.cameraRendered()
                        .memoryMode(Cr3DecodeOptions.MemoryMode.LOW_MEMORY));
                if (image.getRaster().getNumBands() != 3 || image.getSampleModel().getSampleSize(0) != 16) {
                    throw new AssertionError("Expected RGB16");
                }
                System.out.println((System.nanoTime() - start) / 1e6 + " " + image.getRaster().getSample(0,0,0));
            }
        }
    }
}
