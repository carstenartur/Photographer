package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.raw.Cr3Workers;
import com.photographer.focusstack.cr3.bmff.Cmp1Box;
import com.photographer.focusstack.cr3.container.Cr3Container;
import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.container.Cr3Track;
import com.photographer.focusstack.cr3.container.Cr3Sample;
import java.io.OutputStream;
import java.util.List;
import com.photographer.focusstack.cr3.decode.Cr3MemoryPolicy.ImageBytes;
import com.photographer.focusstack.cr3.metadata.Cr3ColorData;
import com.photographer.focusstack.cr3.metadata.Cr3Metadata;
import com.photographer.focusstack.cr3.metadata.Cr3MetadataReader;
import com.photographer.focusstack.cr3.preview.Cr3PreviewExtractor;
import com.photographer.focusstack.cr3.processing.BayerDemosaicer;
import com.photographer.focusstack.cr3.processing.BlackLevel;
import com.photographer.focusstack.cr3.processing.BlackLevelProcessor;
import com.photographer.focusstack.cr3.processing.CameraColorMatrixRegistry;
import com.photographer.focusstack.cr3.processing.CameraToneCurve;
import com.photographer.focusstack.cr3.processing.ColorMatrixProcessor;
import com.photographer.focusstack.cr3.processing.DualIlluminantColorMatrix;
import com.photographer.focusstack.cr3.processing.ExifOrientationTransformer;
import com.photographer.focusstack.cr3.processing.LensSource;
import com.photographer.focusstack.cr3.processing.RawLook;
import com.photographer.focusstack.cr3.processing.OpticalCorrection;
import com.photographer.focusstack.cr3.processing.ObBlackLevelEstimator;
import com.photographer.focusstack.cr3.processing.SrgbConverter;
import com.photographer.focusstack.cr3.processing.WhiteBalanceProcessor;
import com.photographer.focusstack.cr3.raw.Cr3RawImage;
import com.photographer.focusstack.cr3.raw.codec.CrxHeader;
import com.photographer.focusstack.cr3.raw.codec.CrxLosslessRawDecoder;
import com.photographer.focusstack.cr3.raw.codec.CrxLossyDecoder;
import com.photographer.focusstack.cr3.raw.codec.CrxSensorDecoder;
import com.photographer.focusstack.cr3.raw.codec.BayerCells;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBufferInt;
import java.awt.image.DataBufferUShort;
import java.awt.image.SinglePixelPackedSampleModel;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Decodes embedded images, Bayer mosaics and developed RGB from Canon CR3 files.
 *
 * <p>The decoder parses container and metadata at input selection. RAW reads prepare
 * the selected sample's bounded CRX directory and convert its tile-plane rows into
 * the chosen output. The decoder's input and metadata are mutable. Use one decoder
 * per concurrent import and keep its input open until the read completes.</p>
 *
 * <p>Usage:</p>
 * <pre>{@code
 * try (var decoder = new Cr3Decoder()) {
 *     decoder.setInput(Path.of("photo.cr3"));
 *     BufferedImage preview = decoder.decode(Cr3DecodeOptions.defaults());
 * }
 * }</pre>
 */
public final class Cr3Decoder implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Cr3Decoder.class);

    private ImageInputStream input;
    private Cr3Container container;
    private Cr3Track selectedTrack;
    private int selectedSample;
    private boolean borrowed;
    private Cr3Metadata fileMetadata;
    private Cr3Metadata metadata;
    private Cr3ColorData captureColorData;
    private boolean captureColorDataRead;
    // Per decoder/sample. Changing the active margin invalidates the optical-black estimate.
    private BlackLevel maskedBlack;
    private int maskedColumns;
    /**
     * Positional access to the same file handle as the owned input stream.
     * Null for streams supplied by the caller.
     */
    private FileChannel ownedChannel;

    /** Source used for the resolved black-level/pedestal value. */
    public enum PedestalSource {
        OB_PER_ROW,
        METADATA_PER_CHANNEL,
        DEFAULT_GLOBAL,
        EXPERIMENTAL_REFERENCE_MATCH
    }

    /**
     * Diagnostic report describing where the decoder resolved the pedestal
     * (black level) from for the current input.
     */
    public record PedestalReport(
            PedestalSource source,
            BlackLevel blackLevel,
            int activeAreaLeftColumns,
            int minObColumnsRequired,
            int[] metadataPerChannelBlackLevels,
            int rawWidth,
            int rawHeight,
            Integer rawFirstPixel,
            Integer rawActiveAreaFirstPixel
    ) {}

    /**
     * Sets the input stream for decoding.
     *
     * <p>The caller owns the stream and closes it. {@link #reset} and {@link #close}
     * release the decoder's reference. Parsing and sample reads can move the stream
     * position. Reserve the stream for this decoder while a read is in progress.</p>
     *
     * @param input the image input stream positioned at the first box of the CR3 image
     * @throws IOException if an I/O error occurs during initial parsing
     * @throws Cr3Exception if the file is not a valid CR3 file
     */
    public void setInput(ImageInputStream input) throws IOException, Cr3Exception {
        reset();
        var parsed = Cr3Parser.parse(input);
        var parsedMetadata = Cr3MetadataReader.read(input, parsed);
        this.input = input;
        this.container = parsed;
        this.metadata = parsedMetadata;
        this.fileMetadata = parsedMetadata;
        LOG.info("CR3 input set: {}", container);
    }

    /**
     * Opens a borrowed stream for bounded server-side sensor access. Catalogs and developed
     * views may request capture metadata. Payload-only operations skip metadata and cover bytes.
     */
    public void setSensorInput(ImageInputStream source, boolean metadataRequested) throws IOException, Cr3Exception {
        reset();
        var parsed = Cr3Parser.parseSensorTracks(source);
        boolean calibrationAvailable = metadataRequested;
        for (String name : List.of("CMT1", "CMT2", "CMT3", "CMT4")) {
            var box = parsed.moovBox().findDescendant(name);
            if (box != null && box.dataSize() > 512 * 1024) calibrationAvailable = false;
        }
        for (var track : parsed.tracks()) {
            if ("CTMD".equals(track.codecType()) && track.dataSize() > 512 * 1024) calibrationAvailable = false;
        }
        var parsedMetadata = calibrationAvailable ? Cr3MetadataReader.read(source, parsed) : null;
        input = source;
        container = parsed;
        metadata = parsedMetadata;
        fileMetadata = parsedMetadata;
    }

    /**
     * Opens a file for metadata, preview and bounded RAW subband reads.
     *
     * <p>The decoder takes ownership of the internally-opened stream; the caller
     * must invoke {@link #reset} or {@link #close} (or use the decoder in a
     * try-with-resources block) to release the underlying file handle.</p>
     *
     * <p>If parsing fails the internally-opened stream is closed before the
     * exception propagates so no file descriptor leaks on the error path.</p>
     *
     * @param file the CR3 file to decode
     * @throws IOException if the file cannot be opened or parsed
     * @throws Cr3Exception if the file is not a valid CR3 file
     */
    public void setInput(Path file) throws IOException, Cr3Exception {
        if (file == null) {
            throw new IllegalArgumentException("file must not be null");
        }
        reset();
        var source = new RandomAccessFile(file.toFile(), "r");
        var iis = new FileImageInputStream(source);
        // Parse into local variables first; only commit to the instance fields
        // once parsing succeeded, otherwise close the stream we just opened so
        // the file descriptor is released on the error path.
        Cr3Container parsedContainer;
        Cr3Metadata parsedMetadata;
        try {
            parsedContainer = Cr3Parser.parse(iis);
            parsedMetadata = Cr3MetadataReader.read(iis, parsedContainer);
        } catch (IOException | Cr3Exception | RuntimeException e) {
            try {
                iis.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
        this.input = iis;
        this.ownedChannel = source.getChannel();
        this.container = parsedContainer;
        this.metadata = parsedMetadata;
        this.fileMetadata = parsedMetadata;
        LOG.info("CR3 input set (file={}): {}", file, container);
    }

    /**
     * Decodes the CR3 file according to the given options.
     *
     * @param options decode options controlling output mode and processing
     * @return the decoded image
     * @throws Cr3Exception if decoding fails
     * @throws IOException  if an I/O error occurs
     * @throws IllegalStateException if no input has been set
     */
    public BufferedImage decode(Cr3DecodeOptions options) throws Cr3Exception, IOException {
        if (input == null || container == null) {
            throw new IllegalStateException("No input set — call setInput() first");
        }

        if (!hasCaptureMetadata() && (options.outputMode() == Cr3DecodeOptions.OutputMode.PREVIEW
                || options.outputMode() == Cr3DecodeOptions.OutputMode.THUMBNAIL)) {
            throw new Cr3Exception("No matched embedded image for selected sample");
        }
        LOG.info("Decoding CR3 with options: {}", options);

        return switch (options.outputMode()) {
            case PREVIEW -> Cr3PreviewExtractor.extractPreview(input, container);
            case THUMBNAIL -> Cr3PreviewExtractor.extractThumbnail(input, container);
            case RAW_PROCESSED -> decodeRawProcessedRegion(options, null);
            case RAW_LINEAR, RAW_SENSOR -> decodeRawRegion(options, null, 1, 1);
        };
    }

    /** Count of primary RAW samples, excluding JPEGs, metadata and additional sensor tracks. */
    public int getFrameCount() {
        var main = primaryTrack();
        return main == null ? 0 : main.sampleCount();
    }

    /** Available primary and explicitly identified secondary sensor tracks in movie order. */
    public List<Cr3Track> getRawTracks() {
        var main = primaryTrack();
        return container.tracks().stream().filter(t -> t == main || (t.sampleCount() > 0 && t.type() == Cr3Track.TrackType.CRX_DUAL_PIXEL))
                .toList();
    }

    /** Returns the primary RAW track, or null for a preview-only input. */
    public Cr3Track primaryTrack() {
        if (container == null) throw new IllegalStateException("No input set");
        return container.primaryRawTrack();
    }

    /**
     * Independent selection over the current source, valid while that source remains open.
     * The owner and views share a seekable input and must be used sequentially.
     * A nonzero selection has no verified frame-specific metadata or embedded JPEG.
     */
    public Cr3Decoder selectFrame(int index) {
        var track = primaryTrack();
        if (track == null && index == 0) return view(null, 0);
        if (track == null) throw new IndexOutOfBoundsException("No RAW frames");
        track.sample(index);
        return view(track, index);
    }

    private Cr3Decoder view(Cr3Track track, int index) {
        var view = new Cr3Decoder();
        view.borrowed = true;
        view.input = input;
        view.ownedChannel = ownedChannel;
        view.container = container;
        view.fileMetadata = fileMetadata;
        view.selectedTrack = track;
        view.selectedSample = index;
        view.metadata = view.hasCaptureMetadata() ? fileMetadata : null;
        return view;
    }

    private boolean hasCaptureMetadata() {
        return selectedSample == 0 && (selectedTrack == null
                || selectedTrack.type() != Cr3Track.TrackType.CRX_DUAL_PIXEL);
    }

    /** Reads one secondary mosaic in its recorded geometry and original sensor units. */
    public BufferedImage readSecondarySensor(int trackIndex, int index, int maxWorkers) throws IOException, Cr3Exception {
        return readSecondarySensor(trackIndex, index, maxWorkers, 1);
    }

    /** Samples an additional native mosaic at a positive spacing on both sensor axes. */
    public BufferedImage readSecondarySensor(int trackIndex, int index, int maxWorkers, int step)
            throws IOException, Cr3Exception {
        var track = sensorTrack(trackIndex);
        if (track.type() != Cr3Track.TrackType.CRX_DUAL_PIXEL) {
            throw new IllegalArgumentException("Expected an explicitly identified secondary RAW track");
        }
        track.sample(index);
        return view(track, index).decodeRawRegion(Cr3DecodeOptions.rawSensor().maxWorkers(maxWorkers), null, step, step);
    }

    /** Transfers exactly one compressed sample to a caller-owned output without a frame-sized allocation. */
    public void copyEncodedSample(int trackIndex, int index, OutputStream output) throws IOException {
        var sample = sensorTrack(trackIndex).sample(index);
        input.seek(sample.offset());
        byte[] buffer = new byte[64 * 1024];
        long remaining = sample.size();
        while (remaining > 0) {
            int length = (int) Math.min(buffer.length, remaining);
            input.readFully(buffer, 0, length);
            output.write(buffer, 0, length);
            remaining -= length;
        }
    }

    private Cr3Track sensorTrack(int index) {
        return getRawTracks().stream().filter(t -> t.index() == index).findFirst()
                .orElseThrow(() -> new IndexOutOfBoundsException("Unknown RAW track: " + index));
    }

    /**
     * Returns the parsed CR3 container structure.
     *
     * @return the container, or {@code null} if no input is set
     */
    public Cr3Container getContainer() {
        return container;
    }

    /**
     * Returns the extracted metadata.
     *
     * @return the metadata, or {@code null} if no input is set
     */
    public Cr3Metadata getMetadata() {
        return metadata;
    }

    /**
     * Resolves and returns a pedestal/black-level diagnostic report for the
     * current input without running the full RAW→RGB processing path.
     *
     * @return diagnostic pedestal report for the currently loaded CR3
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if an I/O error occurs
     * @throws IllegalStateException if no input has been set
     */
    public PedestalReport pedestalReport() throws Cr3Exception, IOException {
        if (input == null || container == null) {
            throw new IllegalStateException("No input set — call setInput() first");
        }
        Cr3RawImage rawImage = decodeRawBayer();
        BlackLevelResolution resolution = resolveBlackLevelResolution(
                ObBlackLevelEstimator.estimate(rawImage, metadata == null ? 0 : metadata.activeAreaLeft()));

        int activeAreaLeft = metadata != null ? metadata.activeAreaLeft() : 0;
        Integer activePixel = null;
        if (metadata != null
                && metadata.activeAreaTop() >= 0
                && metadata.activeAreaTop() < rawImage.height()
                && activeAreaLeft >= 0
                && activeAreaLeft < rawImage.width()) {
            activePixel = rawImage.data()[metadata.activeAreaTop() * rawImage.width() + activeAreaLeft];
        }

        return new PedestalReport(
                resolution.source(),
                resolution.blackLevel(),
                activeAreaLeft,
                ObBlackLevelEstimator.MIN_OB_COLUMNS,
                metadata != null && metadata.perChannelBlackLevels() != null
                        ? Arrays.copyOf(metadata.perChannelBlackLevels(), metadata.perChannelBlackLevels().length)
                        : null,
                rawImage.width(),
                rawImage.height(),
                rawImage.data().length > 0 ? rawImage.data()[0] : null,
                activePixel);
    }

    /**
     * Resets the decoder, releasing the input stream reference and closing the
     * underlying {@link ImageInputStream} when the decoder owns it (i.e. the
     * input was supplied via {@link #setInput(Path)}). Streams supplied through
     * {@link #setInput(ImageInputStream)} are <em>not</em> closed — their
     * lifecycle remains the caller's responsibility.
     */
    public void reset() {
        closeOwnedInputQuietly();
        this.input = null;
        this.container = null;
        this.selectedTrack = null;
        this.selectedSample = 0;
        this.borrowed = false;
        this.fileMetadata = null;
        this.ownedChannel = null;
        this.metadata = null;
        this.captureColorData = null;
        this.captureColorDataRead = false;
        this.maskedBlack = null;
    }

    /**
     * Equivalent to {@link #reset}; provided so the decoder can be used in a
     * try-with-resources block when the input was opened internally via
     * {@link #setInput(Path)}.
     */
    @Override
    public void close() {
        reset();
    }

    private void closeOwnedInputQuietly() {
        if (ownedChannel != null && !borrowed) {
            try {
                input.close();
            } catch (IOException e) {
                LOG.warn("Failed to close internally-owned ImageInputStream", e);
            } finally {
                ownedChannel = null;
            }
        }
    }

    /**
     * Returns the developed image bounds after applying the selected crop and EXIF orientation.
     *
     * @param options processed RAW options controlling the active-area crop
     * @return zero-based bounds in the final image's coordinate system
     * @throws Cr3Exception if the input has no usable RAW track
     */
    public Rectangle getRawProcessedBounds(Cr3DecodeOptions options) throws Cr3Exception {
        Rectangle area = processedArea(options, rawTrack());
        return orientedBounds(area, orientation());
    }

    /**
     * Decompresses the complete Bayer image and resolves the default color parameters for
     * a caller that performs its own RGB development. Its crop matches the default RAW
     * processed decode. The caller applies EXIF orientation after demosaicing.
     *
     * @param maxWorkers maximum number of decode workers, or zero for automatic selection
     * @return owned Bayer samples and color parameters, usable after the decoder closes
     * @throws Cr3Exception if the file cannot be decoded
     * @throws IOException if an I/O error occurs
     */
    public Cr3PreparedRaw prepareRawDevelopment(int maxWorkers) throws Cr3Exception, IOException {
        var options = Cr3DecodeOptions.rawProcessed().maxWorkers(maxWorkers);
        RawTrack track = rawTrack();
        Rectangle area = processedArea(options, track);
        int orientation = orientation();
        CrxSensorDecoder sensor = prepareSensor(track);
        var imageBytes = ImageBytes.samples((long) area.width * area.height, Integer.BYTES);
        options = memoryOptions(options, track, imageBytes, 0);
        var prepared = prepareRawDevelopment(track, options, area, false, null, null, sensor, null);
        double[][] matrix = prepared.colorMatrix();
        return new Cr3PreparedRaw(prepared.image(), prepared.blackLevel(), area.x, area.y,
                prepared.whiteBalance().clone(), prepared.whiteLevel(),
                new double[][] {matrix[0].clone(), matrix[1].clone(), matrix[2].clone()}, orientation);
    }

    /**
     * Develops a region in final, oriented image coordinates with the same colors as a full decode.
     * A null region selects the complete output. Partial reads retain the Bayer neighbors and
     * optical-black data needed to reproduce the full-frame development.
     *
     * @param options processed RAW options
     * @param outputRegion rectangle within {@link #getRawProcessedBounds(Cr3DecodeOptions)}, or
     *                     {@code null} for the complete image
     * @return the developed image with a zero-based raster
     * @throws IllegalArgumentException for an invalid region or a different output mode
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if reading fails
     */
    public BufferedImage decodeRawProcessedRegion(Cr3DecodeOptions options, Rectangle outputRegion)
            throws Cr3Exception, IOException {
        return decodeRawProcessedRegion(options, outputRegion, null);
    }

    /**
     * Develops RAW into a compatible full-frame packed RGB8 or dense three-bank
     * unsigned-short RGB16 image when supplied. The caller must own the destination
     * exclusively during the read. A failed decode can leave partial data in its
     * backing arrays. Other layouts and partial reads return a separately allocated image.
     *
     * @param options RAW development options
     * @param outputRegion region in final image coordinates, or null for the complete image
     * @param destination optional reusable RGB image
     * @return the developed image
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if reading fails
     */
    public BufferedImage decodeRawProcessedRegion(Cr3DecodeOptions options, Rectangle outputRegion,
                                                  BufferedImage destination) throws Cr3Exception, IOException {
        return decodeRawProcessedRegion(options, outputRegion, destination, 1, 1);
    }

    /**
     * Develops selected pixels on the oriented output grid. Each selected pixel uses
     * the same full-resolution Bayer neighbours and calibration as a complete read.
     *
     * @param options RAW development options
     * @param outputRegion rectangle in oriented coordinates, or null for the whole image
     * @param xStep spacing between selected output columns, at least one
     * @param yStep spacing between selected output rows, at least one
     * @return zero-based developed image whose first sample is from the region's origin
     * @throws IllegalArgumentException if the rectangle or sample spacing is invalid
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if reading fails
     */
    public BufferedImage decodeRawProcessedRegion(Cr3DecodeOptions options, Rectangle outputRegion,
                                                  int xStep, int yStep) throws Cr3Exception, IOException {
        return decodeRawProcessedRegion(options, outputRegion, null, xStep, yStep);
    }

    private BufferedImage decodeRawProcessedRegion(Cr3DecodeOptions options, Rectangle outputRegion,
                                                   BufferedImage destination, int xStep, int yStep)
            throws Cr3Exception, IOException {
        if (xStep < 1 || yStep < 1) {
            throw new IllegalArgumentException("RGB sample spacing must be positive");
        }
        RawTrack track = rawTrack();
        Rectangle fullArea = processedArea(options, track);
        int orientation = orientation();
        Rectangle bounds = orientedBounds(fullArea, orientation);
        if (outputRegion != null && (outputRegion.isEmpty() || !bounds.contains(outputRegion))) {
            throw new IllegalArgumentException("RGB region must be within the developed image");
        }
        var match = resolveLens(options, fullArea);
        boolean full16 = options.bitDepth() == Cr3DecodeOptions.BitDepth.SIXTEEN
                && (outputRegion == null || bounds.equals(outputRegion)) && xStep == 1 && yStep == 1;
        OpticalCorrection lens = match == null ? null : match.correction();
        // Keep the same optical plan for AUTO selection and either rendering path.
        // Charging a whole plane here can force streaming even when the bounded
        // mirror window and the normal decoder both fit.
        var fullGrid = full16 && lens != null && options.applySrgbConversion()
                && bounds.width >= 2 && bounds.height >= 2
                ? lens.select16(bounds.width, bounds.height, bounds, 1, 1, options.lensShadingStrength()) : null;
        var sensor = prepareSensor(track);
        // The output banks are required by both the normal and compact paths.
        // Allocate them before sizing scratch so the heap sample reflects the
        // new frame even when an earlier, unreachable frame awaited collection.
        if (fullGrid != null && destination == null && orientation >= 1 && orientation <= 4
                && options.memoryMode() == Cr3DecodeOptions.MemoryMode.AUTO) {
            destination = BayerDemosaicer.newRgb16(bounds.width, bounds.height, true);
        }
        if (full16 && options.memoryMode() != Cr3DecodeOptions.MemoryMode.FAST
                && (destination == null || BayerDemosaicer.rgb16DestinationBanks(destination, bounds.width,
                        bounds.height, options.applySrgbConversion()) != null)) {
            long sites = (long) fullArea.width * fullArea.height;
            var budget = match == null ? options : opticalMemoryOptions(options,
                    fullGrid != null ? fullGrid.workspaceBytes(options.maxWorkers())
                            : OpticalCorrection.estimatedWorkspaceBytes(bounds.width, bounds.height, 16, options.maxWorkers()),
                    0, fullArea.width);
            var layout = ImageBytes.rgb(true, sites, sites, false, orientation, destination != null);
            // At most two windows with two CFA rows above and one below.
            long windows = 4L * fullArea.width * Math.min(fullArea.height, STREAM_ROWS + 3);
            var planned = memoryOptions(budget, track, new ImageBytes(layout.normal(),
                    layout.retained() + windows, layout.retained()), fullArea.width);
            if (planned.memoryMode() == Cr3DecodeOptions.MemoryMode.LOW_MEMORY) {
                return streamImage(planned, track, sensor, fullArea, lens, fullGrid, destination);
            }
        }
        if (match != null) LOG.info("RGB optical profile {}", match.description());
        BufferedImage rgb;
        if (lens == null) {
            RawLook.Rows tone = destination == null && orientation == 1 && xStep == 1 && yStep == 1
                    && options.bitDepth() == Cr3DecodeOptions.BitDepth.SIXTEEN ? toneRows(options) : null;
            rgb = developRegion(options, outputRegion, destination, xStep, yStep, track, sensor, fullArea, bounds, tone);
            if (tone != null) return rgb;
        } else if (options.bitDepth() == Cr3DecodeOptions.BitDepth.SIXTEEN && options.applySrgbConversion()
                && bounds.width >= 2 && bounds.height >= 2) {
            Rectangle region = outputRegion == null ? bounds : outputRegion;
            boolean select = !bounds.equals(region) || xStep != 1 || yStep != 1;
            var grid = fullGrid != null ? fullGrid
                    : lens.select16(bounds.width, bounds.height, region, xStep, yStep, options.lensShadingStrength());
            var planned = opticalMemoryOptions(options, grid.workspaceBytes(options.maxWorkers()), 0, fullArea.width);
            var source = developRegion(planned, grid.sourceBounds(), select ? null : destination,
                    1, 1, track, sensor, fullArea, bounds, null);
            rgb = grid.render(source, options.maxWorkers());
        } else {
            Rectangle region = outputRegion == null ? bounds : outputRegion;
            boolean select = !bounds.equals(region) || xStep != 1 || yStep != 1;
            int sampleBytes = options.bitDepth() == Cr3DecodeOptions.BitDepth.SIXTEEN ? 2 : 1;
            long opticalBytes = OpticalCorrection.estimatedWorkspaceBytes(bounds.width, bounds.height,
                    sampleBytes * Byte.SIZE, options.maxWorkers());
            long selectionBytes = select ? (long) Math.ceilDiv(region.width, xStep)
                    * Math.ceilDiv(region.height, yStep) * (sampleBytes == 2 ? 6 : 4) : 0;
            // Remapping and extracting the requested raster are successive allocations.
            var planned = opticalMemoryOptions(options, opticalBytes, selectionBytes, fullArea.width);
            rgb = developRegion(planned, null, select ? null : destination, 1, 1, track, sensor, fullArea, bounds, null);
            rgb = lens.applyToOwned(rgb, options.applySrgbConversion(), options.maxWorkers(),
                    options.lensShadingStrength());
            if (select) {
                rgb = selectRgbSamples(rgb, region, xStep, yStep);
            }
        }
        finishLook(options, rgb);
        return rgb;
    }

    /**
     * Render the active area in sensor orientation with browser camera calibration,
     * optical correction and linear RGB16 storage. The camera contrast curve is
     * applied when supported. No EXIF rotation or sRGB transfer is applied.
     * The green plane is scratch space and can be partially overwritten on failure.
     *
     * @param destination optional reusable planar linear RGB16 image
     * @param maxWorkers maximum worker count, zero for automatic selection
     * @return the developed image
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if reading fails
     */
    public BufferedImage decodeCameraLinear16(BufferedImage destination, int maxWorkers)
            throws Cr3Exception, IOException {
        return decodeCamera16(destination, maxWorkers, false);
    }

    /**
     * Render the same sensor-oriented camera image as {@link #decodeCameraLinear16},
     * applying the sRGB transfer to the final unsigned 16-bit codes.
     * This matches the npm camera pipeline, including its rounding before transfer.
     * The destination is scratch space and may be partially overwritten on failure.
     *
     * @param destination optional reusable planar sRGB16 image
     * @param maxWorkers maximum worker count, zero for automatic selection
     * @return the developed sRGB image
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if reading fails
     */
    public BufferedImage decodeCameraSrgb16(BufferedImage destination, int maxWorkers)
            throws Cr3Exception, IOException {
        return decodeCamera16(destination, maxWorkers, true);
    }

    private BufferedImage decodeCamera16(BufferedImage destination, int maxWorkers, boolean srgb)
            throws Cr3Exception, IOException {
        var track = rawTrack();
        var options = Cr3DecodeOptions.cameraRendered().maxWorkers(maxWorkers);
        Rectangle area = processedArea(options, track);
        if (destination == null) destination = BayerDemosaicer.newRgb16(area.width, area.height, srgb);
        var bands = BayerDemosaicer.rgb16DestinationBanks(destination, area.width, area.height, srgb);
        if (bands == null) throw new IllegalArgumentException("Expected matching dense RGB16 destination and transfer");
        // Both views share the same three banks. Only expose the encoded view after finishing.
        var linear = srgb ? BayerDemosaicer.linearWorkspace(destination) : destination;
        var color = getCaptureColorData();
        int black = color == null ? 0
                : (color.redBlack() + color.greenRedBlack() + color.greenBlueBlack() + color.blueBlack() + 2) / 4;
        int white = color != null && color.white() > black ? color.white() : (1 << track.depth) - 1;
        double[] wb = color == null ? null : color.whiteBalanceMultipliers();
        if (wb == null && metadata != null) wb = metadata.whiteBalanceMultipliers();
        if (wb == null) wb = new double[]{1, 1, 1};
        String model = metadata == null ? null : metadata.cameraModel();
        int style = metadata == null ? -1 : metadata.pictureStyle();
        boolean fitted = RawLook.CAMERA.fitted(model, style);
        var pattern = CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1());
        int red = pattern.name().indexOf('R') ^ (area.x & 1) ^ ((area.y & 1) << 1);
        prepareSensor(track).decodeSelectedRows((x, y, row) -> copyBayerRow(null, bands[1], area, x, y, row),
                maxWorkers, CrxSensorDecoder.PlaneRowLimit.ALL_ROWS, true);
        BayerDemosaicer.developCapture16(linear, red, black, white, wb,
                fitted ? RawLook.displayMatrix() : resolveColorMatrix(), maxWorkers);
        var lens = resolveLens(options, area);
        if (lens != null) lens.correction().correctCameraLinear16(linear, maxWorkers);
        boolean toned = CameraToneCurve.supports(model, style);
        if (srgb) CameraToneCurve.finishSrgb16(destination, toned, fitted, maxWorkers);
        else if (toned) CameraToneCurve.applyLinear16(linear, fitted, maxWorkers);
        return destination;
    }

    private RawLook.Rows toneRows(Cr3DecodeOptions options) {
        return options.applyCameraTone() && options.applySrgbConversion()
                ? options.look().rows(metadata == null ? null : metadata.cameraModel(),
                        metadata == null ? -1 : metadata.pictureStyle()) : null;
    }

    private void finishLook(Cr3DecodeOptions options, BufferedImage image) {
        if (options.applyCameraTone() && options.applySrgbConversion()) {
            options.look().apply(image, metadata == null ? null : metadata.cameraModel(),
                    metadata == null ? -1 : metadata.pictureStyle(), options.maxWorkers());
        }
    }

    private double[] gains(Cr3DecodeOptions options) {
        double[] wb = options.applyWhiteBalance() ? resolveWhiteBalance() : null;
        if (options.exposureEv() == 0) return wb;
        double scale = Math.pow(2, options.exposureEv());
        return wb == null ? new double[]{scale, scale, scale}
                : new double[]{scale * wb[0], scale * wb[1], scale * wb[2]};
    }

    private double[][] matrix(Cr3DecodeOptions options) {
        if (!options.applyColorMatrix()) return null;
        if (options.applyCameraTone() && options.applySrgbConversion() && metadata != null
                && options.look().fitted(metadata.cameraModel(), metadata.pictureStyle())) {
            return RawLook.displayMatrix();
        }
        return resolveColorMatrix();
    }

    /** Synchronous rows in display orientation. Throw IOException to stop processing immediately. */
    @FunctionalInterface
    public interface StripConsumer {
        void accept(int firstRow, BufferedImage strip) throws IOException;
    }

    /** Stream upright or horizontally mirrored CRX through a moving Bayer window. Optical black can require a calibration pass.
     * Reverse-row and transposed callback output retains the random-access mosaic. Discard partial strips on failure. */
    public void decodeRgb16Strips(Cr3DecodeOptions settings, int rows, StripConsumer consumer)
            throws Cr3Exception, IOException {
        var options = settings.copy().bitDepth(Cr3DecodeOptions.BitDepth.SIXTEEN);
        if (rows < 1 || rows > 1024) throw new IllegalArgumentException("Expected 1..1024 rows");
        java.util.Objects.requireNonNull(consumer);
        if (orientation() != 1 && orientation() != 2) {
            prepareStrips(options).render(rows, consumer);
            return;
        }
        var track = rawTrack();
        var area = processedArea(options, track);
        streamRgb(options, track, area, resolveLens(options, area), rows, consumer);
    }

    private BlackLevel streamingBlack(Cr3DecodeOptions options, RawTrack track, CrxSensorDecoder sensor)
            throws Cr3Exception, IOException {
        if (!options.applyBlackLevel()) return null;
        if (options.pedestalStrategy() == Cr3DecodeOptions.PedestalStrategy.EXPERIMENTAL_REFERENCE_MATCH) {
            return BlackLevel.global(options.experimentalPedestalLevel());
        }
        int columns = metadata == null ? 0 : metadata.activeAreaLeft();
        if (maskedBlack != null && maskedColumns == columns) return maskedBlack;
        var ob = ObBlackLevelEstimator.forSensor(track.width, track.height, columns);
        if (ob != null) {
            // The normalization uses a frame-wide minimum, including the masked bottom rows.
            sensor.decodeSelectedRows(ob::addPlaneRow, options.maxWorkers(),
                    (x, y, w, h) -> x < columns ? h : 0, false);
        }
        return calibratedBlack(ob, columns);
    }

    private BlackLevel calibratedBlack(ObBlackLevelEstimator ob, int columns) {
        if (ob == null) return resolveBlackLevelResolution(null).blackLevel();
        var result = resolveBlackLevelResolution(ob.blackLevel()).blackLevel();
        maskedColumns = columns;
        maskedBlack = result;
        return result;
    }

    private static final int STREAM_ROWS = 256;

    /** The full result already owns all RGB samples. Use the fast in-place lens kernel
     * on that raster instead of developing overlapping optical support for each strip. */
    private BufferedImage streamImage(Cr3DecodeOptions options, RawTrack track, CrxSensorDecoder sensor,
                                      Rectangle area,
                                      OpticalCorrection lens, OpticalCorrection.Selection fullGrid,
                                      BufferedImage destination) throws IOException, Cr3Exception {
        int orientation = orientation();
        Rectangle bounds = orientedBounds(area, orientation);
        boolean srgb = options.applySrgbConversion();
        var black = streamingBlack(options, track, sensor);
        int white = Math.max(1, ((1 << track.depth)-1) - (black == null ? 0 : effectiveMinBlackLevel(black)));
        var balance = gains(options);
        var transform = matrix(options);
        var pattern = CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1());
        var result = destination == null ? BayerDemosaicer.newRgb16(bounds.width, bounds.height, srgb) : destination;
        int workers = Cr3Workers.count(options.maxWorkers(), Integer.MAX_VALUE);
        int rows = STREAM_ROWS;
        int count = Math.ceilDiv(area.height, rows);
        boolean overlap = workers > 1 && count > 1;
        int[] starts = new int[count], ends = new int[count];
        for (int i = 0; i < count; i++) {
            // Even origins preserve CFA phase. Keep both interpolation neighbours.
            starts[i] = Math.max(0, i * rows - 2);
            ends[i] = Math.min(area.height, (i + 1) * rows + 1);
        }
        var window = new CrxRowWindow(sensor, track.width, area);
        window.process(starts, ends, overlap, (i, samples) -> {
            int y = i * rows;
            Rectangle region = new Rectangle(0, y - starts[i], area.width, Math.min(rows, area.height - y));
            BayerDemosaicer.develop16Band(samples, area.width, ends[i] - starts[i], pattern,
                    black, area.x, area.y + starts[i], balance, white, transform, region, orientation,
                    srgb, overlap ? workers - 1 : workers, result, y);
            return result;
        }, (i, image) -> { });
        if (fullGrid != null) {
            fullGrid.render(result, workers);
        } else if (lens != null) {
            lens.applyToOwned(result, srgb, workers, options.lensShadingStrength());
        }
        finishLook(options, result);
        return result;
    }

    private void streamRgb(Cr3DecodeOptions options, RawTrack track, Rectangle area, LensSource.Match lens,
                           int rows, StripConsumer consumer) throws Cr3Exception, IOException {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("RGB import stopped");
        var sensor = prepareSensor(track);
        var black = streamingBlack(options, track, sensor);
        int white = Math.max(1, ((1 << track.depth)-1) - (black == null ? 0 : effectiveMinBlackLevel(black)));
        var balance = gains(options);
        var transform = matrix(options);
        var pattern = CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1());
        var calibration = lens == null || area.width < 2 || area.height < 2 ? null
                : lens.correction().select16(area.width, area.height, new Rectangle(area.width, area.height),
                        1, 1, options.lensShadingStrength());
        int count = Math.ceilDiv(area.height, rows);
        var grids = new OpticalCorrection.Selection[count];
        var sources = new Rectangle[count];
        int[] first = new int[count];
        // Non-monotone lens mappings can revisit earlier source rows. Retain the earliest
        // future tap, one interpolation neighbour and an even origin for crop-local CFA.
        int earliest = area.height;
        for (int i = count-1; i >= 0; i--) {
            int y = i*rows, height = Math.min(rows, area.height-y);
            grids[i] = calibration == null ? null : calibration.streamingStrip(y, height);
            sources[i] = grids[i] == null ? new Rectangle(0,y,area.width,height) : grids[i].sourceBounds();
            if (orientation() == 2) sources[i].x = area.width - sources[i].x - sources[i].width;
            earliest = Math.min(earliest, Math.max(0, sources[i].y-1) & ~1);
            first[i] = earliest;
        }
        int[] ends = new int[count];
        for (int i = 0; i < count; i++) {
            var region = sources[i];
            ends[i] = Math.max(i == 0 ? 0 : ends[i-1], Math.min(area.height, region.y+region.height+1));
            region.translate(0, -first[i]);
        }
        int workers = Cr3Workers.count(options.maxWorkers(), Integer.MAX_VALUE);
        boolean overlap = workers > 1 && count > 1 && rows <= 256
                && options.memoryMode() != Cr3DecodeOptions.MemoryMode.LOW_MEMORY;
        var render = overlap ? options.copy().maxWorkers(workers-1) : options;
        int orientation = orientation();
        var window = new CrxRowWindow(sensor, track.width, area);
        window.process(first, ends, overlap, (i, samples) -> {
            var image = BayerDemosaicer.develop16(samples, area.width, ends[i]-first[i], pattern,
                    black, area.x, area.y+first[i], balance, white, transform, sources[i], orientation,
                    render.applySrgbConversion(), render.maxWorkers());
            if (grids[i] != null) image = grids[i].render(image, render.maxWorkers());
            finishLook(render, image);
            return image;
        }, (i, strip) -> consumer.accept(i*rows, strip));
    }

    @FunctionalInterface
    private interface PreparedStrips {
        void render(int rows, StripConsumer consumer) throws IOException;
    }

    // Snapshot everything needed by the renderer before releasing the file.
    private PreparedStrips prepareStrips(Cr3DecodeOptions options) throws IOException, Cr3Exception {
        var track = rawTrack();
        Rectangle area = processedArea(options, track);
        int orientation = orientation();
        Rectangle bounds = orientedBounds(area, orientation);
        var lens = resolveLens(options, area);
        var raw = prepareRawDevelopment(track, options, area, false, null, null, prepareSensor(track), null);
        var pattern = CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1());
        var calibration = lens == null || bounds.width < 2 || bounds.height < 2 ? null
                : lens.correction().select16(bounds.width, bounds.height, new Rectangle(bounds.width, bounds.height),
                        1, 1, options.lensShadingStrength());
        String model = metadata == null ? null : metadata.cameraModel();
        int style = metadata == null ? -1 : metadata.pictureStyle();
        return (rows, consumer) -> {
            for (int y = 0; y < bounds.height; y += rows) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("RGB import stopped");
                var window = new Rectangle(0, y, bounds.width, Math.min(rows, bounds.height - y));
                var grid = calibration == null ? null : calibration.streamingStrip(y, window.height);
                var source = grid == null ? window : grid.sourceBounds();
                var region = ExifOrientationTransformer.sourceRegion(source, area.width, area.height, orientation);
                var image = BayerDemosaicer.develop16(raw.compactSamples(), area.width, area.height, pattern,
                        raw.blackLevel(), area.x, area.y, raw.whiteBalance(), raw.whiteLevel(), raw.colorMatrix(),
                        region, orientation, options.applySrgbConversion(), options.maxWorkers());
                if (grid != null) image = grid.render(image, options.maxWorkers());
                if (options.applyCameraTone() && options.applySrgbConversion()) {
                    options.look().apply(image, model, style, options.maxWorkers());
                }
                consumer.accept(y, image);
            }
        };
    }

    /** Consume strips in input order. The frame index starts at zero. */
    @FunctionalInterface
    public interface SequenceConsumer {
        void accept(int index, int firstRow, BufferedImage strip) throws IOException;
    }

    /**
     * Overlap CRX decoding of the next capture with development of this one.
     * Allows two compact mosaics. The consumer runs on the calling thread.
     * Worker limits apply per stage. Use decodeRgb16Strips for a single mosaic.
     */
    public static void decodeRgb16Sequence(Iterable<Path> files, Cr3DecodeOptions settings, int rows,
                                           SequenceConsumer consumer) throws IOException, Cr3Exception {
        if (rows < 1 || rows > 1024) throw new IllegalArgumentException("Expected 1..1024 rows");
        java.util.Objects.requireNonNull(consumer);
        var options = settings.copy().bitDepth(Cr3DecodeOptions.BitDepth.SIXTEEN);
        var paths = files.iterator();
        if (!paths.hasNext()) return;
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var next = submitFrame(executor, paths.next(), options);
            try {
                for (int index = 0; ; index++) {
                    var current = next.get();
                    next = paths.hasNext() ? submitFrame(executor, paths.next(), options) : null;
                    int frame = index;
                    current.render(rows, (first, image) -> consumer.accept(frame, first, image));
                    if (next == null) return;
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException("CR3 sequence interrupted");
            } catch (java.util.concurrent.ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof IOException io) throw io;
                if (cause instanceof Cr3Exception cr3) throw cr3;
                if (cause instanceof RuntimeException runtime) throw runtime;
                if (cause instanceof Error error) throw error;
                throw new IOException(cause);
            } finally {
                if (next != null) next.cancel(true);
            }
        }
    }

    private static java.util.concurrent.Future<PreparedStrips> submitFrame(
            java.util.concurrent.ExecutorService executor, Path path, Cr3DecodeOptions options) {
        return executor.submit(() -> {
            try (var decoder = new Cr3Decoder()) {
                decoder.setInput(path);
                return decoder.prepareStrips(options.copy());
            }
        });
    }

    /** Fast RGB16 preview from one Bayer cell per step. Uses the capture's mean pedestal. */
    public BufferedImage decodeCellPreview(Cr3DecodeOptions settings, int maxEdge) throws Cr3Exception, IOException {
        var options = settings.copy();
        var track = rawTrack();
        var area = processedArea(options, track);
        var cells = BayerCells.read(prepareSensor(track), area.x, area.y, area.width, area.height,
                maxEdge, options.maxWorkers());
        var pattern = CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1());
        int red = pattern.name().indexOf('R') ^ (area.x & 1) ^ ((area.y & 1) << 1);
        var color = getCaptureColorData();
        int black = !options.applyBlackLevel() || color == null ? 0
                : (color.redBlack() + color.greenRedBlack() + color.greenBlueBlack() + color.blueBlack() + 2) / 4;
        int white = color != null && color.white() > black ? color.white() : (1 << track.depth) - 1;
        BufferedImage image = CellPreview.develop(cells, red, black, white, gains(options), matrix(options),
                options.applySrgbConversion(), options.maxWorkers());
        var lens = resolveLens(options, area);
        if (lens != null) lens.correction().applyToOwned(image, options.applySrgbConversion(), options.maxWorkers(),
                options.lensShadingStrength());
        finishLook(options, image);
        return ExifOrientationTransformer.applyToOwnedImage(image, orientation());
    }

    /** Projects the full oriented optical field onto the caller's sampling grid without retaining it. */
    private static BufferedImage selectRgbSamples(BufferedImage full, Rectangle region, int xStep, int yStep) {
        int width = Math.ceilDiv(region.width, xStep);
        int height = Math.ceilDiv(region.height, yStep);
        var source = full.getRaster();
        var out = source.createCompatibleWritableRaster(width, height);
        if (xStep == 1) {
            Object row = null;
            for (int i = 0; i < height; i++) {
                row = source.getDataElements(region.x, region.y + i * yStep, width, 1, row);
                out.setDataElements(0, i, width, 1, row);
            }
        } else {
            int[] row = new int[region.width];
            for (int i = 0; i < height; i++) {
                for (int band = 0; band < source.getNumBands(); band++) {
                    source.getSamples(region.x, region.y + i * yStep, region.width, 1, band, row);
                    for (int j = 1; j < width; j++) {
                        row[j] = row[j * xStep];
                    }
                    out.setSamples(0, i, width, 1, band, row);
                }
            }
        }
        return new BufferedImage(full.getColorModel(), out, false, null);
    }

    private BufferedImage developRegion(Cr3DecodeOptions options, Rectangle outputRegion, BufferedImage destination,
            int xStep, int yStep, RawTrack track, CrxSensorDecoder sensor, Rectangle fullArea, Rectangle bounds,
            RawLook.Rows tone)
            throws Cr3Exception, IOException {
        int orientation = orientation();
        boolean sampled = xStep != 1 || yStep != 1;
        if (sampled) {
            Rectangle grid = outputRegion == null ? bounds : outputRegion;
            // Both ends must land on sample sites before reflecting the grid in sensor coordinates.
            outputRegion = new Rectangle(grid.x, grid.y,
                    1 + (grid.width - 1) / xStep * xStep, 1 + (grid.height - 1) / yStep * yStep);
        }
        boolean transpose = orientation >= 5 && orientation <= 8;
        int columnStep = transpose ? yStep : xStep;
        int rowStep = transpose ? xStep : yStep;
        boolean partial = outputRegion != null && !bounds.equals(outputRegion);
        Rectangle region = partial
                ? ExifOrientationTransformer.sourceRegion(outputRegion, fullArea.width, fullArea.height, orientation)
                : new Rectangle(fullArea.width, fullArea.height);
        Rectangle area = partial ? withDemosaicNeighbors(region, fullArea) : fullArea;
        boolean sixteenBit = options.bitDepth() == Cr3DecodeOptions.BitDepth.SIXTEEN;
        int[] suppliedSamples = sixteenBit || partial || transpose
                ? null : reusableRgbSamples(destination, area);
        short[][] destinationBanks = destination != null && sixteenBit && !partial && !sampled
                ? BayerDemosaicer.rgb16DestinationBanks(destination, bounds.width, bounds.height,
                        options.applySrgbConversion())
                : null;
        if (sixteenBit && sampled && (canPackAxis(region.width, columnStep) || canPackAxis(region.height, rowStep))) {
            return decodePackedSampledRgb16(track, options, fullArea, region, area, partial, sensor,
                    columnStep, rowStep, orientation);
        }
        long areaSites = (long) area.width * area.height;
        long outputSites = (long) Math.ceilDiv(region.width, columnStep) * Math.ceilDiv(region.height, rowStep);
        var imageBytes = sampled ? ImageBytes.sampledRgb(sixteenBit, areaSites, outputSites, transpose)
                : ImageBytes.rgb(sixteenBit, areaSites, outputSites, partial, orientation,
                        suppliedSamples != null || destinationBanks != null);
        options = memoryOptions(options, track, imageBytes, area.width);
        boolean compact = options.memoryMode() == Cr3DecodeOptions.MemoryMode.LOW_MEMORY;
        // EXIF 2–4 preserve the row axis. Deposit each native row in its final
        // green row, leaving CFA phase and pedestal lookup in sensor coordinates.
        boolean reflect = sixteenBit && !partial && !sampled && orientation >= 2 && orientation <= 4;
        if (reflect && destinationBanks == null) {
            destination = BayerDemosaicer.newRgb16(bounds.width, bounds.height, options.applySrgbConversion());
            destinationBanks = BayerDemosaicer.rgb16DestinationBanks(destination, bounds.width, bounds.height,
                    options.applySrgbConversion());
        }
        short[] suppliedMosaic = destinationBanks != null && (orientation == 1 || reflect) ? destinationBanks[1] : null;
        var prepared = prepareRawDevelopment(track, options, area, partial, suppliedSamples, suppliedMosaic, sensor, null);

        Rectangle localRegion = new Rectangle(fullArea.x + region.x - area.x, fullArea.y + region.y - area.y,
                region.width, region.height);
        if (sixteenBit) {
            var pattern = CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1());
            if (reflect) {
                return BayerDemosaicer.develop16Workspace(destination, pattern, prepared.blackLevel(), area.x, area.y,
                        prepared.whiteBalance(), prepared.whiteLevel(), prepared.colorMatrix(), orientation,
                        options.applySrgbConversion(), options.maxWorkers());
            }
            if (destinationBanks != null) {
                return BayerDemosaicer.develop16Into(prepared.compactSamples(), area.width, area.height,
                        pattern, prepared.blackLevel(), area.x, area.y, prepared.whiteBalance(), prepared.whiteLevel(),
                        prepared.colorMatrix(), localRegion, orientation, options.applySrgbConversion(),
                        options.maxWorkers(), destination);
            }
            if (sampled) {
                BufferedImage rgb = BayerDemosaicer.develop16Sampled(prepared.compactSamples(), area.width,
                        area.height, pattern, prepared.blackLevel(), area.x, area.y, prepared.whiteBalance(),
                        prepared.whiteLevel(), prepared.colorMatrix(), localRegion, columnStep, rowStep,
                        options.applySrgbConversion(), options.maxWorkers());
                return ExifOrientationTransformer.applyToOwnedImageCompact(rgb, orientation);
            }
            if (tone != null) {
                return BayerDemosaicer.develop16Toned(prepared.compactSamples(), area.width, area.height,
                        pattern, prepared.blackLevel(), area.x, area.y, prepared.whiteBalance(), prepared.whiteLevel(),
                        prepared.colorMatrix(), localRegion, options.maxWorkers(), tone);
            }
            BufferedImage rgb = BayerDemosaicer.develop16Owned(prepared.compactSamples(), area.width, area.height,
                    pattern, prepared.blackLevel(), area.x, area.y,
                    prepared.whiteBalance(), prepared.whiteLevel(), prepared.colorMatrix(), localRegion,
                    compact && !partial ? 1 : orientation, options.applySrgbConversion(), options.maxWorkers());
            return compact && !partial ? ExifOrientationTransformer.applyToOwnedImageCompact(rgb, orientation) : rgb;
        }

        // White balance and interpolation retain their crop-local Bayer phase.
        if (prepared.whiteBalance() != null) {
            WhiteBalanceProcessor.process(prepared.image(), prepared.whiteBalance(), prepared.blackLevel(),
                    area.x, area.y, options.maxWorkers());
        } else if (prepared.blackLevel() != null) {
            BlackLevelProcessor.process(prepared.image(), prepared.blackLevel(), area.x, area.y);
        }
        BufferedImage rgb = sampled
                ? BayerDemosaicer.demosaicSampled(prepared.image(), prepared.whiteLevel(),
                        localRegion, columnStep, rowStep, options.maxWorkers())
                : BayerDemosaicer.demosaicInPlace(prepared.image(), prepared.whiteLevel(), options.maxWorkers());
        if (prepared.colorMatrix() != null) {
            ColorMatrixProcessor.process(rgb, prepared.colorMatrix(), options.maxWorkers());
        }
        if (options.applySrgbConversion()) {
            SrgbConverter.process(rgb, options.maxWorkers());
        }
        if (sampled) {
            return ExifOrientationTransformer.applyToOwnedImageCompact(rgb, orientation);
        }
        if (partial) {
            rgb = rgb.getSubimage(localRegion.x, localRegion.y, localRegion.width, localRegion.height);
        }
        BufferedImage oriented = compact && !partial
                ? ExifOrientationTransformer.applyToOwnedImageCompact(rgb, orientation)
                : ExifOrientationTransformer.applyToOwnedImage(rgb, orientation);
        return suppliedSamples == null ? oriented : destination;
    }

    private static boolean canPackAxis(int length, int spacing) {
        // There must be two selected sites and room for at least one removable Bayer pair.
        return spacing >= 5 && length > spacing;
    }

    /** Develops the coarse RGB16 grid with the same interpolation neighbors and native calibration. */
    private BufferedImage decodePackedSampledRgb16(RawTrack track, Cr3DecodeOptions options, Rectangle fullArea,
            Rectangle region, Rectangle area, boolean partial, CrxSensorDecoder sensor,
            int columnStep, int rowStep, int orientation) throws Cr3Exception, IOException {
        var local = new Rectangle(fullArea.x + region.x - area.x, fullArea.y + region.y - area.y,
                region.width, region.height);
        var cols = new SampleAxis(area.width, local.x, local.width, columnStep);
        var rows = new SampleAxis(area.height, local.y, local.height, rowStep);
        var grid = new SampleGrid(cols, rows);
        long storedSites = (long) cols.size * rows.size;
        if (rows.gap != 0 && options.applyBlackLevel()) {
            // Four int pedestals per retained row pair, expressed in unsigned-short sample units.
            storedSites += 8L * Math.ceilDiv(rows.size, 2);
        }
        long outputSites = (long) Math.ceilDiv(region.width, columnStep) * Math.ceilDiv(region.height, rowStep);
        boolean transpose = orientation >= 5 && orientation <= 8;
        var imageBytes = ImageBytes.sampledRgb(true, storedSites, outputSites, transpose);
        options = memoryOptions(options, track, imageBytes, cols.size);
        var prepared = prepareRawDevelopment(track, options, area, partial, null, null, sensor, grid);
        var pattern = CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1());
        BlackLevel black = prepared.blackLevel();
        int sensorY = area.y;
        if (rows.gap != 0 && black != null && black.isPerRow()) {
            // White normalization was resolved against every optical-black row before projection.
            black = black.forSensorRows(rows.size, y -> area.y + rows.original(y), pattern);
            sensorY = 0;
        }
        local.setSize(cols.span, rows.span);
        var rgb = BayerDemosaicer.develop16Sampled(prepared.compactSamples(), cols.size, rows.size,
                pattern, black, area.x, sensorY, prepared.whiteBalance(), prepared.whiteLevel(),
                prepared.colorMatrix(), local, cols.step, rows.step, options.applySrgbConversion(), options.maxWorkers());
        return ExifOrientationTransformer.applyToOwnedImageCompact(rgb, orientation);
    }

    private static int[] reusableRgbSamples(BufferedImage image, Rectangle area) {
        if (image == null || image.getType() != BufferedImage.TYPE_INT_RGB
                || image.getWidth() != area.width || image.getHeight() != area.height) {
            return null;
        }
        WritableRaster raster = image.getRaster();
        if (raster.getSampleModelTranslateX() != 0 || raster.getSampleModelTranslateY() != 0
                || !(raster.getSampleModel() instanceof SinglePixelPackedSampleModel layout)
                || layout.getScanlineStride() != area.width
                || !(raster.getDataBuffer() instanceof DataBufferInt data)
                || data.getNumBanks() != 1 || data.getOffset() != 0
                || data.getSize() != (long) area.width * area.height) {
            return null;
        }
        int[] samples = data.getData();
        return samples.length == (long) area.width * area.height ? samples : null;
    }

    /** RGB8 keeps an int image; RGB16 keeps compact native codes. The calibration is shared. */
    private record PreparedDevelopment(Cr3RawImage image, short[] compactSamples, BlackLevel blackLevel,
                                       double[] whiteBalance, int whiteLevel, double[][] colorMatrix) {}

    private PreparedDevelopment prepareRawDevelopment(RawTrack track, Cr3DecodeOptions options, Rectangle area,
                                                      boolean partial, int[] suppliedSamples, short[] suppliedMosaic,
                                                      CrxSensorDecoder sensor, SampleGrid grid)
            throws Cr3Exception, IOException {
        int sampleCount = grid == null ? Math.multiplyExact(area.width, area.height)
                : Math.multiplyExact(grid.columns.size, grid.rows.size);
        boolean compact = options.bitDepth() == Cr3DecodeOptions.BitDepth.SIXTEEN;
        short[] compactSamples = compact && suppliedMosaic == null ? new short[sampleCount] : suppliedMosaic;
        int[] samples = compact ? null : suppliedSamples == null ? new int[sampleCount] : suppliedSamples;
        var rawImage = compact ? null : new Cr3RawImage(area.width, area.height, samples, track.depth,
                CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1()));

        // Collect the left optical-black border for every sensor row, including rows outside the crop.
        // Even masked rows can set the minimum black level used for demosaic normalization.
        boolean experiment = options.pedestalStrategy() == Cr3DecodeOptions.PedestalStrategy.EXPERIMENTAL_REFERENCE_MATCH;
        int blackColumns = metadata == null ? 0 : metadata.activeAreaLeft();
        var ob = options.applyBlackLevel() && !experiment
                ? ObBlackLevelEstimator.forSensor(track.width, track.height, blackColumns) : null;
        CrxSensorDecoder.RowConsumer write;
        if (grid == null) {
            boolean bottomUp = suppliedMosaic != null && (orientation() == 3 || orientation() == 4);
            write = (x, y, row) -> {
                if (ob != null) {
                    ob.addPlaneRow(x, y, row);
                }
                int outputY = bottomUp ? area.y + area.height - 1 - (y - area.y) : y;
                copyBayerRow(samples, compactSamples, area, x, outputY, row);
            };
        } else {
            write = grid.consumer(compactSamples, area, ob);
        }
        // With the masked columns in the first tile, no two tiles add to the same black-level sums.
        boolean independentTiles = ob == null || blackColumns <= track.source.cmp1().tileWidth();
        CrxSensorDecoder.PlaneRowLimit limit = partial
                ? (x, y, columns, rows) -> ob != null && x < blackColumns
                        ? rows : rowsToRead(area, 1, 1, x, y, columns, rows)
                : CrxSensorDecoder.PlaneRowLimit.ALL_ROWS;
        sensor.decodeSelectedRows(write, options.maxWorkers(), limit, independentTiles);

        int minBlackLevelSubtracted = 0;
        BlackLevel black = null;
        if (options.applyBlackLevel()) {
            black = experiment ? BlackLevel.global(options.experimentalPedestalLevel())
                    : calibratedBlack(ob, blackColumns);
            minBlackLevelSubtracted = effectiveMinBlackLevel(black);
        }

        int whiteLevel = Math.max(1, ((1 << track.depth) - 1) - minBlackLevelSubtracted);
        double[] whiteBalance = gains(options);
        double[][] colorMatrix = matrix(options);
        return new PreparedDevelopment(rawImage, compactSamples, black, whiteBalance, whiteLevel, colorMatrix);
    }

    private static Cr3DecodeOptions memoryOptions(Cr3DecodeOptions options, RawTrack track,
                                                  ImageBytes imageBytes, int processingWidth) {
        var cmp = track.source.cmp1();
        var estimate = Cr3MemoryPolicy.Estimate.forTrack(imageBytes, track.width, track.height,
                cmp.tileWidth(), CrxLossyDecoder.isLossy(cmp), processingWidth,
                sharedProcessingBytes(options, processingWidth));
        return Cr3MemoryPolicy.apply(options, estimate);
    }

    private static long sharedProcessingBytes(Cr3DecodeOptions options, int processingWidth) {
        // Tone tables remain shared across imports and later image copies.
        // Conservatively reserve first use alongside development and the largest
        // later workspace, even if sequential optical scratch can be reclaimed first.
        long toneBytes = processingWidth > 0 && options.applySrgbConversion() && options.applyCameraTone()
                ? CameraToneCurve.estimateTableBytes() : 0;
        return sharedEncoderBytes(options, processingWidth) + toneBytes;
    }

    private static long sharedEncoderBytes(Cr3DecodeOptions options, int processingWidth) {
        // RGB16 development and RGB8 tone or optical processing can first initialize
        // this encoder. Reserve conservatively even if no matching profile is found.
        // Bayer-only, linear and neutral RGB8 reads need no shared encoder storage.
        return processingWidth > 0 && options.applySrgbConversion()
                && (options.bitDepth() == Cr3DecodeOptions.BitDepth.SIXTEEN || options.applyCameraTone()
                    || (options.applyLensCorrection() && options.cropToActiveArea()))
                ? BayerDemosaicer.estimateSrgb16TableBytes() : 0;
    }

    static Cr3DecodeOptions opticalMemoryOptions(Cr3DecodeOptions options, long opticalBytes,
                                                 long selectionBytes, int processingWidth) {
        // The optical estimate already includes the encoder. Deduplicate only
        // that component; the caller's copy and selection are separate storage.
        long opticalOnly = Math.max(0, opticalBytes - sharedEncoderBytes(options, processingWidth));
        long workspace = Math.max(opticalOnly, selectionBytes);
        return options.copy().postDecodeMemoryBytes(Math.max(options.postDecodeMemoryBytes(), workspace));
    }

    /** Returns the same profile the RGB renderer will use, or null if uncorrected. */
    public LensSource.Match resolveLens(Cr3DecodeOptions options) throws Cr3Exception {
        return resolveLens(options, processedArea(options, rawTrack()));
    }

    private LensSource.Match resolveLens(Cr3DecodeOptions options, Rectangle area) {
        if (!options.applyLensCorrection() || !options.cropToActiveArea() || metadata == null) return null;
        return options.lensSource().resolve(new LensSource.Capture(metadata.cameraModel(), metadata.lensModel(),
                metadata.focalLengthMm(), metadata.fNumber(), metadata.focusDistanceMetres(),
                area.width, area.height)).orElse(null);
    }

    private Rectangle processedArea(Cr3DecodeOptions options, RawTrack track) {
        if (options.outputMode() != Cr3DecodeOptions.OutputMode.RAW_PROCESSED) {
            throw new IllegalArgumentException("A processed RAW output mode is required");
        }
        return options.cropToActiveArea()
                ? activeArea(track.width, track.height) : new Rectangle(track.width, track.height);
    }

    private int orientation() {
        return metadata == null ? 1 : metadata.orientation();
    }

    private static Rectangle orientedBounds(Rectangle area, int orientation) {
        int[] dimensions = ExifOrientationTransformer.outputDimensions(area.width, area.height, orientation);
        return new Rectangle(dimensions[0], dimensions[1]);
    }

    private static Rectangle withDemosaicNeighbors(Rectangle region, Rectangle fullArea) {
        // An even origin preserves the Bayer phase of the whole developed crop.
        int left = Math.max(0, region.x - 1) & ~1;
        int top = Math.max(0, region.y - 1) & ~1;
        int right = region.x + region.width;
        int bottom = region.y + region.height;
        if (right < fullArea.width) {
            right++;
        }
        if (bottom < fullArea.height) {
            bottom++;
        }
        return new Rectangle(fullArea.x + left, fullArea.y + top, right - left, bottom - top);
    }

    /**
     * Returns the minimum black level subtracted across all channels.
     * Used to compute the effective white level for demosaic normalisation.
     */
    private static int effectiveMinBlackLevel(BlackLevel blackLevel) {
        return switch (blackLevel.mode()) {
            case GLOBAL -> blackLevel.globalLevel();
            case PER_CHANNEL -> {
                int[] levels = blackLevel.perChannelLevels();
                int min = levels[0];
                for (int l : levels) {
                    if (l < min) min = l;
                }
                yield min;
            }
            // For per-row, use the minimum across all per-row entries so the
            // effective white level reflects the actual OB-estimated levels rather
            // than the 14-bit default.
            case PER_ROW -> blackLevel.minPerRowLevel();
        };
    }

    /**
     * Returns zero-based output bounds for RAW_LINEAR or RAW_SENSOR without reading the CRX payload.
     *
     * @param options Bayer output options, including the active-area crop for RAW_LINEAR
     * @return the bounds in which to specify a Bayer read region
     * @throws IllegalArgumentException if the options select a different output mode
     * @throws Cr3Exception if the input has no usable RAW track
     */
    public Rectangle getRawBounds(Cr3DecodeOptions options) throws Cr3Exception {
        RawTrack track = rawTrack();
        Rectangle area = rawArea(options, track);
        return new Rectangle(area.width, area.height);
    }

    /**
     * Decodes a window in the selected Bayer mode's zero-based output coordinates. The top-left
     * source site is always included. The next sites are separated by the supplied positive steps.
     * Passing a null region selects the full output. Partial reads decode the required tile-plane
     * prefixes and allocate raster storage for the requested sites. The output
     * keeps sensor orientation and the selected mode's sample units.
     *
     * @param options native or scaled Bayer output options
     * @param region rectangle within {@link #getRawBounds(Cr3DecodeOptions)}, or {@code null} for the full bounds
     * @param xStep horizontal distance in source sites between retained samples
     * @param yStep vertical distance in source sites between retained samples
     * @return a zero-based, single-band unsigned-short Bayer image
     * @throws IllegalArgumentException for a different output mode, invalid window or subsampling step
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if reading fails
     */
    public BufferedImage decodeRawRegion(Cr3DecodeOptions options, Rectangle region, int xStep, int yStep)
            throws Cr3Exception, IOException {
        RawTrack track = rawTrack();
        BayerWindow window = bayerWindow(options, track, region, xStep, yStep);
        CrxSensorDecoder decoder = prepareSensor(track);
        var imageBytes = ImageBytes.samples((long) window.width * window.height, Short.BYTES);
        options = memoryOptions(options, track, imageBytes, 0);
        var output = new BufferedImage(window.width, window.height, BufferedImage.TYPE_USHORT_GRAY);
        short[] pixels = ((DataBufferUShort) output.getRaster().getDataBuffer()).getData();
        decodeBayerWindow(options, track, decoder, window, xStep, yStep, pixels, 0, window.width);
        return output;
    }

    /**
     * Decodes Bayer sites into a caller-owned, one-band unsigned-short raster with unit pixel
     * stride, a single storage bank and nonoverlapping rows.
     * If decoding fails, the raster may contain the sites written before the failure.
     *
     * @param options native or scaled Bayer output options
     * @param region rectangle within {@link #getRawBounds(Cr3DecodeOptions)}, or {@code null} for the full bounds
     * @param xStep horizontal distance in source sites between retained samples
     * @param yStep vertical distance in source sites between retained samples
     * @param target destination raster that contains the complete subsampled output rectangle
     * @param destX destination column of the first sample in the raster's coordinate system
     * @param destY destination row of the first sample in the raster's coordinate system
     * @throws IllegalArgumentException for an incompatible destination, invalid window or subsampling step,
     *                                  or a different output mode
     * @throws Cr3Exception if RAW decoding fails
     * @throws IOException if reading fails
     */
    public void decodeRawRegionInto(Cr3DecodeOptions options, Rectangle region, int xStep, int yStep,
                                    WritableRaster target, int destX, int destY)
            throws Cr3Exception, IOException {
        RawTrack track = rawTrack();
        BayerWindow window = bayerWindow(options, track, region, xStep, yStep);
        if (!(target.getDataBuffer() instanceof DataBufferUShort data) || data.getNumBanks() != 1
                || !(target.getSampleModel() instanceof ComponentSampleModel layout)
                || layout.getNumBands() != 1 || layout.getPixelStride() != 1 || layout.getBankIndices()[0] != 0
                || layout.getScanlineStride() < layout.getWidth()
                || !target.getBounds().contains(destX, destY, window.width, window.height)) {
            throw new IllegalArgumentException("A compatible unsigned-short Bayer destination is required");
        }
        int offset = data.getOffset() + layout.getOffset(destX - target.getSampleModelTranslateX(),
                destY - target.getSampleModelTranslateY());
        CrxSensorDecoder decoder = prepareSensor(track);
        options = memoryOptions(options, track, ImageBytes.samples(0, Short.BYTES), 0);
        decodeBayerWindow(options, track, decoder, window, xStep, yStep, data.getData(),
                offset, layout.getScanlineStride());
    }

    private record BayerWindow(Rectangle area, int width, int height, boolean full) {}

    private BayerWindow bayerWindow(Cr3DecodeOptions options, RawTrack track, Rectangle region, int xStep, int yStep) {
        Rectangle area = rawArea(options, track);
        if (xStep <= 0 || yStep <= 0) {
            throw new IllegalArgumentException("RAW subsampling steps must be positive");
        }
        Rectangle bounds = new Rectangle(area.width, area.height);
        if (region != null) {
            if (region.isEmpty() || !bounds.contains(region)) {
                throw new IllegalArgumentException("RAW region must be within the selected image");
            }
            area.setBounds(area.x + region.x, area.y + region.y, region.width, region.height);
        }
        return new BayerWindow(area, Math.ceilDiv(area.width, xStep), Math.ceilDiv(area.height, yStep),
                (region == null || bounds.equals(region)) && xStep == 1 && yStep == 1);
    }

    private static void decodeBayerWindow(Cr3DecodeOptions options, RawTrack track, CrxSensorDecoder decoder,
                                          BayerWindow window, int xStep, int yStep, short[] pixels,
                                          int offset, int stride) throws Cr3Exception, IOException {
        boolean nativeCodes = options.outputMode() == Cr3DecodeOptions.OutputMode.RAW_SENSOR;
        short[] levels = nativeCodes ? null : linearLevels(track.depth, options.applyBlackLevel());
        CrxSensorDecoder.PlaneRowLimit limit = window.full ? CrxSensorDecoder.PlaneRowLimit.ALL_ROWS
                : (x, y, columns, rows) -> rowsToRead(window.area, xStep, yStep, x, y, columns, rows);
        decoder.decodeSelectedRows((x, y, row) ->
                        writeSamples(pixels, levels, window.area, window.width, offset, stride, xStep, yStep, x, y, row),
                options.maxWorkers(), limit, true);
    }

    private static void writeSamples(short[] pixels, short[] levels, Rectangle area, int outputWidth,
                                     int offset, int stride, int xStep, int yStep, int x, int y, int[] row) {
        int relativeY = y - area.y;
        if (relativeY < 0 || relativeY >= area.height || relativeY % yStep != 0) {
            return;
        }
        // A plane row visits alternate columns. The first sampled column must belong to this tile and phase.
        int first = Math.max(0, Math.ceilDiv(x - area.x, xStep));
        int end = Math.min(outputWidth, Math.ceilDiv(x + 2 * row.length - area.x, xStep));
        if (first >= end) {
            return;
        }
        long firstSite = (long) area.x + (long) first * xStep;
        boolean oddStep = (xStep & 1) != 0;
        if (((firstSite - x) & 1) != 0) {
            if (!oddStep) {
                return;
            }
            first++;
            firstSite += xStep;
        }
        int destinationStep = oddStep ? 2 : 1;
        int sourceStep = oddStep ? xStep : xStep / 2;
        int source = (int) ((firstSite - x) / 2);
        int destinationRow = offset + (relativeY / yStep) * stride;
        for (int column = first; column < end; column += destinationStep, source += sourceStep) {
            pixels[destinationRow + column] = levels == null ? (short) row[source] : levels[row[source]];
        }
    }

    private static int rowsToRead(Rectangle area, int xStep, int yStep, int x, int y, int columns, int rows) {
        if (lastSample(area.x, area.width, xStep, x, columns) < 0) {
            return 0;
        }
        int lastY = lastSample(area.y, area.height, yStep, y, rows);
        return lastY < 0 ? 0 : 1 + (lastY - y) / 2;
    }

    /** Last site common to the requested sampling grid and this tile plane's even or odd phase. */
    private static int lastSample(int start, int length, int step, int planeStart, int planeLength) {
        int first = Math.max(start, planeStart);
        int end = Math.min(start + length - 1, planeStart + 2 * (planeLength - 1));
        if (end < first) {
            return -1;
        }
        int last = end - (end - start) % step;
        if (((last - planeStart) & 1) != 0) {
            if ((step & 1) == 0) {
                return -1;
            }
            last -= step;
        }
        return last >= first ? last : -1;
    }

    private Rectangle rawArea(Cr3DecodeOptions options, RawTrack track) {
        return switch (options.outputMode()) {
            case RAW_SENSOR -> new Rectangle(track.width, track.height);
            case RAW_LINEAR -> options.cropToActiveArea()
                    ? activeArea(track.width, track.height) : new Rectangle(track.width, track.height);
            default -> throw new IllegalArgumentException("A Bayer output mode is required");
        };
    }

    private static short[] linearLevels(int depth, boolean subtractBlack) {
        int maximum = (1 << depth) - 1;
        int black = subtractBlack ? BlackLevelProcessor.DEFAULT_BLACK_LEVEL : 0;
        short[] levels = new short[maximum + 1];
        for (int i = black; i <= maximum; i++) {
            levels[i] = (short) ((long) (i - black) * 65535 / maximum);
        }
        return levels;
    }

    private record RawTrack(Cr3Track source, Cr3Sample sample, int width, int height, int depth, CrxHeader.CodecVersion version) {}

    private Cr3RawImage decodeRawBayer() throws Cr3Exception, IOException {
        RawTrack track = rawTrack();
        CrxSensorDecoder sensor = prepareSensor(track);
        var area = new Rectangle(track.width, track.height);
        int[] samples = new int[Math.multiplyExact(track.width, track.height)];
        sensor.decodeRows((x, y, row) -> copyBayerRow(samples, null, area, x, y, row), 0);
        return new Cr3RawImage(track.width, track.height, samples, track.depth,
                CrxLosslessRawDecoder.resolveBayerPattern(track.source.cmp1()));
    }

    private CrxSensorDecoder prepareSensor(RawTrack track) throws Cr3Exception, IOException {
        // The container yields stream positions. The codec resolves its subbands within this sample.
        long offset = track.sample.offset();
        int length = (int) track.sample.size();
        if (ownedChannel != null) {
            return CrxSensorDecoder.prepare(ownedChannel, offset, length, track.width, track.height, track.depth,
                    track.version, track.source.cmp1());
        }
        return CrxSensorDecoder.prepare(input, offset, length, track.width, track.height, track.depth,
                track.version, track.source.cmp1());
    }

    private RawTrack rawTrack() throws Cr3Exception {
        if (container == null) {
            throw new IllegalStateException("No input set — call setInput() first");
        }
        Cr3Track rawTrack = selectedTrack == null ? primaryTrack() : selectedTrack;
        if (rawTrack == null) {
            throw new Cr3Exception("No CRX RAW track found in CR3 file");
        }

        if (rawTrack.sampleCount() == 0) throw new Cr3Exception("No RAW samples");
        var sample = rawTrack.sample(selectedSample);
        if (sample.size() <= 0 || sample.size() > Integer.MAX_VALUE) {
            throw new Cr3Exception("Invalid CRX RAW track size: " + sample.size());
        }

        int rawWidth = rawTrack.width();
        int rawHeight = rawTrack.height();
        int bitDepth = metadata != null ? metadata.bitDepth() : 14;
        Cmp1Box cmp1 = rawTrack.cmp1();
        if (cmp1 != null) {
            if (cmp1.imageWidth() > 0) {
                rawWidth = cmp1.imageWidth();
            }
            if (cmp1.imageHeight() > 0) {
                rawHeight = cmp1.imageHeight();
            }
            if (cmp1.bitsPerSample() > 0) {
                bitDepth = cmp1.bitsPerSample();
            }
            LOG.info("Using CMP1 metadata: {}x{}, bitDepth={}, tiles={}x{}, planes={}, "
                            + "waveletLevels={}, encodingType={}, multipleHTiles={}, mdatHeaderSize={}",
                    rawWidth, rawHeight, bitDepth, cmp1.tileWidth(), cmp1.tileHeight(),
                    cmp1.numPlanes(), cmp1.waveletLevels(), cmp1.encodingType(),
                    cmp1.multipleHTiles(), cmp1.mdatHeaderSize());
        }

        String cncvVersion = container.cncvBox() == null ? null : container.cncvBox().versionString();
        var version = CrxHeader.detectVersion(cmp1, cncvVersion);
        return new RawTrack(rawTrack, sample, rawWidth, rawHeight, bitDepth, version);
    }

    private Rectangle activeArea(int width, int height) {
        if (metadata != null) {
            int left = Math.clamp(metadata.activeAreaLeft(), 0, width);
            int top = Math.clamp(metadata.activeAreaTop(), 0, height);
            int right = Math.clamp(metadata.activeAreaRight(), 0, width);
            int bottom = Math.clamp(metadata.activeAreaBottom(), 0, height);
            if (right > left && bottom > top) {
                return new Rectangle(left, top, right - left, bottom - top);
            }
        }
        return new Rectangle(width, height);
    }

    private static void copyBayerRow(int[] destination, short[] compactDestination, Rectangle area,
                                     int x, int y, int[] row) {
        int relativeY = y - area.y;
        if (relativeY < 0 || relativeY >= area.height) {
            return;
        }
        // A tile-plane row visits every second site. Clip in plane coordinates to retain its phase.
        int first = Math.max(0, Math.ceilDiv(area.x - x, 2));
        int end = Math.min(row.length, Math.ceilDiv(area.x + area.width - x, 2));
        int dest = relativeY * area.width + (x + 2 * first - area.x);
        if (compactDestination != null) {
            // Native decoders validate or clamp the emitted sensor codes before this copy.
            for (int i = first; i < end; i++, dest += 2) {
                compactDestination[dest] = (short) row[i];
            }
        } else {
            for (int i = first; i < end; i++, dest += 2) {
                destination[dest] = row[i];
            }
        }
    }

    /** Sensor and compact coordinates along one axis of a sampled RGB grid. */
    private static final class SampleAxis {
        final int extent;
        final int first;
        final int requestedStep;
        final int intervals;
        final int gap;
        final int size;
        final int span;
        final int step;

        SampleAxis(int extent, int first, int length, int requestedStep) {
            this.extent = extent;
            this.first = first;
            this.requestedStep = requestedStep;
            intervals = (length - 1) / requestedStep;
            // Each selected pixel needs its left and right neighbor. Keeping four
            // slots for even spacing or three for odd spacing preserves the CFA phase.
            step = intervals == 0 ? requestedStep : Math.min(requestedStep, 4 - (requestedStep & 1));
            gap = requestedStep - step;
            size = extent - intervals * gap;
            span = length - intervals * gap;
        }

        /** Compact index for a coordinate to retain, or -1 in a discarded gap. */
        int index(int coordinate) {
            if (gap == 0) {
                return coordinate;
            }
            int relative = Math.max(0, coordinate - first + 1);
            int block = Math.min(relative / requestedStep, intervals);
            if (block < intervals && relative - block * requestedStep >= step) {
                return -1;
            }
            return coordinate - block * gap;
        }

        /** Number of retained coordinates strictly before the given clipped endpoint. */
        int countBefore(int endpoint) {
            // The right-exclusive full extent can be Integer.MAX_VALUE.
            long relative = Math.max(0L, (long) endpoint - first + 1);
            int block = (int) Math.min(relative / requestedStep, intervals);
            int skipped = block * gap;
            if (block < intervals) {
                skipped += Math.max(0, (int) (relative - (long) block * requestedStep) - step);
            }
            return endpoint - skipped;
        }

        int original(int position) {
            int relative = Math.max(0, position - first + 1);
            // Where gaps exist the physical spacing is always three or four.
            int block = step == 3 ? relative / 3 : relative / 4;
            return position + Math.min(block, intervals) * gap;
        }
    }

    private record SampleGrid(SampleAxis columns, SampleAxis rows) {
        CrxSensorDecoder.RowConsumer consumer(short[] samples, Rectangle area, ObBlackLevelEstimator ob) {
            return (x, y, row) -> {
                if (ob != null) {
                    ob.addPlaneRow(x, y, row);
                }
                copy(samples, x - area.x, y - area.y, row);
            };
        }

        void copy(short[] samples, int x, int y, int[] plane) {
            if (y < 0 || y >= rows.extent) {
                return;
            }
            int storedY = rows.index(y);
            if (storedY < 0) {
                return;
            }
            int rowOffset = storedY * columns.size;
            if (columns.gap == 0) {
                int first = Math.max(0, Math.ceilDiv(-x, 2));
                int end = Math.min(plane.length, Math.ceilDiv(columns.extent - x, 2));
                int dest = rowOffset + x + 2 * first;
                for (int i = first; i < end; i++, dest += 2) {
                    samples[dest] = (short) plane[i];
                }
                return;
            }
            int left = Math.max(0, x);
            int right = (int) Math.min(columns.extent, (long) x + 2L * plane.length);
            if (left >= right) {
                return;
            }
            int start = columns.countBefore(left);
            int end = columns.countBefore(right);
            // Removing pairs preserves parity, including when the left edge was discarded.
            start += (start ^ x) & 1;
            for (int dest = start; dest < end; dest += 2) {
                int source = (columns.original(dest) - x) / 2;
                samples[rowOffset + dest] = (short) plane[source];
            }
        }
    }

    private record BlackLevelResolution(PedestalSource source, BlackLevel blackLevel) {}

    private BlackLevelResolution resolveBlackLevelResolution(BlackLevel obLevel) {
        if (obLevel != null) {
            LOG.debug("Using OB-estimated per-row black level");
            return new BlackLevelResolution(PedestalSource.OB_PER_ROW, obLevel);
        }

        // Fall back to per-channel from MakerNote metadata
        if (metadata != null && metadata.perChannelBlackLevels() != null) {
            return new BlackLevelResolution(
                    PedestalSource.METADATA_PER_CHANNEL,
                    BlackLevel.perChannel(metadata.perChannelBlackLevels()));
        }

        // Final fallback: global default
        return new BlackLevelResolution(PedestalSource.DEFAULT_GLOBAL, BlackLevel.defaultLevel());
    }

    /**
     * Returns the recorded CTMD calibration for the current input, or null when unavailable.
     * Resolves it on demand so geometry, preview and native sensor reads can skip CTMD.
     */
    public Cr3ColorData getCaptureColorData() {
        if (input != null && fileMetadata != null && hasCaptureMetadata() && !captureColorDataRead) {
            try {
                captureColorData = Cr3ColorData.read(input, container);
            } catch (IOException e) {
                LOG.warn("Could not read CR3 sensor calibration: {}", e.getMessage());
            }
            captureColorDataRead = true;
        }
        return captureColorData;
    }

    /**
     * Resolves the best available white balance multipliers.
     * Uses the recorded CTMD or MakerNote gains, with daylight values as fallback.
     */
    private double[] resolveWhiteBalance() {
        Cr3ColorData color = getCaptureColorData();
        if (color != null) {
            double[] captureGains = color.whiteBalanceMultipliers();
            if (captureGains != null) {
                return captureGains;
            }
        }
        if (metadata != null && metadata.whiteBalanceMultipliers() != null) {
            return metadata.whiteBalanceMultipliers();
        }
        return WhiteBalanceProcessor.DEFAULT_DAYLIGHT_MULTIPLIERS;
    }

    /**
     * Resolves the best available color matrix for the camera model.
     * Priority: dual-illuminant interpolated (if color temp available) &gt; camera-specific &gt; generic fallback.
     */
    private double[][] resolveColorMatrix() {
        if (metadata == null || metadata.cameraModel() == null || metadata.cameraModel().isEmpty()) {
            return CameraColorMatrixRegistry.GENERIC_CANON_D65;
        }

        String model = metadata.cameraModel();

        // Try dual-illuminant interpolation if color temperature is available
        if (DualIlluminantColorMatrix.hasDualProfile(model)
                && metadata.makerNoteData() != null
                && metadata.makerNoteData().colorTemperature() > 0) {
            int colorTemp = metadata.makerNoteData().colorTemperature();
            LOG.debug("Using dual-illuminant matrix interpolation for '{}' at {}K", model, colorTemp);
            return DualIlluminantColorMatrix.getInterpolatedMatrix(model, colorTemp);
        }

        return CameraColorMatrixRegistry.getMatrix(model);
    }
}
