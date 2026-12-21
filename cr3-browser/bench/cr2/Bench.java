import com.photographer.focusstack.dng.imageio.Cr2Decoder;
import java.io.File;
import javax.imageio.ImageIO;

class Bench {
    public static void main(String[] args) throws Exception {
        short[] data = null;
        for (int i = 0; i < 4; i++) {
            long start = System.nanoTime();
            try (var stream = ImageIO.createImageInputStream(new File(args[0]))) {
                var decoder = new Cr2Decoder(stream);
                if (data == null) data = decoder.mosaic();
                else decoder.readMosaic(data);
                System.out.println((System.nanoTime()-start)/1e6 + " " + data[0]);
            }
        }
    }
}
