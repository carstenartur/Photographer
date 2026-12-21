import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import java.nio.file.Path;
import java.util.zip.CRC32;

/** Each timed pass includes file open, calibration, RGB development and a checksum. */
class Bands {
    public static void main(String[] args) throws Exception {
        for (String file : args) {
            long reference = -1;
            for (int rows : new int[]{32,8,64,16,128,32,32,128,16,64,8}) {
                long t = System.nanoTime();
                var crc = new CRC32();
                try (var decoder = new Cr3Decoder()) {
                    decoder.setInput(Path.of(file));
                    decoder.decodeRgb16Strips(Cr3DecodeOptions.cameraRendered().maxWorkers(1), rows, (y, strip) -> {
                        int w = strip.getWidth();
                        for (int j=0; j<strip.getHeight(); j++) {
                            for (int x=0; x<w; x+=64) {
                                int v = strip.getRaster().getSample(x,j,1);
                                crc.update(v);
                                crc.update(v >>> 8);
                            }
                        }
                    });
                }
                if (reference >= 0 && reference != crc.getValue()) throw new AssertionError("Output changed");
                if (reference >= 0) System.out.println("java "+Path.of(file).getFileName()+" "+rows+" "+
                        (System.nanoTime()-t)/1e6+" "+reference);
                reference = crc.getValue();
            }
        }
    }
}
