package com.photographer.ptp.wpd;

import com.photographer.ptp.core.PtpException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WpdReadBufferTest {
    @Test void exactBoundaryRequiresAnEofProbeAndCannotAppendAnotherByte() {
        var buffer = new WpdReadBuffer(3);
        assertEquals(4, buffer.nextChunk(512));
        buffer.append(new byte[]{1,2,3},3,4);
        assertArrayEquals(new byte[]{1,2,3}, buffer.bytes());
        assertEquals(1, buffer.nextChunk(512));
        assertThrows(PtpException.class, () -> buffer.append(new byte[]{4},1,1));
    }
    @Test void rejectsInvalidChunkBeforeCopyOrPointerReinterpretation() {
        var buffer = new WpdReadBuffer(1024);
        assertThrows(PtpException.class, () -> WpdReadBuffer.checkNativeLength(-1,32));
        assertThrows(PtpException.class, () -> WpdReadBuffer.checkNativeLength(33,32));
        assertThrows(PtpException.class, () -> buffer.append(new byte[8],9,16));
        assertThrows(PtpException.class, () -> buffer.append(new byte[8],-1,16));
        assertEquals(0, buffer.bytes().length);
    }
}
