package com.photographer.focusstack.analysis.service;

import ij.process.ByteProcessor;
import ij.process.FloatProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * {@link StackMerger} implementation using ImageJ (headless) for focus-stack merging.
 *
 * <h3>Algorithm</h3>
 * <p>For each pixel position, we select the value from the frame that has the
 * highest local sharpness (Laplacian variance) in a small neighbourhood around
 * that pixel.  This produces an "Extended Depth of Field" image that keeps the
 * sharpest content from every frame.
 *
 * <p>The algorithm works as follows:
 * <ol>
 *   <li>Decode every frame as a grayscale {@link FloatProcessor}.</li>
 *   <li>Compute the absolute Laplacian response at every pixel for every frame.</li>
 *   <li>For each pixel, record which frame index had the highest Laplacian
 *       response.</li>
 *   <li>Build the output image by sampling each pixel from its "winner" frame.</li>
 * </ol>
 *
 * <p>For RGB frames the algorithm operates on the luminance channel and then
 * applies the selection mask to the original colour data — for now the output
 * is grayscale because the mock camera produces 8-bit data.  Colour support can
 * be added without changing the interface.
 */
@Service
public class ImageJStackMerger implements StackMerger {

    private static final Logger log = LoggerFactory.getLogger(ImageJStackMerger.class);

    /** 3×3 Laplacian kernel for sharpness measurement. */
    private static final float[] LAPLACIAN = {0, 1, 0, 1, -4, 1, 0, 1, 0};

    @Override
    public byte[] merge(List<byte[]> frames) {
        if (frames == null || frames.isEmpty()) {
            throw new IllegalArgumentException("frames must not be null or empty");
        }

        log.info("Starting ImageJ EDF stack merge of {} frames", frames.size());

        // Decode all frames
        ByteProcessor[] decoded = new ByteProcessor[frames.size()];
        int width = 0, height = 0;
        for (int i = 0; i < frames.size(); i++) {
            ByteProcessor bp = decode(frames.get(i));
            if (bp == null) {
                log.warn("Frame {} could not be decoded — skipping", i);
                continue;
            }
            if (width == 0) {
                width = bp.getWidth();
                height = bp.getHeight();
            } else if (bp.getWidth() != width || bp.getHeight() != height) {
                throw new IllegalArgumentException(
                        "All decodable frames must have identical dimensions; frame " + i
                                + " was " + bp.getWidth() + "×" + bp.getHeight()
                                + " but expected " + width + "×" + height);
            }
            decoded[i] = bp;
        }

        if (width == 0 || height == 0) {
            log.error("No valid frames to merge");
            return new byte[0];
        }

        // Compute Laplacian response for each frame
        float[][] laplacianMaps = new float[frames.size()][];
        for (int i = 0; i < frames.size(); i++) {
            if (decoded[i] == null) {
                laplacianMaps[i] = new float[width * height]; // zeros → never selected
                continue;
            }
            FloatProcessor fp = decoded[i].convertToFloatProcessor();
            fp.convolve(LAPLACIAN, 3, 3);
            float[] pixels = (float[]) fp.getPixels();
            laplacianMaps[i] = pixels;
        }

        // Build output: for each pixel pick the frame with the highest |Laplacian|
        // Track whether any valid frame was found for pixel composition
        boolean anyValidFrame = false;
        for (ByteProcessor dp : decoded) {
            if (dp != null) { anyValidFrame = true; break; }
        }
        if (!anyValidFrame) {
            log.error("All frames failed to decode — cannot produce merged output");
            return new byte[0];
        }

        ByteProcessor output = new ByteProcessor(width, height);
        for (int p = 0; p < width * height; p++) {
            int bestFrame = -1;
            float bestResponse = -1f;
            for (int i = 0; i < frames.size(); i++) {
                if (decoded[i] == null) continue; // skip undecodable frames
                float response = Math.abs(laplacianMaps[i][p]);
                if (response > bestResponse) {
                    bestResponse = response;
                    bestFrame = i;
                }
            }
            int value = bestFrame >= 0
                    ? (decoded[bestFrame].get(p % width, p / width) & 0xFF)
                    : 0;
            output.set(p % width, p / width, value);
        }

        // Encode to PNG
        try {
            BufferedImage bi = output.getBufferedImage();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(bi, "png", baos);
            byte[] result = baos.toByteArray();
            log.info("Stack merge completed: {}×{} px, {} bytes", width, height, result.length);
            return result;
        } catch (IOException e) {
            log.error("Failed to encode merged image: {}", e.getMessage(), e);
            return new byte[0];
        }
    }

    @Override
    public BufferedImage mergeImages(List<BufferedImage> images) {
        if (images == null || images.isEmpty()) {
            throw new IllegalArgumentException("images must not be null or empty");
        }

        var accumulator = new ColorAccumulator(images.getFirst());
        images.forEach(accumulator::add);
        return accumulator.image();
    }

    /** Combines one decoded image at a time using the same five-point Laplacian. */
    static final class ColorAccumulator implements FocusFusion.Accumulator {
        private final int width;
        private final int height;
        private final BufferedImage image;
        private final int[] packed;
        private final float[] bestResponse;
        private final Line[] lines;
        private int frames;

        ColorAccumulator(BufferedImage first) {
            width = first.getWidth();
            height = first.getHeight();
            int type = first.getType();
            image = new BufferedImage(width, height,
                    type == BufferedImage.TYPE_CUSTOM ? BufferedImage.TYPE_INT_RGB : type);
            packed = image.getType() == BufferedImage.TYPE_INT_RGB
                    ? ((DataBufferInt) image.getRaster().getDataBuffer()).getData() : null;
            bestResponse = new float[Math.multiplyExact(width, height)];
            lines = new Line[] {new Line(width), new Line(width), new Line(width)};
        }

        @Override
        public BufferedImage image() {
            return image;
        }

        @Override
        public void add(BufferedImage frame) {
            if (frame.getWidth() != width || frame.getHeight() != height) {
                throw new IllegalArgumentException("All frames must have identical dimensions; frame " + frames
                        + " was " + frame.getWidth() + "×" + frame.getHeight()
                        + " but expected " + width + "×" + height);
            }
            Line above = lines[0];
            Line current = lines[1];
            Line below = lines[2];
            current.load(frame, 0);
            if (height > 1) {
                below.load(frame, 1);
            }
            for (int y = 0; y < height; y++) {
                float[] north = y == 0 ? current.luminance : above.luminance;
                float[] south = y == height - 1 ? current.luminance : below.luminance;
                float[] middle = current.luminance;
                for (int x = 0; x < width; x++) {
                    // ImageJ extends boundary pixels and accumulates the kernel in double precision.
                    double sum = north[x];
                    sum += middle[Math.max(0, x - 1)];
                    sum -= 4 * middle[x];
                    sum += middle[Math.min(width - 1, x + 1)];
                    sum += south[x];
                    float response = Math.abs((float) sum);
                    int index = y * width + x;
                    if (frames == 0 || response > bestResponse[index]) {
                        bestResponse[index] = response;
                        if (packed != null) {
                            packed[index] = current.colors[x] & 0x00ff_ffff;
                        } else {
                            image.setRGB(x, y, current.colors[x]);
                        }
                    }
                }
                Line recycled = above;
                above = current;
                current = below;
                below = recycled;
                if (y + 2 < height) {
                    below.load(frame, y + 2);
                }
            }
            frames++;
        }
    }

    private static final class Line {
        private final int[] colors;
        private final float[] luminance;

        Line(int width) {
            colors = new int[width];
            luminance = new float[width];
        }

        void load(BufferedImage frame, int y) {
            frame.getRGB(0, y, colors.length, 1, colors, 0, colors.length);
            for (int x = 0; x < colors.length; x++) {
                int rgb = colors[x];
                int red = (rgb >>> 16) & 0xff;
                int green = (rgb >>> 8) & 0xff;
                int blue = rgb & 0xff;
                luminance[x] = 0.2126f * red + 0.7152f * green + 0.0722f * blue;
            }
        }
    }

    @Override
    public String name() {
        return "imagej-edf";
    }

    private ByteProcessor decode(byte[] data) {
        if (data == null || data.length == 0) return null;
        try {
            BufferedImage bi = ImageIO.read(new ByteArrayInputStream(data));
            return bi != null ? new ByteProcessor(bi) : null;
        } catch (IOException e) {
            log.warn("Could not decode frame: {}", e.getMessage());
            return null;
        }
    }
}
