package browser;

import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.container.Cr3Track;
import com.photographer.focusstack.cr3.raw.codec.CrxHeader;
import com.photographer.focusstack.cr3.raw.codec.CrxLosslessRawDecoder;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import com.photographer.focusstack.cr3.metadata.Cr3ColorData;
import com.photographer.focusstack.cr3.metadata.Cr3MetadataReader;
import com.photographer.focusstack.cr3.processing.CameraColorMatrixRegistry;
import org.teavm.jso.JSExport;
import org.teavm.jso.typedarrays.Int8Array;
import org.teavm.jso.typedarrays.Int16Array;

import java.io.IOException;
import java.util.Arrays;

public final class Decoder {
    private static String metadata;
    private static String model;
    @JSExport public static String model() { return model; }
    private static String error;

    @JSExport public static String metadata() { return metadata; }
    @JSExport public static String error() { return error; }

    @JSExport
    public static Int16Array sensor(Int8Array file, boolean inspect) {
        metadata = null;
        error = null;
        try {
            var input = new ImageInputStream(file.copyToJavaArray());
            var container = Cr3Parser.parse(input);
            var track = container.primaryRawTrack();
            if (track == null || track.cmp1() == null) throw new IOException("Missing primary CRX track or CMP1");
            var cmp = track.cmp1();
            int w = cmp.imageWidth(), h = cmp.imageHeight(), depth = cmp.bitsPerSample();
            if (w < 2 || h < 2 || w > 16384 || h > 16384 || (long) w * h > 55_000_000
                    || depth < 8 || depth > 16 || cmp.cfaLayout() < 0 || cmp.cfaLayout() > 3) {
                throw new IOException("Unsupported CRX dimensions, depth or CFA");
            }
            metadata = w + "," + h + "," + depth + "," + CrxLosslessRawDecoder.resolveBayerPattern(cmp).name()
                    + "," + track.sampleCount();
            var info = Cr3MetadataReader.read(input, container);
            model = info.cameraModel();
            var color = Cr3ColorData.read(input, container);
            var gains = color == null ? null : color.whiteBalanceMultipliers();
            if (gains == null) gains = info.whiteBalanceMultipliers();
            int black = color == null ? 0 : (color.redBlack() + color.greenRedBlack()
                    + color.greenBlueBlack() + color.blueBlack()) / 4;
            int white = color == null || color.white() <= black ? (1 << depth) - 1 : color.white();
            metadata += "," + info.isoSpeed() + "," + info.orientation() + "," + black + "," + white;
            for (double gain : gains == null ? new double[]{1, 1, 1} : gains) metadata += "," + gain;
            for (var row : CameraColorMatrixRegistry.getMatrix(model)) {
                for (double value : row) metadata += "," + value;
            }
            if (inspect) return null;
            var frame = track.sample(0);
            var cncv = container.cncvBox();
            var version = CrxHeader.detectVersion(cmp, cncv == null ? null : cncv.versionString());
            var decoder = CrxSensorDecoder.prepare(input, frame.offset(), Math.toIntExact(frame.size()),
                    w, h, depth, version, cmp);
            short[] mosaic = new short[w * h];
            decoder.decodeRows((x, y, row) -> {
                int i = y * w + x;
                for (int value : row) {
                    mosaic[i] = (short) value;
                    i += 2;
                }
            });
            return Int16Array.copyFromJavaArray(mosaic);
        } catch (Exception e) {
            error = e.toString();
            return null;
        }
    }

    @JSExport
    public static Int8Array preview(Int8Array file) {
        error = null;
        try {
            byte[] data = file.copyToJavaArray();
            var container = Cr3Parser.parse(new ImageInputStream(data));
            var preview = container.prvwBox();
            if (preview != null && preview.jpegData().length > 0) return Int8Array.copyFromJavaArray(preview.jpegData());
            for (var track : container.tracks()) {
                if ((track.type() == Cr3Track.TrackType.JPEG_BIG || track.type() == Cr3Track.TrackType.JPEG_PREVIEW)
                        && track.sampleCount() > 0) {
                    var sample = track.sample(0);
                    int start = Math.toIntExact(sample.offset());
                    int end = Math.addExact(start, Math.toIntExact(sample.size()));
                    if (start >= 0 && end <= data.length) return Int8Array.copyFromJavaArray(Arrays.copyOfRange(data, start, end));
                }
            }
            throw new IOException("No JPEG preview");
        } catch (Exception e) {
            error = e.toString();
            return null;
        }
    }
}
