import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.raw.codec.CrxHeader;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import javax.imageio.stream.FileImageInputStream;
import java.io.File;
import com.photographer.focusstack.cr3.metadata.Cr3MetadataReader;
import com.photographer.focusstack.cr3.preview.Cr3PreviewExtractor;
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
                var metadata = Cr3MetadataReader.read(in, container);
                byte[] jpeg = container.prvwBox() == null
                        ? Cr3PreviewExtractor.extractPreviewBytes(in, container) : container.prvwBox().jpegData();
                var sha = MessageDigest.getInstance("SHA-256");
                System.out.println("REFERENCE\t" + new File(file).getName() + "\t"
                        + HexFormat.of().formatHex(sha.digest(buffer.array())) + "\t"
                        + HexFormat.of().formatHex(sha.digest(jpeg)) + "\t" + width + "\t" + height
                        + "\t" + metadata.isoSpeed() + "\t" + metadata.orientation() + "\t" + metadata.cameraModel());
            }
        }
    }
}
