package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.imageio.ImageIO;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SeriesProcessorTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @EnumSource(value = SeriesProcessor.Mode.class, names = {"DEPTH", "CONFIDENCE", "REFOCUS"})
    void refusesInsufficientDepthWorkspaceBeforeOpeningTheFirstRaster(SeriesProcessor.Mode mode) throws Exception {
        var original = new OriginalFrame("missing.png", directory.resolve("missing.png"));
        long frameBytes = 8L * 64 * 64 + (4L << 20);
        long required = frameBytes + FocusPlanes.workingBytes(64, 64) + (24L << 20);
        var budget = new RawDecodeBudget(1, required - 1);
        var files = mock(StackFileProcessor.class);
        when(files.inspect(original, true)).thenReturn(new StackFileProcessor.Input(
                original, new Dimension(64, 64), StackFileProcessor.Source.RASTER, false, frameBytes));
        Path output = directory.resolve("rejected.png");
        var failure = assertThrows(IllegalArgumentException.class, () ->
                new SeriesProcessor(files, budget).process(List.of(original, original), output, mode, 1));
        assertEquals("Series exceeds the processing budget", failure.getMessage());
        assertFalse(Files.exists(output));
    }

    @Test
    void raw16DecoderWorkspaceCannotReuseTheSmallerRgb8Reservation() throws Exception {
        var original = new OriginalFrame("missing.cr3", directory.resolve("missing.cr3"));
        long frameBytes = RawDecodeBudget.estimateRawBytes(64, 64, false, 1);
        long rgb8Reservation = frameBytes + FocusPlanes.workingBytes(64, 64) + (24L << 20);
        var budget = new RawDecodeBudget(1, rgb8Reservation);
        var files = mock(StackFileProcessor.class);
        when(files.inspect(original, true)).thenReturn(new StackFileProcessor.Input(
                original, new Dimension(64, 64), StackFileProcessor.Source.RAW, true, frameBytes));
        var failure = assertThrows(IllegalArgumentException.class, () ->
                new SeriesProcessor(files, budget).process(List.of(original, original),
                        directory.resolve("rejected.png"), SeriesProcessor.Mode.REFOCUS, 1));
        assertEquals("Series exceeds the processing budget", failure.getMessage());
    }

    @ParameterizedTest
    @EnumSource(value = SeriesProcessor.Mode.class, names = {"DEPTH", "CONFIDENCE", "REFOCUS"})
    void acceptsTheCompleteRasterReservation(SeriesProcessor.Mode mode) throws Exception {
        Path input = directory.resolve("input.png");
        assertTrue(ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB), "png", input.toFile()));
        var original = new OriginalFrame("input.png", input);
        long required = 8L * 64 * 64 + (4L << 20) + FocusPlanes.workingBytes(64, 64) + (24L << 20);
        var budget = new RawDecodeBudget(1, required);
        var processor = new SeriesProcessor(new StackFileProcessor(budget), budget);
        Path output = directory.resolve("accepted.png");
        processor.process(List.of(original, original), output, mode, 1);
        var result = ImageIO.read(output.toFile());
        assertEquals(64, result.getWidth());
        assertEquals(64, result.getHeight());
    }

    @Test
    void developsRawAtSixteenBitsBeforeRefocusing() throws Exception {
        Path input = Path.of("../canon-cr3-imageio/src/test/resources/com/photographer/focusstack/cr3/imageio/four-sites.cr3");
        BufferedImage expected;
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(input);
            expected = decoder.decode(Cr3DecodeOptions.rawProcessed(Cr3DecodeOptions.BitDepth.SIXTEEN));
        }
        int[] samples = expected.getRaster().getPixels(0, 0, expected.getWidth(), expected.getHeight(), (int[]) null);
        assertTrue(Arrays.stream(samples).anyMatch(value -> value % 257 != 0), "The fixture must exercise RGB16 low bits");
        var original = new OriginalFrame("four-sites.cr3", input);
        var budget = new RawDecodeBudget(1, 150L << 20);
        Path output = directory.resolve("raw-refocus.png");
        new SeriesProcessor(new StackFileProcessor(budget), budget)
                .process(List.of(original, original), output, SeriesProcessor.Mode.REFOCUS, 1);
        var result = ImageIO.read(output.toFile());
        assertEquals(DataBuffer.TYPE_USHORT, result.getRaster().getTransferType());
        assertArrayEquals(samples, result.getRaster().getPixels(0, 0,
                result.getWidth(), result.getHeight(), (int[]) null));
    }
}
