package com.photographer.ptp.session;

import com.photographer.ptp.core.*;
import com.photographer.ptp.usb.PtpTransport;
import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static org.junit.jupiter.api.Assertions.*;
import com.photographer.ptp.mock.MockPtpTransport;

class PtpOriginalReaderTest {
    @Test void refusesUnboundedTransportBeforeSendingAnyCommand() {
        var session = new PtpSession(new MockPtpTransport());
        assertThrows(UnsupportedOperationException.class, () -> new PtpOriginalReader(session, null));
    }

    @Test void preservesStorageAndObjectIdentityAndRequestsOnlyRemainingBytes() {
        int[] ops = {0x1004, 0x1007, 0x1008, 0x101b};
        PtpDeviceInfo device = new PtpDeviceInfo(0,0,0,"",0,ops,null,null,null,null,"","","","");
        var t = new MockPtpTransport() {
            @Override public boolean supportsBoundedReceive() { return true; }
            @Override public DataResponse executeReceiveBounded(PtpContainer request, int limit) {
                byte[] data = switch (request.code()) {
                    case PtpConstants.OP_GET_STORAGE_IDS -> ints(1, 23);
                    case PtpConstants.OP_GET_OBJECT_HANDLES -> ints(1, 55);
                    case PtpConstants.OP_GET_OBJECT_INFO -> {
                        var b = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);
                        b.putInt(23).putShort((short) 0x3801).putShort((short) 0).putInt(5);
                        b.position(38); b.putInt(77); b.position(52);
                        String name = "test.CR3";
                        b.put((byte)(name.length() + 1));
                        for (char c : name.toCharArray()) b.putChar(c);
                        b.putChar((char)0).put((byte)0).put((byte)0);
                        yield java.util.Arrays.copyOf(b.array(), b.position());
                    }
                    case PtpConstants.OP_GET_PARTIAL_OBJECT -> {
                        assertArrayEquals(new int[]{55, 3, 2}, request.getParams());
                        assertEquals(2, limit);
                        yield new byte[]{8, 9};
                    }
                    default -> throw new AssertionError(request);
                };
                return new PtpTransport.DataResponse(data,
                        PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId(), data.length));
            }
        };
        var reader = new PtpOriginalReader(new PtpSession(t), device);
        var item = reader.listOriginals().items().getFirst();
        assertEquals("23", item.card());
        assertEquals("77", item.folder());
        assertEquals(item, reader.inspectOriginal(item));
        var chunk = reader.readOriginal(item, 3, 20);
        assertTrue(chunk.complete());
        assertArrayEquals(new byte[]{8, 9}, chunk.bytes());
    }

    private static byte[] ints(int... values) {
        var b = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) b.putInt(value);
        return b.array();
    }
}
