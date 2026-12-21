import com.photographer.focusstack.dng.imageio.Cr2Decoder;
import java.io.File;
import javax.imageio.stream.FileImageInputStream;

/** Verify segment coverage under a smaller heap than one full sensor frame. */
class Segments {
    public static void main(String[] args) throws Exception {
        for (String file : args) {
            try (var in = new FileImageInputStream(new File(file))) {
                var decoder = new Cr2Decoder(in);
                int[] next = new int[decoder.activeHeight()];
                long[] sum = {0};
                decoder.developTo((x,y,n,pixels) -> {
                    if (next[y] != x || n <= 0) throw new AssertionError("Gap or overlap");
                    next[y] += n;
                    for (int i=0; i<3*n; i++) sum[0] += Short.toUnsignedInt(pixels[i]);
                });
                for (int end : next) {
                    if (end != decoder.activeWidth()) throw new AssertionError("Missing pixels");
                }
                System.out.println(file + " " + sum[0]);
            }
        }
    }
}
