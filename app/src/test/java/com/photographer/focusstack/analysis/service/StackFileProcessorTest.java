package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.testutil.Cr3TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StackFileProcessorTest {

    @TempDir
    Path directory;

    @Test
    void processesJpegOnlyStacksAndPreservesOriginalOrder() throws Exception {
        var processor = new StackFileProcessor(new RawDecodeBudget(2, 64L << 20));
        var first = new BufferedImage(13, 11, BufferedImage.TYPE_INT_RGB);
        var next = new BufferedImage(13, 11, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < first.getHeight(); y++) {
            for (int x = 0; x < first.getWidth(); x++) {
                first.setRGB(x, y, 0xff444444);
                next.setRGB(x, y, 0xffbbbbbb);
            }
        }
        Path original = directory.resolve("frame-0");
        Path second = directory.resolve("frame-1");
        ImageIO.write(first, "jpeg", original.toFile());
        ImageIO.write(next, "jpeg", second.toFile());

        var result = processor.merge(List.of(
                new OriginalFrame("IMG_0001.JPG", original),
                new OriginalFrame("IMG_missing.JPG", directory.resolve("missing")),
                new OriginalFrame("IMG_0002.JPG", second)));

        assertEquals(StackFileProcessor.Source.RASTER, result.source());
        assertEquals(2, result.frameCount());
        var image = ImageIO.read(new ByteArrayInputStream(result.png()));
        assertEquals(ImageIO.read(original.toFile()).getRGB(6, 5), image.getRGB(6, 5));
    }

    @Test
    void regionalBuffersCountTowardsTheSharedDecodeBudget() throws Exception {
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB);
        Path path = directory.resolve("large.png");
        ImageIO.write(image, "png", path.toFile());
        var originals = List.of(new OriginalFrame("large.png", path));
        var processor = new StackFileProcessor(new RawDecodeBudget(1, 17L << 20));
        // With the input slot and overhead, pixel selection needs 16 MiB and regional fusion over 18 MiB.
        assertThrows(RawDecodeBudget.LimitExceededException.class,
                () -> processor.merge(originals, FocusFusion.REGIONAL));
        // 8 MiB overhead plus the 6 MiB input slot for this raster.
        long adaptive = (14L << 20) + FocusFusion.ADAPTIVE.workingBytes(512, 512, 1);
        var intermediate = new StackFileProcessor(new RawDecodeBudget(1, adaptive - 1));
        assertEquals(StackFileProcessor.Source.RASTER, intermediate.merge(originals, FocusFusion.REGIONAL).source());
        assertThrows(RawDecodeBudget.LimitExceededException.class,
                () -> intermediate.merge(originals, FocusFusion.ADAPTIVE));
        var exact = new StackFileProcessor(new RawDecodeBudget(1, adaptive));
        assertEquals(StackFileProcessor.Source.RASTER, exact.merge(originals, FocusFusion.ADAPTIVE).source());
        assertEquals(StackFileProcessor.Source.RASTER, processor.merge(originals).source());
    }

    @Test
    void decoderSlotsAndFusionBandsFitTheLease() {
        assertEquals(4, AdaptiveFocusFusion.bandCount(3232, 9, true));
        assertEquals(6, AdaptiveFocusFusion.bandCount(3232, 9, false));
        assertEquals(6, StackFileProcessor.balancedSlots(6, 6));
        assertEquals(3, StackFileProcessor.balancedSlots(4, 6));
        for (int workers = 1; workers <= 64; workers++) {
            for (int height : new int[]{1, 128, 300, 3232, 12000}) {
                int bands = AdaptiveFocusFusion.bandCount(height, workers, true);
                assertTrue(bands >= 1 && bands <= workers);
                assertTrue(bands <= AdaptiveFocusFusion.bandCount(height, workers, false));
                int decoderWorkers = workers - bands + 1;
                for (int limit = 1; limit <= decoderWorkers; limit++) {
                    int slots = StackFileProcessor.balancedSlots(limit, decoderWorkers);
                    assertTrue(slots >= 1 && slots <= limit);
                    assertTrue(slots + bands - 1 <= workers);
                }
            }
        }
    }

    @Test
    void fullResolutionEosRLeavesRoomForADecoderUnderOneGiB() {
        int width = 6744, height = 4500, workers = 9;
        long reservation = FocusFusion.ADAPTIVE.workingBytes(width, height, workers) + (8L << 20)
                + RawDecodeBudget.estimateRawBytes(width, height, false, workers);
        assertTrue(reservation < (1L << 30));
    }

    @ParameterizedTest
    @EnumSource(FocusFusion.class)
    void reusesRawSlotsAcrossAStackWithAnInterveningRaster(FocusFusion fusion) throws Exception {
        Path raw = rawWithPreview(widerPreview());
        var original = new OriginalFrame("raw.cr3", raw);
        BufferedImage developed;
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(raw);
            developed = decoder.decode(Cr3DecodeOptions.rawProcessed());
        }
        var raster = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        raster.setRGB(0, 0, 0xff0080);
        Path path = directory.resolve("raster.png");
        ImageIO.write(raster, "png", path.toFile());
        var originals = List.of(original, original, original, new OriginalFrame("raster.png", path),
                original, original, original);
        var reference = fusion.accumulator(developed);
        for (var frame : originals) reference.add(frame == original ? developed : raster);
        int[] expected = reference.image().getRGB(0, 0, 2, 2, null, 0, 2);
        for (int workers : new int[]{1, 2}) {
            var processor = new StackFileProcessor(new RawDecodeBudget(workers, 64L << 20));
            var result = processor.merge(originals, fusion);
            assertEquals(StackFileProcessor.Source.RAW, result.source());
            assertEquals(originals.size(), result.frameCount());
            var actual = ImageIO.read(new ByteArrayInputStream(result.png()));
            assertArrayEquals(expected, actual.getRGB(0, 0, 2, 2, null, 0, 2));
        }
    }

    @Test
    void usesTheCameraPreviewWhenTheRawTrackIsUnavailable() throws Exception {
        byte[] jpeg = Cr3TestData.createMinimalJpeg();
        Path original = Files.write(directory.resolve("preview-only.cr3"),
                Cr3TestData.buildMinimalCr3WithJpeg(jpeg, jpeg));
        var processor = new StackFileProcessor(new RawDecodeBudget(1, 64L << 20));

        var result = processor.merge(List.of(new OriginalFrame("preview-only.cr3", original)));

        assertPreview(result, jpeg, 1);
    }

    @Test
    void usesPreviewDimensionsAndPixelsWhenTheRawBudgetIsTooSmall() throws Exception {
        byte[] jpeg = widerPreview();
        Path original = rawWithPreview(jpeg);
        // One tiny RAW frame plus the accumulator needs at least 16 MiB; its JPEG needs 12 MiB.
        var processor = new StackFileProcessor(new RawDecodeBudget(1, 14L << 20));

        var originals = List.of(new OriginalFrame("raw-with-preview.cr3", original));
        assertPreview(processor.merge(originals), jpeg, 1);
        assertPreview(processor.merge(originals, FocusFusion.REGIONAL), jpeg, 1);
        assertPreview(processor.merge(originals, FocusFusion.ADAPTIVE), jpeg, 1);
    }

    @Test
    void switchesTheEntireStackToPreviewsWhenOneRawTrackIsUnavailable() throws Exception {
        byte[] jpeg = widerPreview();
        Path raw = rawWithPreview(jpeg);
        Path previewOnly = Files.write(directory.resolve("preview-only.cr3"),
                Cr3TestData.buildMinimalCr3WithJpeg(jpeg, jpeg));
        var processor = new StackFileProcessor(new RawDecodeBudget(2, 64L << 20));

        var result = processor.merge(List.of(
                new OriginalFrame("raw-with-preview.cr3", raw),
                new OriginalFrame("preview-only.cr3", previewOnly)));

        assertPreview(result, jpeg, 2);
    }

    @Test
    void selectionSurvivesPreviewFallbackAndNeverRenumbersMissingFiles() throws Exception {
        var stream = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB), "jpeg", stream);
        byte[] jpeg = stream.toByteArray();
        Path file = Files.write(directory.resolve("preview-only.cr3"), Cr3TestData.buildMinimalCr3WithJpeg(jpeg, jpeg));
        var input = new OriginalFrame("preview-only.cr3", file);
        var processor = new StackFileProcessor(new RawDecodeBudget(2, 64L << 20));
        var regions = new FocusRegions(2, 2, List.of(0));
        var result = processor.merge(List.of(input, input), FocusFusion.ADAPTIVE_AUTO, regions);
        assertPreview(result, jpeg, 2);
        assertEquals(FocusRegions.Status.UNRESOLVED, result.selection().status());
        assertEquals(List.of(0, 1), result.selection().indices());
        var missing = new OriginalFrame("missing", directory.resolve("missing"));
        assertThrows(java.io.IOException.class, () ->
                processor.merge(List.of(missing, input, input), FocusFusion.PIXEL, regions));
    }

    private static byte[] widerPreview() throws Exception {
        var image = new BufferedImage(5, 3, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, (40 + 30 * x) << 16 | (50 + 45 * y) << 8 | 220 - 15 * x);
            }
        }
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", output);
        return output.toByteArray();
    }

    private Path rawWithPreview(byte[] jpeg) throws Exception {
        byte[] raw = Files.readAllBytes(Path.of(
                "../canon-cr3-imageio/src/test/resources/com/photographer/focusstack/cr3/imageio/four-sites.cr3"));
        var header = ByteBuffer.allocate(16 + jpeg.length).putInt(0).putShort((short) 1)
                .putShort((short) 5).putShort((short) 3).putShort((short) 1).putInt(jpeg.length).put(jpeg);
        // Append the existing PRVW container layout; all original RAW track offsets remain unchanged.
        byte[] preview = Cr3TestData.buildBox("uuid", Cr3TestData.concat(
                HexFormat.of().parseHex("eaf42b5e1c984b88b9fbb7dc406e4d16"), new byte[8],
                Cr3TestData.buildBox("PRVW", header.array())));
        return Files.write(directory.resolve("raw-with-preview.cr3"), Cr3TestData.concat(raw, preview));
    }

    private static void assertPreview(StackFileProcessor.Result result, byte[] jpeg, int frameCount) throws Exception {
        assertEquals(StackFileProcessor.Source.EMBEDDED_PREVIEW, result.source());
        assertEquals(frameCount, result.frameCount());
        BufferedImage expected = ImageIO.read(new ByteArrayInputStream(jpeg));
        BufferedImage actual = ImageIO.read(new ByteArrayInputStream(result.png()));
        assertEquals(expected.getWidth(), actual.getWidth());
        assertEquals(expected.getHeight(), actual.getHeight());
        int width = expected.getWidth();
        int height = expected.getHeight();
        assertArrayEquals(expected.getRGB(0, 0, width, height, null, 0, width),
                actual.getRGB(0, 0, width, height, null, 0, width));
    }

    @Test
    void developsTheOriginalSensorImageForACr3Stack() throws Exception {
        Path path = Path.of(System.getProperty("cr3.stack.test",
                "../canon-cr3-imageio/src/test/resources/samples/eosr-iso-low.cr3"));
        var processor = new StackFileProcessor(new RawDecodeBudget(1, 768L << 20));
        var frame = new OriginalFrame("IMG_0001.CR3", path);
        Dimension expected;
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(path);
            expected = decoder.getRawProcessedBounds(Cr3DecodeOptions.rawProcessed()).getSize();
        }

        var result = processor.merge(List.of(frame, frame));

        assertEquals(StackFileProcessor.Source.RAW, result.source());
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(result.png()))) {
            var reader = ImageIO.getImageReaders(input).next();
            try {
                reader.setInput(input);
                assertEquals(expected.width, reader.getWidth(0));
                assertEquals(expected.height, reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        }
    }
}
