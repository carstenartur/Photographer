package browser;

import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.container.Cr3Track;
import com.photographer.focusstack.cr3.raw.codec.CrxHeader;
import com.photographer.focusstack.cr3.raw.codec.CrxLosslessRawDecoder;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import com.photographer.focusstack.cr3.metadata.Cr3ColorData;
import com.photographer.focusstack.cr3.metadata.Cr3MetadataReader;
import com.photographer.focusstack.cr3.processing.CameraColorMatrixRegistry;
import com.photographer.focusstack.cr3.processing.CameraToneCurve;
import com.photographer.focusstack.cr3.processing.DualIlluminantColorMatrix;
import com.photographer.focusstack.cr3.processing.LensProfiles;
import org.teavm.jso.JSExport;
import org.teavm.jso.typedarrays.Int8Array;
import org.teavm.jso.typedarrays.Int16Array;

import java.io.IOException;

public final class Decoder {
    private static String metadata;
    private static String model;
    private static String lens;
    @JSExport public static String lens() { return lens; }
    @JSExport public static String model() { return model; }
    private static String error;

    @JSExport public static String metadata() { return metadata; }
    @JSExport public static String error() { return error; }

    @JSExport
    public static Int16Array sensor(Int8Array file, boolean inspect, int maxEdge) {
        metadata = null;
        error = null;
        try {
            var input = new ImageInputStream(file);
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
                    + "," + CameraToneCurve.supports(model, info.pictureStyle()) + "," + info.focalLengthMm();
            var profile = LensProfiles.find(model, lens, info.focalLengthMm(), info.fNumber(),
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
            if (maxEdge > 0) {
                // A preview retains one complete Bayer cell per even sampling step.
                int step = 2 * Math.max(1, (Math.max(width, height) + 2 * maxEdge - 1) / (2 * maxEdge));
                int cols = 1 + (width - 2) / step, rows = 1 + (height - 2) / step;
                int x0 = left, y0 = top;
                short[] cells = new short[cols * rows * 4];
                decoder.decodeRows((x, y, row) -> {
                    int dy = y - y0;
                    if (dy < 0 || dy % step > 1 || dy / step >= rows) return;
                    int phase = (x - x0) & 1;
                    int start = (x0 + phase - x) / 2;
                    int stride = step / 2;
                    int first = Math.max(0, Math.floorDiv(-start + stride - 1, stride));
                    int out = 4 * (dy / step * cols + first) + 2 * (dy & 1) + phase;
                    for (int j = first, i = start + first * stride; j < cols && i < row.length;
                            j++, i += stride, out += 4) cells[out] = (short) row[i];
                });
                metadata += ";" + cols + "," + rows;
                return Int16Array.copyFromJavaArray(cells);
            }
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
