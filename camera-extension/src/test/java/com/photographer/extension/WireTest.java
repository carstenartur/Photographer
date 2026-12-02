package com.photographer.extension;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class WireTest {
    private static final HexFormat HEX = HexFormat.of();
    // Independent Python hashlib/hmac vector using key 000102...1f.
    private static final byte[] KEY = HEX.parseHex(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
    private static final byte[] STATUS = HEX.parseHex(
            "5043453101000007000000010000000044bd1ba5d99f6852bbddc6254396273ad4e413dcc9b80d2911986a52fb58befa");

    @Test
    void emitsAnIndependentlyComputedAuthenticatedStatusFrame() {
        assertArrayEquals(STATUS, Wire.encode(false, 7, 1, new byte[0], KEY));
    }

    @Test
    void rejectsAReflectedRequestEvenWithAValidTag() {
        assertThrows(IOException.class, () -> Wire.decode(STATUS, true, 7, 1, KEY));
    }

    @Test
    void rejectsAWrongSequenceEvenWithAValidTag() {
        assertThrows(IOException.class, () -> Wire.decode(STATUS, false, 7, 2, KEY));
    }

    @Test
    void rejectsAChangedTag() {
        byte[] changed = STATUS.clone();
        changed[changed.length - 1] ^= 1;
        assertThrows(IOException.class, () -> Wire.decode(changed, false, 7, 1, KEY));
    }

    @Test
    void rejectsUnsignedOversizeLengthInHeader() {
        byte[] changed = STATUS.clone();
        changed[12] = (byte) 0x80;
        assertThrows(IOException.class, () -> Wire.frameLength(changed, false));
    }
}
