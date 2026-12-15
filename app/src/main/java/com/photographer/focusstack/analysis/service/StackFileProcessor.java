package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.imageio.CanonCr3ImageReader;
import com.photographer.focusstack.cr3.preview.Cr3PreviewExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.FastByteArrayOutputStream;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Develops the originals and merges them in acquisition order within a shared working-set budget. */
@Service
public final class StackFileProcessor {
    private static final Logger log = LoggerFactory.getLogger(StackFileProcessor.class);
    private static final long MIB = 1L << 20;
    private final RawDecodeBudget budget;

    public StackFileProcessor(RawDecodeBudget budget) {
        this.budget = budget;
    }

    public enum Source {
        RAW, RASTER, EMBEDDED_PREVIEW
    }

    public record Result(byte[] png, Source source, int frameCount, int adjustedFrames, int locallyAdjustedFrames,
                         FocusRegions.Selection selection) {
        public Result(byte[] png, Source source, int frameCount, int adjustedFrames, int locallyAdjustedFrames) {
            this(png, source, frameCount, adjustedFrames, locallyAdjustedFrames, null);
        }

        public Result(byte[] png, Source source, int frameCount, int adjustedFrames) {
            this(png, source, frameCount, adjustedFrames, 0);
        }

        public Result(byte[] png, Source source, int frameCount) {
            this(png, source, frameCount, 0);
        }
    }

    public Result merge(List<OriginalFrame> originals) throws IOException {
        return merge(originals, FocusFusion.PIXEL);
    }

    public Result merge(List<OriginalFrame> originals, FocusFusion fusion) throws IOException {
        return merge(originals, fusion, null);
    }

    public Result merge(List<OriginalFrame> originals, FocusFusion fusion, FocusRegions regions) throws IOException {
        if (regions != null && originals.size() > 100) {
            throw new IllegalArgumentException("Select from at most 100 captured frames");
        }
        if (originals.isEmpty()) {
            throw new IllegalArgumentException("At least one original is required");
        }
        try {
            return merge(originals, fusion, regions, true);
        } catch (RawDecodeException unavailable) {
            // Use one consistent development mode for the entire stack.
            log.info("Using embedded previews for stack development: {}", unavailable.getMessage());
            return merge(originals, fusion, regions, false);
        }
    }

    private Result merge(List<OriginalFrame> originals, FocusFusion fusion, FocusRegions regions,
                         boolean preferRaw) throws IOException {
        List<Input> inputs = new ArrayList<>(originals.size());
        for (OriginalFrame frame : originals) {
            try {
                inputs.add(inspect(frame, preferRaw));
            } catch (RawDecodeException | InterruptedIOException failure) {
                throw failure;
            } catch (IOException unreadable) {
                if (regions != null) throw unreadable; // Selection indices must match the request.
                log.warn("Skipping unreadable stack original {}", frame.fileName(), unreadable);
            }
        }
        if (inputs.isEmpty()) {
            throw new IOException("No readable stack originals");
        }
        Dimension dimensions = inputs.getFirst().size();
        long pixels = (long) dimensions.width * dimensions.height;
        if (pixels < 1 || pixels > Integer.MAX_VALUE) {
            throw new IOException("Unsupported stack dimensions: " + dimensions);
        }
        if (inputs.stream().anyMatch(input -> !dimensions.equals(input.size()))) {
            throw new IOException("All stack originals must have the same developed dimensions");
        }

        // Regional and adaptive fusion create the packed output only after draining all decoder slots.
        // One released slot covers that output (each input reservation includes at least 4 B/pixel).
        int cpuBudget = budget.capacityWorkers();
        long stackBytes = fusion.workingBytes(dimensions.width, dimensions.height, cpuBudget) + 8 * MIB;
        boolean hasRaw = inputs.stream().anyMatch(input -> input.source() == Source.RAW);
        long frameBytes = inputs.stream().mapToLong(Input::estimatedBytes).max().orElseThrow();
        boolean fastRaw = hasRaw && fusion.adaptive() && FocusGradients.INSTANCE.blend() != null;
        int maxBands = fusion.adaptive()
                ? AdaptiveFocusFusion.bandCount(dimensions.height, cpuBudget, fastRaw) : 1;
        int maxParallel = Math.min(cpuBudget - maxBands + 1, inputs.size());
        long preferredFrameSlots = Math.min(maxParallel, (Long.MAX_VALUE - stackBytes) / frameBytes);
        long preferredBytes = stackBytes + preferredFrameSlots * frameBytes;
        int requestedWorkers = hasRaw ? cpuBudget : maxParallel + maxBands - 1;
        try (var lease = budget.acquire(stackBytes + frameBytes, preferredBytes, requestedWorkers)) {
            int slotsByMemory = (int) ((lease.bytes() - stackBytes) / frameBytes);
            // The caller processes one band in the slot released by the current decoder.
            int bands = Math.min(maxBands, AdaptiveFocusFusion.bandCount(dimensions.height, lease.workers(), fastRaw));
            int decoderWorkers = lease.workers() - bands + 1;
            int parallel = Math.min(maxParallel, Math.min(decoderWorkers, slotsByMemory));
            if (fastRaw && parallel < inputs.size()) {
                parallel = balancedSlots(parallel, decoderWorkers);
            }
            FocusRegions.Selection selection = regions == null ? null
                    : select(inputs, regions, parallel, lease.workers());
            List<Input> chosen = selection == null ? inputs : selection.indices().stream().map(inputs::get).toList();
            Merged merged = mergeInOrder(chosen, fusion, Math.min(parallel, chosen.size()), decoderWorkers, bands);
            if (selection != null && merged.frameCount() != chosen.size()) {
                throw new IOException("Selected frames could not all be merged");
            }
            var output = new FastByteArrayOutputStream(64 * 1024);
            if (!ImageIO.write(merged.image(), "png", output)) {
                throw new IOException("No PNG writer available for the merged stack");
            }
            // The stream is local and never written again. Transfer its exact-size array.
            return new Result(output.toByteArrayUnsafe(), merged.source(), merged.frameCount(),
                    merged.adjustedFrames(), merged.locallyAdjustedFrames(), selection);
        } catch (RawDecodeBudget.LimitExceededException insufficient) {
            if (hasRaw) {
                throw new RawDecodeException(insufficient.getMessage(), insufficient);
            }
            throw insufficient;
        }
    }

    // Use the same development path and bounded slots on both passes. Retain scores, never a stack of rasters.
    private static FocusRegions.Selection select(List<Input> inputs, FocusRegions regions, int parallel, int workers)
            throws IOException {
        double[][] scores = new double[inputs.size()][];
        try (var tasks = Executors.newFixedThreadPool(parallel)) {
            var pending = new ArrayDeque<Future<BufferedImage>>(parallel);
            try {
                for (int i = 0; i < parallel; i++) {
                    pending.addLast(submit(tasks, inputs.get(i), workersForSlot(i, parallel, workers), null));
                }
                for (int i = 0; i < inputs.size(); i++) {
                    BufferedImage image = await(pending.removeFirst());
                    scores[i] = regions.measure(image);
                    if (i + parallel < inputs.size()) {
                        Input next = inputs.get(i + parallel);
                        BufferedImage reuse = inputs.get(i).reusable() && next.reusable() ? image : null;
                        pending.addLast(submit(tasks, next, workersForSlot(i % parallel, parallel, workers), reuse));
                    }
                }
            } catch (IOException | RuntimeException | Error failure) {
                tasks.shutdownNow();
                throw failure;
            }
        }
        return regions.select(scores);
    }

    private static Merged mergeInOrder(List<Input> inputs, FocusFusion fusion, int parallel, int workerBudget, int bands)
            throws IOException {
        var pending = new ArrayDeque<Future<BufferedImage>>(parallel);
        try (var tasks = Executors.newFixedThreadPool(parallel + bands - 1)) {
            try {
                for (int i = 0; i < parallel; i++) {
                    pending.addLast(submit(tasks, inputs.get(i), workersForSlot(i, parallel, workerBudget), null));
                }
                int next = parallel;
                int current = 0;
                int accepted = 0;
                Source source = Source.RASTER;
                FocusFusion.Accumulator accumulator = null;
                BufferedImage destination = null;
                while (!pending.isEmpty()) {
                    Input input = inputs.get(current++);
                    BufferedImage image = readIfAvailable(pending.removeFirst(), input);
                    if (image != null) {
                        if (accumulator == null) {
                            accumulator = fusion.accumulator(image, tasks, bands);
                        }
                        accumulator.add(image);
                        if (input.reusable() && pending.isEmpty() && next == inputs.size()) {
                            destination = image;
                        }
                        accepted++;
                        if (input.source() != Source.RASTER) {
                            source = input.source();
                        }
                    }
                    // add() has joined every band. Only this slot may now overwrite its RGB buffer.
                    // A rotated RAW or another reader may allocate a separate destination.
                    if (next < inputs.size()) {
                        int workers = workersForSlot(next % parallel, parallel, workerBudget);
                        Input nextInput = inputs.get(next++);
                        BufferedImage reusable = input.reusable() && nextInput.reusable() ? image : null;
                        pending.addLast(submit(tasks, nextInput, workers, reusable));
                    }
                }
                if (accumulator == null) {
                    throw new IOException("No readable stack originals");
                }
                return new Merged(accumulator.finish(destination), source, accepted, accumulator.adjustedFrames(),
                        accumulator.locallyAdjustedFrames());
            } catch (IOException | RuntimeException | Error failure) {
                tasks.shutdownNow();
                throw failure;
            }
        }
    }

    // When memory limits prefetch, avoid a long queue behind a single slower slot.
    // Six workers with four available slots can run three two-worker decodes.
    static int balancedSlots(int slots, int workers) {
        if (slots <= 2 || slots >= workers) return slots;
        return Math.max(2, workers / Math.ceilDiv(workers, slots));
    }

    private static int workersForSlot(int slot, int slots, int budget) {
        int share = budget / slots;
        return slot < budget % slots ? share + 1 : share;
    }

    private static BufferedImage readIfAvailable(Future<BufferedImage> future, Input input) throws IOException {
        try {
            return await(future);
        } catch (RawDecodeException | InterruptedIOException failure) {
            throw failure;
        } catch (IOException unreadable) {
            log.warn("Skipping unreadable stack original {}", input.frame().fileName(), unreadable);
            return null;
        }
    }

    private static Future<BufferedImage> submit(ExecutorService tasks, Input input, int workers,
                                                  BufferedImage destination) {
        return tasks.submit(() -> read(input, workers, destination));
    }

    Input inspect(OriginalFrame frame, boolean preferRaw) throws IOException {
        return withReader(frame, reader -> {
            boolean cr3 = reader instanceof CanonCr3ImageReader;
            if (cr3 && preferRaw) {
                return inspectRaw(frame);
            }
            Dimension size = cr3 ? withPreviewReader(frame, StackFileProcessor::imageDimensions)
                    : imageDimensions(reader);
            Source source = cr3 ? Source.EMBEDDED_PREVIEW : Source.RASTER;
            return new Input(frame, size, source, false, 8L * size.width * size.height + 4 * MIB);
        });
    }

    static BufferedImage read(Input input, int workers, BufferedImage destination) throws IOException {
        return read(input, workers, destination, false);
    }

    static BufferedImage read(Input input, int workers, BufferedImage destination, boolean deep) throws IOException {
        OriginalFrame frame = input.frame();
        if (input.source() == Source.RAW) {
            try (var decoder = new Cr3Decoder()) {
                decoder.setInput(frame.path());
                var options = Cr3DecodeOptions.rawProcessed(deep ? Cr3DecodeOptions.BitDepth.SIXTEEN : Cr3DecodeOptions.BitDepth.EIGHT).maxWorkers(workers);
                assertDimensions(input, decoder.getRawProcessedBounds(options).getSize());
                return decoder.decodeRawProcessedRegion(options, null, destination);
            } catch (Cr3Exception | EOFException unavailable) {
                throw new RawDecodeException(frame, unavailable);
            }
        }
        ReadOperation<BufferedImage> read = reader -> {
            assertDimensions(input, imageDimensions(reader));
            return reader.read(0);
        };
        return input.source() == Source.EMBEDDED_PREVIEW ? withPreviewReader(frame, read) : withReader(frame, read);
    }

    private static void assertDimensions(Input input, Dimension current) throws IOException {
        if (!input.size().equals(current)) {
            throw new IOException("Frame dimensions changed while merging " + input.frame().fileName());
        }
    }

    private static BufferedImage await(Future<BufferedImage> future) throws IOException {
        try {
            return future.get();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while processing stack originals");
        } catch (ExecutionException failure) {
            switch (failure.getCause()) {
                case IOException error -> throw error;
                case RuntimeException error -> throw error;
                case Error error -> throw error;
                default -> throw new IOException("Unable to decode a stack original", failure);
            }
        }
    }

    private Input inspectRaw(OriginalFrame frame) throws IOException {
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(frame.path());
            Dimension size = decoder.getRawProcessedBounds(Cr3DecodeOptions.rawProcessed()).getSize();
            var metadata = decoder.getMetadata();
            boolean orientationCopy = metadata != null && metadata.orientation() >= 2 && metadata.orientation() <= 8;
            return new Input(frame, size, Source.RAW, !orientationCopy,
                    RawDecodeBudget.estimateRawBytes(size.width, size.height, orientationCopy, budget.capacityWorkers()));
        } catch (Cr3Exception | EOFException unavailable) {
            throw new RawDecodeException(frame, unavailable);
        }
    }

    private static Dimension imageDimensions(ImageReader reader) throws IOException {
        return new Dimension(reader.getWidth(0), reader.getHeight(0));
    }

    private static <T> T withReader(OriginalFrame frame, ReadOperation<T> operation) throws IOException {
        try (var input = new FileImageInputStream(frame.path().toFile())) {
            return withReader(frame, input, operation);
        }
    }

    private static <T> T withPreviewReader(OriginalFrame frame, ReadOperation<T> operation) throws IOException {
        try (var input = new FileImageInputStream(frame.path().toFile())) {
            byte[] jpeg = Cr3PreviewExtractor.extractPreviewBytes(input, Cr3Parser.parse(input));
            try (var preview = new MemoryCacheImageInputStream(new ByteArrayInputStream(jpeg))) {
                // Inspect the JPEG header before reserving pixels; CR3 reader dimensions describe RAW.
                return withReader(frame, preview, operation);
            }
        } catch (Cr3Exception unavailable) {
            throw new IOException("Unable to read embedded preview of " + frame.fileName(), unavailable);
        }
    }

    private static <T> T withReader(OriginalFrame frame, ImageInputStream input, ReadOperation<T> operation)
            throws IOException {
        var readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) {
            throw new IOException("No image reader available for " + frame.fileName());
        }
        ImageReader reader = readers.next();
        try {
            reader.setInput(input, false, true);
            return operation.read(reader);
        } finally {
            reader.dispose();
        }
    }

    record Input(OriginalFrame frame, Dimension size, Source source,
                         boolean reusable, long estimatedBytes) {}

    private record Merged(BufferedImage image, Source source, int frameCount, int adjustedFrames, int locallyAdjustedFrames) {}

    @FunctionalInterface
    private interface ReadOperation<T> {
        T read(ImageReader reader) throws IOException;
    }

    private static final class RawDecodeException extends IOException {
        private static final long serialVersionUID = 1L;

        private RawDecodeException(OriginalFrame frame, Exception cause) {
            this("Unable to develop RAW original " + frame.fileName(), cause);
        }

        private RawDecodeException(String message, Exception cause) {
            super(message, cause);
        }
    }
}
