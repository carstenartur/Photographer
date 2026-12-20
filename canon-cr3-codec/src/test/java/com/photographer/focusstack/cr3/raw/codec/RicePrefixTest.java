package com.photographer.focusstack.cr3.raw.codec;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RicePrefixTest {
    @Test
    void allPrefixesMatchTheBoundedReader() throws Exception {
        for (int k = 0; k < 16; k++) {
            for (int prefix = 0; prefix < 256; prefix++) {
                int entry = CrxEntropyState.prefix(k, (long) prefix << 56);
                int length = Integer.numberOfLeadingZeros(prefix) - 24 + 1 + k;
                if (length > 8) {
                    assertEquals(0, entry);
                } else {
                    var reader = new BitReader(new byte[]{(byte) prefix});
                    assertEquals(reader.readRice(k, 41, 21), entry >>> 4);
                    assertEquals(length, entry & 15);
                }
            }
        }
    }
}
