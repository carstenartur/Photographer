import edf.EdfVariance;
import imageware.Builder;
import imageware.ImageWare;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import javax.imageio.ImageIO;

/** Independent, optional Fiji Extended Depth of Field 2.0.1 comparison. See docs/focus-pilot.md. */
class FijiVariance {
    public static void main(String[] args) throws Exception {
        Path series = Path.of(args[0]);
        List<Path> frames;
        try (var files = Files.list(series.resolve("frames"))) {
            frames = files.filter(p -> p.toString().endsWith(".png")).sorted().toList();
        }
        if (frames.size() < 2) throw new IllegalArgumentException("Need at least two registered frames");
        var first = ImageIO.read(frames.getFirst().toFile());
        int width = first.getWidth(), height = first.getHeight();
        var input = Builder.create(width, height, frames.size(), ImageWare.FLOAT);
        for (int z = 0; z < frames.size(); z++) {
            BufferedImage image = ImageIO.read(frames.get(z).toFile());
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int rgb = image.getRGB(x, y);
                    input.putPixel(x, y, z, 0.2126 * (rgb >> 16 & 255)
                            + 0.7152 * (rgb >> 8 & 255) + 0.0722 * (rgb & 255));
                }
            }
        }
        // EDF returns a one-based height map. Retain the original RGB values of the winning slice.
        var depth = new EdfVariance(5).process(input)[1];
        for (int z = 1; z < frames.size(); z++) {
            BufferedImage image = ImageIO.read(frames.get(z).toFile());
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    if (depth.getPixel(x, y, 0) == z + 1) first.setRGB(x, y, image.getRGB(x, y));
                }
            }
        }
        try (var out = Files.newOutputStream(series.resolve("fiji.png"), StandardOpenOption.CREATE_NEW)) {
            ImageIO.write(first, "png", out);
        }
    }
}
