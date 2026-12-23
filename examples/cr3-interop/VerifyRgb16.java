import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import javax.imageio.ImageIO;

import org.scijava.io.location.FileLocation;

public class VerifyRgb16 {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected one CR3 file");
        BufferedImage rgb = ImageIO.read(new File(args[0]));
        require(rgb != null && rgb.getRaster().getTransferType() == DataBuffer.TYPE_USHORT
                && Arrays.equals(rgb.getSampleModel().getSampleSize(), new int[]{16, 16, 16}));
        var path = Files.createTempFile("cr3-color-", ".tif");
        try {
            writeTiff(path.toFile(), rgb);
            twelveMonkeys(path.toFile(), rgb);
            scifio(path.toFile(), rgb);
            bioFormats(path.toFile(), rgb);
            System.out.printf("All three readers matched %d x %d RGB16%n", rgb.getWidth(), rgb.getHeight());
        } finally {
            Files.deleteIfExists(path);
        }
    }

    static void writeTiff(File file, BufferedImage rgb) throws Exception {
        var writers = ImageIO.getImageWritersByFormatName("TIFF");
        while (writers.hasNext()) {
            var writer = writers.next();
            try {
                if (writer.getClass().getModule() != ImageIO.class.getModule()) continue;
                try (var stream = ImageIO.createImageOutputStream(file)) {
                    writer.setOutput(stream);
                    writer.write(rgb);
                }
                return;
            } finally {
                writer.dispose();
            }
        }
        throw new IllegalStateException("Missing JDK TIFF writer");
    }

    static void twelveMonkeys(File file, BufferedImage rgb) throws Exception {
        var readers = ImageIO.getImageReadersByFormatName("TIFF");
        while (readers.hasNext()) {
            var reader = readers.next();
            try (var stream = ImageIO.createImageInputStream(file)) {
                if (!reader.getClass().getName().startsWith("com.twelvemonkeys.")) continue;
                reader.setInput(stream);
                var actual = reader.read(0).getRaster();
                int w = rgb.getWidth();
                require(actual.getWidth() == w && actual.getHeight() == rgb.getHeight()
                        && actual.getTransferType() == DataBuffer.TYPE_USHORT && actual.getNumBands() == 3);
                for (int y = 0; y < rgb.getHeight(); y++) {
                    require(Arrays.equals(rgb.getRaster().getPixels(0, y, w, 1, (int[]) null),
                            actual.getPixels(0, y, w, 1, (int[]) null)));
                }
                return;
            } finally {
                reader.dispose();
            }
        }
        throw new IllegalStateException("Missing TwelveMonkeys TIFF reader");
    }

    static void scifio(File file, BufferedImage rgb) throws Exception {
        var context = new io.scif.SCIFIO().context();
        try (var parser = new io.scif.formats.tiff.TiffParser(context, new FileLocation(file))) {
            var ifd = parser.getFirstIFD();
            require(ifd.getImageWidth() == rgb.getWidth() && ifd.getImageLength() == rgb.getHeight()
                    && ifd.getSamplesPerPixel() == 3 && ifd.getPixelType() == io.scif.util.FormatTools.UINT16);
            var bytes = new byte[6 * rgb.getWidth() * rgb.getHeight()];
            compare(rgb, parser.getSamples(ifd, bytes), ifd.isLittleEndian(), false);
        } finally {
            context.dispose();
        }
    }

    static void bioFormats(File file, BufferedImage rgb) throws Exception {
        try (var reader = new loci.formats.in.TiffReader()) {
            reader.setId(file.getAbsolutePath());
            require(reader.getSizeX() == rgb.getWidth() && reader.getSizeY() == rgb.getHeight()
                    && reader.getRGBChannelCount() == 3 && reader.getPixelType() == loci.formats.FormatTools.UINT16);
            compare(rgb, reader.openBytes(0), reader.isLittleEndian(), reader.isInterleaved());
        }
    }

    static void compare(BufferedImage rgb, byte[] bytes, boolean littleEndian, boolean interleaved) {
        var samples = ByteBuffer.wrap(bytes).order(littleEndian ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN)
                .asShortBuffer();
        int w = rgb.getWidth(), pixels = w * rgb.getHeight();
        require(bytes.length == 6L * pixels);
        for (int i = 0; i < pixels; i++) {
            for (int c = 0; c < 3; c++) {
                int index = interleaved ? i * 3 + c : c * pixels + i;
                if (Short.toUnsignedInt(samples.get(index)) != rgb.getRaster().getSample(i % w, i / w, c)) {
                    throw new AssertionError("Mismatch at pixel " + i + ", channel " + c);
                }
            }
        }
    }

    static void require(boolean valid) {
        if (!valid) throw new AssertionError("Expected matching RGB16 data");
    }
}
