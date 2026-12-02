package com.photographer.focusstack.camera.preview;

import com.photographer.focusstack.common.camera.LiveViewFrame;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;

final class PreviewImage {

    private PreviewImage() {}

    static LiveViewFrame validate(LiveViewFrame frame) {
        if (frame == null || frame.data() == null || frame.data().length == 0) return null;
        if (frame.data().length > com.photographer.focusstack.camera.backend.LiveViewPayload.MAX_BYTES || !("image/png".equals(frame.contentType())
                || "image/jpeg".equals(frame.contentType()))) throw new IllegalArgumentException("Invalid preview");
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(frame.data()))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("Invalid preview");
            var reader = readers.next();
            try {
                if (!frame.contentType().equalsIgnoreCase("image/" + reader.getFormatName())) {
                    throw new IllegalArgumentException("Invalid preview media type");
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > 16_000_000) {
                    throw new IllegalArgumentException("Invalid preview dimensions");
                }
                return new LiveViewFrame(frame.data(), width, height, frame.timestamp(), frame.contentType());
            } finally {
                reader.dispose();
            }
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Invalid preview image");
        }
    }
}
