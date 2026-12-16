package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.ai.local.YuNet;
import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.camera.Operation;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

/** Compare like-for-like previews before either series. No test pixels are fused or stored here. */
record PortraitPreview(double x, double y, double span, double roll, double yaw, double level) {
    static PortraitPreview inspect(CameraBackend camera) {
        if (!camera.supports(Operation.LIVE_VIEW)) return null;
        try {
            var frame = camera.getLiveView();
            if (frame == null || frame.data() == null || frame.data().length > 16 * 1024 * 1024) throw unavailable();
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(frame.data()))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw unavailable();
                var reader = readers.next();
                try {
                    reader.setInput(input);
                    if ((long) reader.getWidth(0) * reader.getHeight(0) > 8_000_000L) throw unavailable();
                    return measure(reader.read(0));
                } finally { reader.dispose(); }
            }
        } catch (IOException failure) {
            throw unavailable();
        } finally { camera.stopLiveView(); }
    }

    private static PortraitPreview measure(BufferedImage image) throws IOException {
        try (var detector = new YuNet()) {
            var faces = detector.detect(image);
            if (faces.size() != 1) throw unavailable();
            var face = faces.getFirst();
            double dx = face.right().x() - face.left().x();
            double dy = face.right().y() - face.left().y();
            double span = Math.hypot(dx, dy);
            double x = (face.left().x() + face.right().x()) / 2;
            double y = (face.left().y() + face.right().y()) / 2;
            if (!(span > 10 && x > span / 2 && x + span / 2 < image.getWidth()
                    && y > 0 && y + span * .6 < image.getHeight())) throw unavailable();
            long sum = 0;
            for (int j = 0; j < 20; j++) {
                for (int i = 0; i < 20; i++) {
                    int c = image.getRGB((int) (x + (i - 10) * span / 20), (int) (y + span * j / 35));
                    sum += (54 * (c >> 16 & 255) + 183 * (c >> 8 & 255) + 19 * (c & 255)) >> 8;
                }
            }
            return new PortraitPreview(x / image.getWidth(), y / image.getHeight(), span / image.getWidth(),
                    Math.atan2(dy, dx), (face.nose().x() - x) / span, sum / 400.);
        }
    }

    static boolean compatible(PortraitPreview a, PortraitPreview b) {
        if (a == null || b == null) return a == b;
        return Math.abs(a.x - b.x) < .20 * a.span && Math.abs(a.y - b.y) < .25 * a.span
                && Math.abs(b.span / a.span - 1) < .08 && Math.abs(a.roll - b.roll) < .12
                && Math.abs(a.yaw - b.yaw) < .12 && Math.abs(a.level - b.level) < 24;
    }

    private static PortraitSequence.Stopped unavailable() {
        return new PortraitSequence.Stopped("PORTRAIT_PREVIEW_UNUSABLE");
    }
}
