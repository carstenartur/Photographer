import java.io.File;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import java.awt.Rectangle;
import java.util.Arrays;

class DngReference {
    public static void main(String[] args) throws Exception {
        for (String file : args) {
            var image = ImageIO.read(new File(file));
            int[] pixels = image.getRaster().getPixels(0, 0, 2, 2, (int[]) null);
            if (image.getWidth() != 2 || image.getHeight() != 2) throw new AssertionError(file);
            try (var input = new FileImageInputStream(new File(file))) {
                var reader = ImageIO.getImageReadersByFormatName("DNG").next();
                try {
                    reader.setInput(input);
                    var param = reader.getDefaultReadParam();
                    param.setSourceRegion(new Rectangle(1, 0, 1, 2));
                    param.setSourceSubsampling(1, 2, 0, 1);
                    var sample = reader.read(0, param).getRaster().getPixel(0, 0, (int[]) null);
                    if (!Arrays.equals(sample, Arrays.copyOfRange(pixels, pixels.length - sample.length, pixels.length))) {
                        throw new AssertionError("DNG region disagrees");
                    }
                } finally {
                    reader.dispose();
                }
            }
            System.out.println("DNG " + Arrays.toString(pixels));
        }
    }
}
