import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Generate nine virtual focus positions from the decoded Stanford People 7 light field. */
final class RefocusPeople {
    private static final int WIDTH = 541, HEIGHT = 376, VIEWS = 14;

    public static void main(String[] args) throws IOException {
        Path root = Path.of(args[0]);
        BufferedImage raw = ImageIO.read(root.resolve("st7").toFile());
        if (raw.getWidth() != WIDTH * VIEWS || raw.getHeight() != HEIGHT * VIEWS
                || raw.getSampleModel().getSampleSize(0) != 16) {
            throw new IOException("Unexpected People 7 ESLF layout");
        }
        Path output = Files.createDirectories(root.resolve("inputs/st14"));
        for (int i = 0; i < 9; i++) {
            BufferedImage image = refocus(raw, -.8 + i * .2);
            ImageIO.write(image, "png", output.resolve(i + ".png").toFile());
        }
    }

    private static BufferedImage refocus(BufferedImage raw, double shift) {
        double[] sums = new double[WIDTH * HEIGHT * 3];
        int count = 0;
        for (int u = -5; u <= 5; u++) {
            for (int v = -5; v <= 5; v++) {
                if (u * u + v * v > 25) continue;
                addView(raw, u, v, shift, sums);
                count++;
            }
        }
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        for (int k = 0; k < WIDTH * HEIGHT; k++) {
            int rgb = 0;
            for (int c = 0; c < 3; c++) {
                double level = sums[3 * k + c] / (65535. * count);
                rgb = rgb * 256 + (int) Math.round(255 * Math.pow(level, 1 / 2.2));
            }
            image.setRGB(k % WIDTH, k / WIDTH, rgb);
        }
        return image;
    }

    private static void addView(BufferedImage raw, int u, int v, double shift, double[] sums) {
        var raster = raw.getRaster();
        double du = shift * u, dv = shift * v;
        int a = (int) Math.floor(du), b = (int) Math.floor(dv);
        double t = du - a, s = dv - b;
        for (int y = 0; y < HEIGHT; y++) {
            int y1 = VIEWS * Math.clamp(y + b, 0, HEIGHT - 1) + v + 7;
            int y2 = VIEWS * Math.clamp(y + b + 1, 0, HEIGHT - 1) + v + 7;
            for (int x = 0; x < WIDTH; x++) {
                int x1 = VIEWS * Math.clamp(x + a, 0, WIDTH - 1) + u + 7;
                int x2 = VIEWS * Math.clamp(x + a + 1, 0, WIDTH - 1) + u + 7;
                for (int c = 0; c < 3; c++) {
                    double top = (1 - t) * raster.getSample(x1, y1, c) + t * raster.getSample(x2, y1, c);
                    double bottom = (1 - t) * raster.getSample(x1, y2, c) + t * raster.getSample(x2, y2, c);
                    sums[3 * (y * WIDTH + x) + c] += (1 - s) * top + s * bottom;
                }
            }
        }
    }
}
