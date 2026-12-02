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
                        yield objectInfo(23, "test.CR3");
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

    @Test void resumesTheHandleSnapshotAcrossStorageWithoutRepeatingMetadataReads() {
        var handleLists = new java.util.ArrayList<Integer>();
        var inspected = new java.util.ArrayList<Integer>();
        var device = new PtpDeviceInfo(0,0,0,"",0,new int[]{0x1004,0x1007,0x1008,0x101b},
                null,null,null,null,"","","","");
        var transport = new MockPtpTransport() {
            @Override public DataResponse executeReceiveBounded(PtpContainer request, int limit) {
                int param = request.getParam1();
                byte[] data = switch (request.code()) {
                    case PtpConstants.OP_GET_STORAGE_IDS -> ints(2, 10, 20);
                    case PtpConstants.OP_GET_OBJECT_HANDLES -> {
                        handleLists.add(param);
                        if (param == 20) yield ints(1, 258);
                        var ids = java.util.stream.IntStream.rangeClosed(0,257).toArray();
                        ids[0] = 257;
                        yield ints(ids);
                    }
                    case PtpConstants.OP_GET_OBJECT_INFO -> {
                        inspected.add(param);
                        yield objectInfo(param == 258 ? 20 : 10, param + ".CR3");
                    }
                    default -> throw new AssertionError(request);
                };
                return new DataResponse(data, PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId()));
            }
        };
        var reader = new PtpOriginalReader(new PtpSession(transport), device);
        var first = reader.listOriginals();
        assertEquals(256, first.items().size());
        var next = reader.listOriginals(first.next());
        assertEquals(java.util.List.of("257.CR3","258.CR3"), next.items().stream().map(i -> i.name()).toList());
        assertNull(next.next());
        assertEquals(java.util.List.of(10,20), handleLists);
        assertEquals(java.util.stream.IntStream.rangeClosed(1,258).boxed().toList(), inspected);
    }

    @Test void boundedOriginalReadWaitsForInFlightEventTransaction() throws Exception {
        var polling = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var starting = new java.util.concurrent.CountDownLatch(1);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var transport = new MockPtpTransport() {
            @Override public DataResponse executeReceiveData(PtpContainer request) {
                if (request.code() == com.photographer.ptp.canon.CanonConstants.OC_EOS_GET_EVENT) {
                    polling.countDown();
                    try { release.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                }
                return super.executeReceiveData(request);
            }
            @Override public DataResponse executeReceiveBounded(PtpContainer request, int limit) {
                entered.countDown();
                assertEquals(PtpConstants.OP_GET_STORAGE_IDS, request.code());
                return new DataResponse(ints(0), PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId()));
            }
        };
        var device = new PtpDeviceInfo(0,0,0,"",0,new int[]{0x1004,0x1007,0x1008,0x101b},
                null,null,null,null,"","","","");
        transport.open();
        var session = new PtpSession(transport);
        var reader = new PtpOriginalReader(session, device);
        var loop = new EventLoop(session);
        loop.setCanonMode(true);
        loop.start();
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                assertTrue(polling.await(2, java.util.concurrent.TimeUnit.SECONDS));
                var result = workers.submit(() -> { starting.countDown(); return reader.listOriginals(); });
                assertTrue(starting.await(2, java.util.concurrent.TimeUnit.SECONDS));
                assertFalse(entered.await(150, java.util.concurrent.TimeUnit.MILLISECONDS));
                release.countDown();
                assertTrue(result.get(2, java.util.concurrent.TimeUnit.SECONDS).items().isEmpty());
            } finally {
                release.countDown();
                loop.stop();
                transport.close();
            }
        }
    }

    private static byte[] objectInfo(int storage, String name) {
        var buffer = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(storage).putShort((short) 0x3801).putShort((short) 0).putInt(5);
        buffer.position(38);
        buffer.putInt(77);
        buffer.position(52);
        buffer.put((byte)(name.length() + 1));
        for (char c : name.toCharArray()) buffer.putChar(c);
        buffer.putChar((char)0).put((byte)0).put((byte)0);
        return java.util.Arrays.copyOf(buffer.array(), buffer.position());
    }

    private static byte[] ints(int... values) {
        var b = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) b.putInt(value);
        return b.array();
    }
}
