import com.photographer.focusstack.cr3.processing.BayerDemosaicer;
import com.photographer.focusstack.cr3.processing.CameraColorMatrixRegistry;
import com.photographer.focusstack.cr3.raw.Cr3RawImage.BayerPattern;
import java.awt.Rectangle;

/** Regenerate the RGB16 reference fingerprint in DevelopmentTests with the JVM renderer. */
public final class DevelopmentReference {
    public static void main(String[] args) {
        short[] sites = new short[13 * 9];
        for (int i = 0; i < sites.length; i++) sites[i] = (short) ((i * 3317 + 203) & 0x3fff);
        long hash = 0xcbf29ce484222325L;
        for (BayerPattern pattern : new BayerPattern[] {
                    BayerPattern.RGGB, BayerPattern.GRBG, BayerPattern.GBRG, BayerPattern.BGGR}) {
            for (boolean srgb : new boolean[] {false, true}) {
                var image = BayerDemosaicer.develop16(sites, 13, 9, pattern, null, 0, 0,
                        new double[]{1.9, 1, 1.4}, 15360,
                        CameraColorMatrixRegistry.getMatrix("Canon PowerShot G5 X Mark II"),
                        new Rectangle(1, 1, 12, 8), 1, srgb, 1);
                for (int code : image.getRaster().getPixels(0, 0, 12, 8, (int[]) null)) {
                    hash = (hash ^ code) * 0x100000001b3L;
                }
            }
        }
        System.out.printf("%016x%n", hash);
    }
}
