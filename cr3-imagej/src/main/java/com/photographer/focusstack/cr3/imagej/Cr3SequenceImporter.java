package com.photographer.focusstack.cr3.imagej;

import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.container.Cr3Track;
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.processing.LensSource;
import ij.*;
import ij.gui.GenericDialog;
import ij.io.OpenDialog;
import ij.plugin.PlugIn;
import ij.process.*;
import java.awt.Rectangle;
import java.awt.image.DataBufferUShort;
import java.io.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/** Opens a temporal sequence. Only the most recently requested frame is retained by the stack. */
public final class Cr3SequenceImporter implements PlugIn {
    @Override public void run(String arg) {
        String file = arg == null || arg.isBlank() ? new OpenDialog("Open CR3 Burst Sequence", null).getPath() : arg;
        if (file == null) return;
        var path = Path.of(file);
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(path);
            var tracks = decoder.getRawTracks();
            if (tracks.isEmpty()) throw new IOException("No RAW samples");
            String[] choices = tracks.stream().map(t -> "Track %d · %s · %d samples"
                    .formatted(t.index(), t.type(), t.sampleCount())).toArray(String[]::new);
            var dialog = new GenericDialog("CR3 Burst Sequence");
            dialog.addChoice("Sensor track", choices, choices[0]);
            dialog.addChoice("Output", new String[]{"Native sensor (16-bit)", "Developed RGB (16-bit)"}, "Native sensor (16-bit)");
            dialog.addNumericField("First sample (zero-based)", 0, 0);
            dialog.addNumericField("Last sample (inclusive; -1 for last)", -1, 0);
            dialog.showDialog();
            if (dialog.wasCanceled()) return;
            var track = tracks.get(dialog.getNextChoiceIndex());
            boolean color = dialog.getNextChoiceIndex() == 1;
            double first = dialog.getNextNumber(), last = dialog.getNextNumber();
            if (dialog.invalidNumber() || first != (int) first || last != (int) last) {
                throw new IOException("Enter integer sample indices");
            }
            openSequence(path, track.index(), (int) first, last == -1 ? track.sampleCount() - 1 : (int) last, color,
                    color ? Cr3ColorImporter.selectedSource() : LensSource.BUILT_IN).show();
        } catch (Cr3Exception | IOException | RuntimeException e) {
            IJ.error("CR3 Burst Sequence", e.getMessage());
        }
    }

    /** Opens native or primary developed frames as C × 1 × T, including a one-sample selection. */
    public static ImagePlus openSequence(Path path, int trackIndex, int first, int last, boolean color) throws IOException {
        return openSequence(path, trackIndex, first, last, color, LensSource.BUILT_IN);
    }

    /** Resolve all selected frames before ImageJ requests the first virtual slice. */
    public static ImagePlus openSequence(Path path, int trackIndex, int first, int last, boolean color,
                                         LensSource source) throws IOException {
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(path);
            var track = decoder.getRawTracks().stream().filter(t -> t.index() == trackIndex).findFirst()
                    .orElseThrow(() -> new IOException("Unknown RAW track"));
            if (first < 0 || last < first || last >= track.sampleCount()) throw new IOException("Invalid sample range");
            boolean secondary = track.type() == Cr3Track.TrackType.CRX_DUAL_PIXEL;
            if (secondary && color) throw new IOException("Secondary tracks require native sensor output");
            Rectangle size;
            var options = Cr3DecodeOptions.cameraRendered().lensSource(source).maxWorkers(1);
            if (color) {
                var initial = decoder.selectFrame(first);
                size = initial.getRawProcessedBounds(options);
                var reference = initial.resolveLens(options);
                for (int i = first + 1; i <= last; i++) {
                    var frame = decoder.selectFrame(i);
                    if (!size.equals(frame.getRawProcessedBounds(options))) {
                        throw new IOException("Developed frame bounds differ; select a sensor sequence or a uniform range");
                    }
                    if (options.applyLensCorrection() && !sameField(reference, frame.resolveLens(options))) {
                        options.applyLensCorrection(false);
                        IJ.log("CR3: disabling lens correction for all frames, incompatible profile or crop at sample " + i);
                    }
                }
                if (reference != null && options.applyLensCorrection()) IJ.log(reference.description());
            } else {
                size = track.cmp1() == null ? new Rectangle(track.width(), track.height())
                        : new Rectangle(track.cmp1().imageWidth(), track.cmp1().imageHeight());
            }
            if (size.isEmpty()) throw new IOException("Unknown sensor dimensions");
            var stack = new Frames(path, trackIndex, first, last, color, secondary, size, options);
            var image = new ImagePlus(path.getFileName() + " · track " + trackIndex, stack);
            image.setDimensions(color ? 3 : 1, 1, last - first + 1);
            image.setOpenAsHyperStack(true);
            image.setIgnoreGlobalCalibration(true);
            if (!color) return image;
            var rgb = new CompositeImage(image, CompositeImage.COMPOSITE);
            rgb.setIgnoreGlobalCalibration(true);
            for (int c = 1; c <= 3; c++) { rgb.getChannelLut(c).min = 0; rgb.getChannelLut(c).max = 65535; }
            return rgb;
        } catch (Cr3Exception e) {
            throw new IOException("Unsupported CR3 sequence", e);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    static boolean sameField(LensSource.Match first, LensSource.Match next) {
        return first == null ? next == null : first.sharesField(next);
    }

    private static final class Frames extends VirtualStack {
        final Cr3DecodeOptions options;
        final Path path;
        final int track, first, count, channels;
        final boolean secondary;
        final BasicFileAttributes original;
        int cached = -1;
        short[][] planes;

        Frames(Path path, int track, int first, int last, boolean color, boolean secondary, Rectangle size,
               Cr3DecodeOptions options) throws IOException {
            super(size.width, size.height);
            this.options = options;
            this.path = path;
            this.original = Files.readAttributes(path, BasicFileAttributes.class);
            this.track = track;
            this.first = first;
            this.count = last - first + 1;
            this.channels = color ? 3 : 1;
            this.secondary = secondary;
            setBitDepth(16);
        }

        @Override public int getSize() { return channels * count; }
        @Override public int size() { return getSize(); }
        @Override public String getSliceLabel(int n) {
            int i = Objects.checkIndex(n - 1, getSize());
            String channel = channels == 1 ? "native" : new String[]{"red", "green", "blue"}[i % channels];
            return "track %d / sample %d / %s".formatted(track, first + i / channels, channel);
        }
        @Override public synchronized ImageProcessor getProcessor(int n) {
            int i = Objects.checkIndex(n - 1, getSize());
            int sample = first + i / channels;
            if (cached != sample) {
                try (var decoder = new Cr3Decoder()) {
                    var current = Files.readAttributes(path, BasicFileAttributes.class);
                    if (current.size() != original.size() || !current.lastModifiedTime().equals(original.lastModifiedTime())
                            || !Objects.equals(current.fileKey(), original.fileKey())) {
                        throw new IOException("Source file changed while the sequence was open");
                    }
                    decoder.setInput(path);
                    var image = secondary ? decoder.readSecondarySensor(track, sample, 1)
                            : decoder.selectFrame(sample).decode(channels == 1 ? Cr3DecodeOptions.rawSensor().maxWorkers(1)
                            : options.copy());
                    if (image.getWidth() != getWidth() || image.getHeight() != getHeight()) {
                        throw new IOException("Frame dimensions changed");
                    }
                    var raster = image.getRaster();
                    if (channels == 1) planes = new short[][]{((DataBufferUShort) raster.getDataBuffer()).getData()};
                    else planes = Cr3ColorImporter.ownedPlanes(raster);
                    cached = sample;
                } catch (IOException | Cr3Exception e) {
                    throw new UncheckedIOException(new IOException("Could not read RAW sample " + sample, e));
                }
            }
            return new ShortProcessor(getWidth(), getHeight(), planes[i % channels], null);
        }
    }
}
