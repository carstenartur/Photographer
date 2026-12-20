import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.raw.codec.CrxHeader;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import javax.imageio.stream.FileImageInputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.HexFormat;

public class Reference {
    public static void main(String[] args) throws Exception {
        for (String file : args) {
            try (var in = new FileImageInputStream(new File(file))) {
                var container = Cr3Parser.parse(in);
                var track = container.primaryRawTrack();
                var cmp = track.cmp1();
                var frame = track.sample(0);
                var cncv = container.cncvBox();
                var version = CrxHeader.detectVersion(cmp, cncv == null ? null : cncv.versionString());
                int width = cmp.imageWidth(), height = cmp.imageHeight();
                var sensor = CrxSensorDecoder.prepare(in, frame.offset(), Math.toIntExact(frame.size()),
                        width, height, cmp.bitsPerSample(), version, cmp);
                var buffer = ByteBuffer.allocate(width * height * 2).order(ByteOrder.LITTLE_ENDIAN);
                sensor.decodeRows((x, y, row) -> {
                    int i = 2 * (width * y + x);
                    for (int value : row) {
                        buffer.putShort(i, (short) value);
                        i += 4;
                    }
                });
                System.out.println(new File(file).getName() + " " + HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(buffer.array())));
            }
        }
    }
}
