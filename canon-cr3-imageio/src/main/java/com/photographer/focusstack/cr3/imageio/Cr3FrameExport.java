package com.photographer.focusstack.cr3.imageio;

import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.container.Cr3Track;
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.dng.imageio.DngImageMetadata;
import com.photographer.focusstack.dng.imageio.DngImageWriterSpi;
import javax.imageio.*;
import java.awt.image.BufferedImage;
import java.io.*;

/** Shared selected-sample export for file and server adapters. All indices are zero-based. */
public final class Cr3FrameExport {
    private Cr3FrameExport() {}

    public enum Format {
        CRX("crx", "application/octet-stream"), TIFF("tif", "image/tiff"),
        DNG("dng", "image/x-adobe-dng"), PNG("png", "image/png"), JPEG("jpg", "image/jpeg");

        public final String extension;
        public final String mediaType;
        Format(String extension, String mediaType) {
            this.extension = extension;
            this.mediaType = mediaType;
        }
    }

    /** Returns validated DNG metadata for the primary first sample, or null when unavailable. */
    public static DngImageMetadata calibration(Cr3Decoder decoder) {
        if (decoder.getMetadata() == null) return null;
        var calibration = Cr3SensorCalibration.from(decoder.getContainer(), decoder.getCaptureColorData());
        try {
            return DngImageMetadata.fromCr3(new Cr3ImageMetadata(decoder.getMetadata(), calibration));
        } catch (IIOException unavailable) {
            return null;
        }
    }

    public static void write(Cr3Decoder decoder, Cr3Track track, int index, Format format,
                             int workers, OutputStream out) throws IOException, Cr3Exception {
        requireSelection(decoder, track, index);
        if (format == Format.CRX) {
            decoder.copyEncodedSample(track.index(), index, out);
            return;
        }
        boolean secondary = track.type() == Cr3Track.TrackType.CRX_DUAL_PIXEL;
        if (secondary && format != Format.TIFF) throw new IIOException("Secondary sensors support native TIFF or encoded CRX");
        if (format == Format.DNG) {
            var metadata = index == 0 ? calibration(decoder) : null;
            if (metadata == null) throw new IIOException("No matched DNG calibration; select native TIFF");
            var sensor = decoder.selectFrame(index).decode(Cr3DecodeOptions.rawSensor().maxWorkers(workers));
            var writer = new DngImageWriterSpi().createWriterInstance();
            try (var stream = ImageIO.createImageOutputStream(out)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(sensor, null, metadata), writer.getDefaultWriteParam());
            } finally { writer.dispose(); }
            return;
        }
        BufferedImage image;
        if (secondary) image = decoder.readSecondarySensor(track.index(), index, workers);
        else {
            var options = format == Format.TIFF ? Cr3DecodeOptions.rawSensor() : Cr3DecodeOptions.rawProcessed();
            image = decoder.selectFrame(index).decode(options.maxWorkers(workers));
        }
        if (!ImageIO.write(image, format.name(), out)) throw new IIOException("Missing " + format + " image writer");
    }

    private static void requireSelection(Cr3Decoder decoder, Cr3Track track, int index) {
        if (decoder.getRawTracks().stream().noneMatch(candidate -> candidate == track)) {
            throw new IllegalArgumentException("RAW track does not belong to this input");
        }
        track.sample(index);
    }

    /** Develops only the requested display grid. Secondary previews scale native codes to gray. */
    public static BufferedImage preview(Cr3Decoder decoder, Cr3Track track, int index, int maxSide, int workers)
            throws IOException, Cr3Exception {
        requireSelection(decoder, track, index);
        if (maxSide < 1 || maxSide > 1600) throw new IllegalArgumentException("Invalid preview size");
        if (track.type() != Cr3Track.TrackType.CRX_DUAL_PIXEL) {
            var frame = decoder.selectFrame(index);
            var options = Cr3DecodeOptions.rawProcessed().applyLensCorrection(false).maxWorkers(workers);
            var bounds = frame.getRawProcessedBounds(options);
            int step = Math.ceilDiv(Math.max(bounds.width, bounds.height), maxSide);
            return frame.decodeRawProcessedRegion(options, null, step, step);
        }
        if (track.cmp1() == null) throw new IIOException("Unavailable secondary geometry");
        var cmp = track.cmp1();
        int step = Math.ceilDiv(Math.max(cmp.imageWidth(), cmp.imageHeight()), maxSide);
        var sensor = decoder.readSecondarySensor(track.index(), index, workers, step);
        var gray = new BufferedImage(sensor.getWidth(), sensor.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        int white = (1 << cmp.bitsPerSample()) - 1;
        for (int y = 0; y < sensor.getHeight(); y++) {
            for (int x = 0; x < sensor.getWidth(); x++) {
                int value = sensor.getRaster().getSample(x, y, 0);
                gray.getRaster().setSample(x, y, 0, (value * 255 + white / 2) / white);
            }
        }
        return gray;
    }
}
