package browser;

import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.container.Cr3Track;
import com.photographer.focusstack.cr3.raw.codec.CrxHeader;
import com.photographer.focusstack.cr3.raw.codec.BrowserPlanes;
import com.photographer.focusstack.cr3.raw.codec.CrxLosslessRawDecoder;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import com.photographer.focusstack.cr3.raw.codec.BayerCells;
import com.photographer.focusstack.cr3.metadata.Cr3ColorData;
import com.photographer.focusstack.cr3.metadata.Cr3MetadataReader;
import com.photographer.focusstack.cr3.processing.CameraColorMatrixRegistry;
import com.photographer.focusstack.cr3.processing.ToneModel;
import com.photographer.focusstack.cr3.processing.DualIlluminantColorMatrix;
import com.photographer.focusstack.cr3.processing.LensCalibration;
import org.teavm.jso.JSExport;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.JSBody;
import org.teavm.jso.typedarrays.Int32Array;
import org.teavm.jso.typedarrays.Int8Array;
import org.teavm.jso.typedarrays.Int16Array;

import java.io.IOException;

public final class Decoder {
    @JSFunctor
    public interface Rows extends JSObject {
        Int16Array read(int count);
    }

    private static Rows rows;

    /** Transfer the cursor to its caller before JS yields to another decode. */
    @JSExport
    public static Rows takeRows() {
        var result = rows;
        rows = null;
        return result;
    }

    private static String metadata;
    private static Int32Array planes;
    @JSExport public static Int32Array planes() { return planes; }
    private static String model;
    private static String lens;
    @JSExport public static String lens() { return lens; }
    @JSExport public static String model() { return model; }
    private static String error;

    @JSExport public static String metadata() { return metadata; }
    @JSExport public static String error() { return error; }

    @JSBody(params = {"dst", "i", "row"}, script =
            "for (let x = 0; x < row.length; ++x, i += 2) dst[i] = row[x];")
    private static native void writeRow(Int16Array dst, int i, Int32Array row);

    @JSExport
    public static Int16Array sensor(Int8Array file, boolean inspect, int maxEdge,
            int part, int parts, Int16Array output) {
        return sensor(new ImageInputStream(file), inspect, maxEdge, part, parts, output);
    }

    @JSExport
    public static Int16Array sensorRanges(int length, ImageInputStream.RangeReader reader) {
        return sensor(new ImageInputStream(length, reader), false, 0, 0, -1, null);
    }

    private static Int16Array sensor(ImageInputStream input, boolean inspect, int maxEdge,
            int part, int parts, Int16Array output) {
        metadata = null;
        planes = null;
        rows = null;
        error = null;
        try {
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
                    + color.greenBlueBlack() + color.blueBlack() + 2) / 4;
            int white = color == null || color.white() <= black ? (1 << depth) - 1 : color.white();
            metadata += "," + info.isoSpeed() + "," + info.orientation() + "," + black + "," + white;
            for (double gain : gains == null ? new double[]{1, 1, 1} : gains) metadata += "," + gain;
            int temp = info.makerNoteData() == null ? 0 : info.makerNoteData().colorTemperature();
            var matrix = temp > 0 && model != null && DualIlluminantColorMatrix.hasDualProfile(model)
                    ? DualIlluminantColorMatrix.getInterpolatedMatrix(model, temp)
                    : CameraColorMatrixRegistry.getMatrix(model);
            for (var row : matrix) {
                for (double value : row) metadata += "," + value;
            }
            lens = info.lensModel();
            int left = info.activeAreaLeft(), top = info.activeAreaTop();
            int right = info.activeAreaRight(), bottom = info.activeAreaBottom();
            if (left < 0 || top < 0 || right > w || bottom > h || right - left < 2 || bottom - top < 2) {
                left = top = 0;
                right = w;
                bottom = h;
            }
            int width = right - left, height = bottom - top;
            metadata += "," + left + "," + top + "," + width + "," + height + "," + info.pictureStyle()
                    + "," + ToneModel.supports(model, info.pictureStyle()) + "," + info.focalLengthMm();
            var profile = LensCalibration.find(model, lens, info.focalLengthMm(), info.fNumber(),
                    info.focusDistanceMetres(), width, height).orElse(null);
            if (profile != null) {
                metadata += "," + profile.a() + "," + profile.b() + "," + profile.c()
                        + "," + profile.redScale() + "," + profile.blueScale() + "," + profile.k1()
                        + "," + profile.k2() + "," + profile.k3() + "," + profile.crop(width, height);
            }
            if (inspect) return null;
            var frame = track.sample(0);
            var cncv = container.cncvBox();
            var version = CrxHeader.detectVersion(cmp, cncv == null ? null : cncv.versionString());
            var decoder = CrxSensorDecoder.prepare(input, frame.offset(), Math.toIntExact(frame.size()),
                    w, h, depth, version, cmp);
            if (parts == -1) {
                var stream = decoder.openRows();
                rows = count -> {
                    if (count < 1 || count > 256) throw new IllegalArgumentException("Invalid CRX band");
                    short[] band = new short[count*w];
                    try {
                        for (int i = 0; i < count; i++) {
                            if (!stream.read(band, i*w)) throw new IOException("Short CRX image");
                        }
                        return Int16Array.copyFromJavaArray(band);
                    } catch (Exception e) {
                        error = e.toString();
                        return null;
                    }
                };
                return null;
            }
            if (parts == 0) {
                if (cmp.isLossless()) {
                    planes = BrowserPlanes.directory(decoder, Math.toIntExact(frame.offset()), Math.toIntExact(input.length()));
                }
                return null;
            }
            if (maxEdge > 0) {
                var cells = BayerCells.read(decoder, left, top, width, height, maxEdge, 1);
                metadata += ";" + cells.width() + "," + cells.height();
                return Int16Array.copyFromJavaArray(cells.samples());
            }
            // Two workers split row parity, four split both CFA axes.
            // Write one row at a time into disjoint sites of the JS mosaic.
            if ((parts != 1 && parts != 2 && parts != 4) || part < 0 || part >= parts
                    || (output != null && output.getLength() != w * h)) {
                throw new IOException("Invalid CRX partition");
            }
            int dx = parts == 4 ? 2 : 1;
            int dy = parts == 1 ? 1 : 2;
            Int16Array mosaic = output == null ? new Int16Array(w * h) : output;
            decoder.decodeSelectedRows((x, y, row) -> {
                if (y % dy + x % dx * dy == part) {
                    writeRow(mosaic, y * w + x, Int32Array.copyFromJavaArray(row));
                }
            }, 1, (x, y, columns, rows) -> y % dy + x % dx * dy == part ? rows : 0, true);
            return mosaic;
        } catch (Exception e) {
            error = e.toString();
            return null;
        }
    }

    @JSExport
    public static Int8Array preview(Int8Array file) {
        error = null;
        try {
            int length = file.getLength();
            var container = Cr3Parser.parse(new ImageInputStream(file));
            var preview = container.prvwBox();
            if (preview != null && preview.jpegData().length > 0) return Int8Array.copyFromJavaArray(preview.jpegData());
            for (var track : container.tracks()) {
                if ((track.type() == Cr3Track.TrackType.JPEG_BIG || track.type() == Cr3Track.TrackType.JPEG_PREVIEW)
                        && track.sampleCount() > 0) {
                    var sample = track.sample(0);
                    int start = Math.toIntExact(sample.offset());
                    int end = Math.addExact(start, Math.toIntExact(sample.size()));
                    if (start >= 0 && end <= length) return ImageInputStream.slice(file, start, end);
                }
            }
            throw new IOException("No JPEG preview");
        } catch (Exception e) {
            error = e.toString();
            return null;
        }
    }
}
