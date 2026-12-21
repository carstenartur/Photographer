package com.photographer.ptp.session;

import com.photographer.ptp.canon.CanonConstants;
import com.photographer.ptp.canon.CanonEventParser.CanonEvent;
import com.photographer.ptp.mock.MockPtpTransport;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CalibrationIsoTest {
    @Test void onlyCompleteIsoEnumerationsUpdateTheCache() {
        var loop = new EventLoop(new PtpSession(new MockPtpTransport()));
        var payload = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(CanonConstants.DPC_EOS_ISO).putInt(3).putInt(2).putInt(0x48).putInt(0x50);
        loop.cacheIsoChoices(new CanonEvent(0xC18A, payload.array()));
        assertEquals(List.of(0x48, 0x50), loop.isoCodes());
        loop.cacheIsoChoices(new CanonEvent(0xC18A, payload.putInt(8, 3).putInt(12, 0).array()));
        assertEquals(List.of(0x48, 0x50), loop.isoCodes());
    }
}
