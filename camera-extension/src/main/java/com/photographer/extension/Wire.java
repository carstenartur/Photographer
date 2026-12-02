package com.photographer.extension;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.regex.Pattern;

final class Wire {
    static final int HEADER_BYTES = 16;
    static final int TAG_BYTES = 32;
    static final int MAX_PAYLOAD_BYTES = 4096;
    static final int MIN_FRAME_BYTES = HEADER_BYTES + TAG_BYTES;
    static final int MAX_FRAME_BYTES = MIN_FRAME_BYTES + MAX_PAYLOAD_BYTES;
    static final int MAX_IMAGE_BYTES = 1_048_576;
    static final int MAX_CHUNK_BYTES = 1024;
    static final int ABI = 1;
    private static final int FRAME_MAGIC = 0x50434531;
    private static final byte[] SESSION_LABEL = "PhotographerExtension/v1/session".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9._-]+");

    private Wire() {}

    static byte[] encode(boolean response, int operation, int sequence, byte[] payload, byte[] key) {
        if (payload.length > MAX_PAYLOAD_BYTES || operation < 0 || operation > 0xFFFF) {
            throw new IllegalArgumentException("Invalid extension frame");
        }
        byte[] frame = new byte[MIN_FRAME_BYTES + payload.length];
        ByteBuffer.wrap(frame)
                .putInt(FRAME_MAGIC).put((byte) 1).put((byte) (response ? 1 : 0))
                .putShort((short) operation).putInt(sequence).putInt(payload.length).put(payload);
        int signedBytes = HEADER_BYTES + payload.length;
        byte[] tag = hmac(key, frame, signedBytes);
        System.arraycopy(tag, 0, frame, signedBytes, TAG_BYTES);
        return frame;
    }

    /** Validates the fixed header before the caller allocates the body. */
    static int frameLength(byte[] header, boolean response) throws IOException {
        if (header.length < HEADER_BYTES) throw new IOException("Truncated extension frame header");
        var fields = ByteBuffer.wrap(header);
        if (fields.getInt() != FRAME_MAGIC || fields.get() != 1
                || fields.get() != (response ? 1 : 0)) {
            throw new IOException("Invalid extension frame magic, version or direction");
        }
        int payloadLength = fields.getInt(12);
        if (payloadLength < 0 || payloadLength > MAX_PAYLOAD_BYTES) {
            throw new IOException("Extension frame payload exceeds the limit");
        }
        return MIN_FRAME_BYTES + payloadLength;
    }

    static void checkFrame(byte[] frame, boolean response) throws IOException {
        if (frameLength(frame, response) != frame.length) {
            throw new IOException("Extension frame length does not match the header");
        }
    }

    static byte[] decode(byte[] frame, boolean response, int operation, int sequence, byte[] key) throws IOException {
        checkFrame(frame, response);
        var header = ByteBuffer.wrap(frame);
        if (Short.toUnsignedInt(header.getShort(6)) != operation || header.getInt(8) != sequence) {
            throw new IOException("Extension response operation or sequence does not match the request");
        }
        int signedBytes = frame.length - TAG_BYTES;
        if (!MessageDigest.isEqual(hmac(key, frame, signedBytes),
                Arrays.copyOfRange(frame, signedBytes, frame.length))) {
            throw new IOException("Extension frame authentication failed");
        }
        return Arrays.copyOfRange(frame, HEADER_BYTES, signedBytes);
    }

    static byte[] sessionKey(byte[] provisionedKey, byte[] clientNonce, byte[] serverNonce) {
        byte[] input = ByteBuffer.allocate(SESSION_LABEL.length + 2 * TAG_BYTES)
                .put(SESSION_LABEL).put(clientNonce).put(serverNonce).array();
        return hmac(provisionedKey, input, input.length);
    }

    static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("JCA SHA-256 unavailable", unavailable);
        }
    }

    private static byte[] hmac(byte[] key, byte[] input, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(input, 0, length);
            return mac.doFinal();
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("JCA HmacSHA256 unavailable", unavailable);
        }
    }

    static void requireIdentifier(String value, int width, String name) {
        if (value == null || value.length() >= width || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid " + name + " identity");
        }
    }

    static void putIdentifier(ByteBuffer destination, String value, int width) {
        int end = destination.position() + width;
        destination.put(value.getBytes(StandardCharsets.US_ASCII)).position(end);
    }

    static String readIdentifier(ByteBuffer source, int width, String name, boolean optional) throws IOException {
        byte[] bytes = new byte[width];
        source.get(bytes);
        int end = 0;
        while (end < width && bytes[end] != 0) end++;
        if (end == width) throw new IOException("Unterminated " + name + " identity");
        for (int i = end + 1; i < width; i++) {
            if (bytes[i] != 0) throw new IOException("Nonzero padding in " + name + " identity");
        }
        if (end == 0 && optional) return "";
        String value = new String(bytes, 0, end, StandardCharsets.US_ASCII);
        if (!IDENTIFIER.matcher(value).matches()) throw new IOException("Invalid " + name + " identity");
        return value;
    }
}
