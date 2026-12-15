package com.photographer.focusstack.ai.local;

import org.junit.jupiter.api.Test;
import java.awt.image.BufferedImage;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class YuNetTest {
    @Test
    void pinnedWeightsAreAvailableOffline() throws Exception {
        try (var weights = YuNet.class.getResourceAsStream("face_detection_yunet_2023mar.onnx")) {
            assertNotNull(weights);
            assertEquals("8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(weights.readAllBytes())));
        }
        assertNotNull(YuNet.class.getResource("YUNET-LICENSE"));
        try (var detector = new YuNet()) {
            assertTrue(detector.detect(new BufferedImage(480, 640, BufferedImage.TYPE_INT_RGB)).isEmpty());
        }
    }
}
