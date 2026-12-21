import com.photographer.focusstack.face.analysis.PortraitFace;
import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFocusStack;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/** Optional MFIFB Aymaz 01 replay. Neither the files nor output pixels belong in the repository. */
public final class AymazReplay {
    private static final String BASE = "https://raw.githubusercontent.com/xingchenzhang/MFIFB/"
            + "a3cc5104613c97c58e9c9f9da9fd075bd72c12f8/input/aymaz_01/aymaz_01_";
    private static final PortraitFace FACE = new PortraitFace(new Point(269, 217), new Point(380, 211),
            new Point(326, 282), new Point(294, 347), new Point(359, 346));

    public static void main(String[] args) throws Exception {
        boolean download = args.length == 1 && args[0].equals("--fetch-aymaz");
        if (!download && args.length != 2) {
            System.out.println("Supply the paths to Aymaz 01 A and B, in that order. "
                    + "Use --fetch-aymaz only if permitted to download and process both images from GitHub.");
            return;
        }
        var a = input(download ? null : Path.of(args[0]), "A",
                "6b4258c8650128e88bd79b68be85a72d13e91cac6798c9bb70a0ad902597cd1a");
        var b = input(download ? null : Path.of(args[1]), "B",
                "833ef03fba579ad4d0f7f16e215cfb72e8da3f840629e929d5139122ca084330");
        var stack = new PortraitFocusStack(b, FACE, new Settings(0, 0, 100, false, true, Map.of()), 2);
        stack.add(a, FACE, 1);
        var result = stack.finish().result().image();
        var output = Files.createTempDirectory(Path.of("."), "aymaz-");
        ImageIO.write(b, "png", output.resolve("reference.png").toFile());
        ImageIO.write(result, "png", output.resolve("portrait.png").toFile());
        System.out.printf(Locale.ROOT, "Right eye MAE %.2f -> %.2f. Left eye MAE %.2f. Open both PNGs from %s%n",
                error(b, a, 392, 214), error(result, a, 392, 214), error(result, b, 261, 216), output.toRealPath());
    }

    private static BufferedImage input(Path path, String side, String expected) throws Exception {
        byte[] bytes;
        if (path == null) {
            var request = HttpRequest.newBuilder(URI.create(BASE + side + ".bmp")).timeout(Duration.ofSeconds(30)).build();
            try (var client = HttpClient.newHttpClient()) {
                var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                try (var body = response.body()) {
                    if (response.statusCode() != 200) throw new IOException("Download failed " + response.statusCode());
                    bytes = body.readNBytes(300000);
                }
            }
        } else {
            if (Files.size(path) > 300000) throw new IOException("Unexpected file size");
            bytes = Files.readAllBytes(path);
        }
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!expected.equals(digest)) throw new IOException("Unexpected Aymaz 01 input " + side);
        var raw = ImageIO.read(new ByteArrayInputStream(bytes));
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 512; y++) {
            for (int x = 0; x < 512; x++) image.setRGB(x, y, raw.getRaster().getSample(x, y, 0) * 0x10101);
        }
        return image;
    }

    private static double error(BufferedImage actual, BufferedImage truth, int x, int y) {
        long sum = 0;
        for (int j = y - 8; j < y + 8; j++) {
            for (int i = x - 12; i < x + 12; i++) {
                sum += Math.abs((actual.getRGB(i, j) & 255) - (truth.getRGB(i, j) & 255));
            }
        }
        return sum / 384.;
    }
}
