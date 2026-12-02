package com.photographer.extension;

import com.photographer.ptp.core.PtpConstants;
import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.session.PtpSession;
import com.photographer.ptp.usb.PtpTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UsbFrameTransportTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);
    private static final String DESCRIPTOR = "PhotographerExtension/1;send=9E41;receive=9E42";
    private static final byte[] REQUEST = Wire.encode(false, 7, 1, new byte[0], new byte[32]);
    private static final byte[] REPLY = Wire.encode(true, 7, 1, new byte[0], new byte[32]);

    @Test
    void stockDescriptionsNeverCauseCustomTransactions() {
        var device = new Device("Canon EOS", true, 0x9E41, 0x9E42);
        assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
        assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
    }

    @Test
    void missingAdvertisedOperationNeverCausesCustomTransactions() {
        var device = new Device(DESCRIPTOR, true, 0x9E41);
        assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
        assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
    }

    @Test
    void duplicateTokensNeverCauseCustomTransactions() {
        var device = new Device(DESCRIPTOR + " " + DESCRIPTOR, true, 0x9E41, 0x9E42);
        assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
        assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
    }

    @Test
    void rejectsEmbeddedAndNoncanonicalTokens() {
        for (String invalid : List.of("prefix" + DESCRIPTOR, DESCRIPTOR + "suffix",
                DESCRIPTOR.replace("9E42", "9e42"), DESCRIPTOR.replace("9E42", "9E41"),
                DESCRIPTOR.replace("9E42", "1001"))) {
            var device = new Device(invalid, true, 0x9E41, 0x9E42, 0x1001);
            assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
            assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0x8FFF, 0xA001, 0xB001, 0xC001, 0xF001})
    void rejectsAdvertisedValuesOutsideTheVendorOperationRange(int invalid) {
        String invalidHex = "%04X".formatted(invalid);
        for (String descriptor : List.of(DESCRIPTOR.replace("9E41", invalidHex),
                DESCRIPTOR.replace("9E42", invalidHex))) {
            var device = new Device(descriptor, true, 0x9E41, 0x9E42, invalid);
            assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
            assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
        }
    }

    @Test
    void requiresTheVendorStringTerminatorBeforeCustomTransactions() {
        var device = new Device(DESCRIPTOR, true, 0x9E41, 0x9E42);
        device.info[9 + 2 * DESCRIPTOR.length()] = 'x';
        assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
        assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
    }

    @Test
    void rejectsATokenAfterAnEmbeddedVendorStringTerminator() {
        var device = new Device("Canon" + (char) 0 + " " + DESCRIPTOR, true, 0x9E41, 0x9E42);
        assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
        assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
    }

    @Test
    void rejectsOperationCountLargerThanTheDeviceInfoBeforeCustomTransactions() {
        var device = new Device(DESCRIPTOR, true, 0x9E41, 0x9E42);
        int operationsOffset = 11 + 2 * (DESCRIPTOR.length() + 1);
        ByteBuffer.wrap(device.info).order(ByteOrder.LITTLE_ENDIAN).putInt(operationsOffset, Integer.MAX_VALUE);
        assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
        assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO), device.operations);
    }

    @Test
    void advertisedOperationsRequireDeadlineAwareIo() {
        var device = new Device(DESCRIPTOR, false, 0x9E41, 0x9E42);
        assertThrows(IOException.class, () -> UsbFrameTransport.open(device.session(), TIMEOUT));
        assertTrue(device.operations.isEmpty());
    }

    @Test
    void advertisedDeviceUsesOnlyTheBoundedAdvertisedPair() throws IOException {
        var device = new Device("Canon " + DESCRIPTOR + "\tother-extension", true, 0x9E41, 0x9E42);
        try (var transport = UsbFrameTransport.open(device.session(), TIMEOUT)) {
            assertArrayEquals(REPLY, transport.exchange(REQUEST));
        }
        assertEquals(List.of(PtpConstants.OP_GET_DEVICE_INFO, 0x9E41, 0x9E42,
                PtpConstants.OP_CLOSE_SESSION), device.operations);
    }

    private static final class Device implements PtpTransport {
        private final byte[] info;
        private final boolean bounded;
        private final List<Integer> operations = new ArrayList<>();
        private long sendDeadline;

        Device(String descriptor, boolean bounded, int... opcodes) {
            var fields = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
            fields.putShort((short) 100).putInt(0).putShort((short) 0);
            fields.put((byte) (descriptor.length() + 1));
            descriptor.chars().forEach(character -> fields.putChar((char) character));
            fields.putChar('\0').putShort((short) 0).putInt(opcodes.length);
            for (int opcode : opcodes) fields.putShort((short) opcode);
            fields.put(new byte[20]); // four remaining arrays and four empty PTP strings
            this.info = java.util.Arrays.copyOf(fields.array(), fields.position());
            this.bounded = bounded;
        }

        PtpSession session() {
            var session = new PtpSession(this);
            session.open();
            return session;
        }

        @Override public boolean supportsDeadlineIo() { return bounded; }

        @Override public PtpContainer executeBounded(PtpContainer request, long deadlineNanos) {
            operations.add(request.code());
            return PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId());
        }

        @Override public PtpContainer executeWithDataBounded(PtpContainer request, byte[] data,
                                                             int maxPayload, long deadlineNanos) {
            operations.add(request.code());
            assertEquals(4144, maxPayload);
            assertArrayEquals(REQUEST, data);
            sendDeadline = deadlineNanos;
            return PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId());
        }

        @Override public DataResponse executeReceiveBounded(PtpContainer request, int maxPayload, long deadlineNanos) {
            operations.add(request.code());
            assertTrue(deadlineNanos - System.nanoTime() > 0);
            byte[] data = info;
            if (request.code() != PtpConstants.OP_GET_DEVICE_INFO) {
                assertEquals(4144, maxPayload);
                assertEquals(sendDeadline, deadlineNanos);
                data = REPLY;
            }
            return new DataResponse(data, PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId()));
        }

        @Override public PtpContainer execute(PtpContainer request) {
            assertEquals(PtpConstants.OP_OPEN_SESSION, request.code());
            return PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId());
        }

        @Override public DataResponse executeReceiveData(PtpContainer request) {
            throw new AssertionError("Unbounded read");
        }

        @Override public PtpContainer executeWithData(PtpContainer request, byte[] data) {
            throw new AssertionError("Unbounded write");
        }

        @Override public PtpContainer readEvent(long timeoutMs) { throw new AssertionError(); }
        @Override public void open() {}
        @Override public boolean isOpen() { return true; }
        @Override public void close() {}
    }
}
