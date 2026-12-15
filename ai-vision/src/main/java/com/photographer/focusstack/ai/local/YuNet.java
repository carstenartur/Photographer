package com.photographer.focusstack.ai.local;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Local five-point landmark detector. No identity embeddings or network calls. */
public final class YuNet implements AutoCloseable {
    private static final String MODEL = "face_detection_yunet_2023mar.onnx";
    private static final int SIZE = 640;
    private static final int PLANE = SIZE * SIZE;
    private final OrtEnvironment environment;
    private final OrtSession session;

    public record Point(double x, double y) {}
    public record Face(double confidence, Point left, Point right, Point nose, Point mouthLeft, Point mouthRight) {}

    public YuNet() throws IOException {
        try (var model = YuNet.class.getResourceAsStream(MODEL);
             var options = new OrtSession.SessionOptions()) {
            if (model == null) throw new IOException("Missing local YuNet weights");
            environment = OrtEnvironment.getEnvironment();
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            session = environment.createSession(model.readAllBytes(), options);
        } catch (OrtException | LinkageError failure) {
            throw new IOException("Local ONNX face detection unavailable", failure);
        }
    }

    /** Keep even small secondary detections so that group shots cannot quietly become portraits. */
    public List<Face> detect(BufferedImage image) throws IOException {
        double scale = 448.0 / Math.max(image.getWidth(), image.getHeight());
        int w = (int) Math.round(scale * image.getWidth()), h = (int) Math.round(scale * image.getHeight());
        int left = (SIZE - w) / 2, top = (SIZE - h) / 2;
        var thumbnail = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        var graphics = thumbnail.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, left, top, w, h, null);
        } finally {
            graphics.dispose();
        }
        float[] bgr = new float[3 * PLANE];
        for (int y = top; y < top + h; y++) {
            for (int x = left; x < left + w; x++) {
                int rgb = thumbnail.getRGB(x, y), i = y * SIZE + x;
                bgr[i] = rgb & 255;
                bgr[PLANE + i] = (rgb >> 8) & 255;
                bgr[2 * PLANE + i] = (rgb >> 16) & 255;
            }
        }
        var proposals = new ArrayList<Face>();
        try (var input = OnnxTensor.createTensor(environment, FloatBuffer.wrap(bgr), new long[]{1, 3, SIZE, SIZE});
             var result = session.run(Map.of("input", input))) {
            for (int stride : new int[]{8, 16, 32}) {
                var cls = values(result, "cls_" + stride);
                var obj = values(result, "obj_" + stride);
                var points = values(result, "kps_" + stride);
                int cols = SIZE / stride;
                for (int i = 0; i < cols * cols; i++) {
                    double score = Math.sqrt(cls.get(i) * obj.get(i));
                    if (!(score >= .75)) continue;
                    Point[] p = new Point[5];
                    for (int j = 0; j < p.length; j++) {
                        int k = i * 10 + 2 * j;
                        p[j] = new Point(((i % cols + points.get(k)) * stride - left) / scale,
                                ((i / cols + points.get(k + 1)) * stride - top) / scale);
                    }
                    proposals.add(new Face(score, p[0], p[1], p[2], p[3], p[4]));
                }
            }
        } catch (OrtException failure) {
            throw new IOException("Local face detection failed", failure);
        }
        proposals.sort(Comparator.comparingDouble(Face::confidence).reversed());
        var distinct = new ArrayList<Face>();
        for (var candidate : proposals) {
            if (distinct.stream().noneMatch(f -> sameLocation(f, candidate))) distinct.add(candidate);
        }
        return List.copyOf(distinct);
    }

    private static boolean sameLocation(Face a, Face b) {
        return Math.hypot(a.nose.x - b.nose.x, a.nose.y - b.nose.y)
                < .7 * Math.max(a.right.x - a.left.x, b.right.x - b.left.x);
    }

    private static FloatBuffer values(OrtSession.Result result, String name) {
        return ((OnnxTensor) result.get(name).orElseThrow()).getFloatBuffer();
    }

    @Override public void close() throws IOException {
        try {
            session.close();
        } catch (OrtException failure) {
            throw new IOException("Closing local face detector failed", failure);
        }
    }
}
