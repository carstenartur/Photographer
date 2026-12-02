package com.photographer.ptp.usb;

import com.photographer.ptp.core.PtpConstants;
import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.core.PtpException;
import org.junit.jupiter.api.Test;

import javax.usb.*;
import javax.usb.util.DefaultUsbIrp;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class UsbBoundedWriteTest {
    private static final PtpContainer COMMAND = PtpContainer.createCommand(0x9E41, 1);

    @Test
    void rejectsOversizeBeforeAnyUsbAccess() {
        var transport = new UsbPtpTransport(null);
        assertThrows(IllegalArgumentException.class, () ->
                transport.executeWithDataBounded(COMMAND, new byte[101], 100, deadline()));
    }

    @Test
    void failsAndClosesWhenBulkOutCompletesWithAShortWrite() {
        var device = new Device(false);
        var transport = device.transport();
        assertThrows(PtpException.class, () -> transport.executeWithDataBounded(COMMAND, new byte[] {1}, 100, deadline()));
        assertEquals(List.of(PtpConstants.CONTAINER_COMMAND, PtpConstants.CONTAINER_DATA), device.types);
        assertEquals(2, device.waits.size());
        assertTrue(device.waits.stream().allMatch(wait -> wait > 0 && wait <= 2000));
        assertEquals(0, device.aborted);
        assertFalse(transport.isOpen());
    }

    @Test
    void abortsPendingBulkOutWhenItDoesNotComplete() throws Exception {
        var device = new Device(true);
        var transport = device.transport();
        assertThrows(PtpException.class, () -> transport.executeWithDataBounded(COMMAND, new byte[] {1}, 100, deadline()));
        assertTrue(device.released.await(2, TimeUnit.SECONDS));
        assertEquals(List.of(PtpConstants.CONTAINER_COMMAND), device.types);
        assertEquals(1, device.aborted);
        assertFalse(transport.isOpen());
    }

    @Test
    void timeoutReturnsBeforeAbortAndRetainsTheClaimUntilCleanupCompletes() throws Exception {
        var device = new Device(true);
        device.unblockAbort = new CountDownLatch(1);
        var transport = device.transport();
        var exchange = new FutureTask<>(() ->
                assertThrows(PtpException.class, () -> transport.executeWithDataBounded(
                        COMMAND, new byte[] {1}, 100, deadline())));
        Thread.ofVirtual().start(exchange);
        try {
            assertTrue(device.aborting.await(2, TimeUnit.SECONDS));
            exchange.get(1, TimeUnit.SECONDS);
            assertFalse(transport.isOpen());
            assertThrows(PtpException.class, () -> transport.execute(COMMAND));
            assertThrows(PtpException.class, transport::open);
            transport.close();
            transport.close();
            assertEquals(0, device.releases);
            assertEquals(List.of(PtpConstants.CONTAINER_COMMAND), device.types);
        } finally {
            device.unblockAbort.countDown();
        }
        assertTrue(device.released.await(2, TimeUnit.SECONDS));
        transport.close();
        assertEquals(1, device.aborted);
        assertEquals(1, device.releases);
    }

    @Test
    void failedClaimDoesNotReleaseAnotherOwnersInterface() {
        var device = new Device(false);
        device.failClaim = true;
        try (var transport = device.createTransport()) {
            assertThrows(PtpException.class, transport::open);
        }
        assertEquals(0, device.releases);
    }

    @Test
    void partialOpenReleasesTheClaimItAcquiredOnce() {
        var device = new Device(false);
        device.missingInput = true;
        try (var transport = device.createTransport()) {
            assertThrows(PtpException.class, transport::open);
            assertEquals(1, device.releases);
        }
        assertEquals(1, device.releases);
    }

    private static long deadline() {
        return System.nanoTime() + Duration.ofSeconds(2).toNanos();
    }

    private static final class Device {
        final List<Integer> types = new ArrayList<>();
        final List<Long> waits = new ArrayList<>();
        final boolean doesNotComplete;
        final CountDownLatch aborting = new CountDownLatch(1);
        final CountDownLatch released = new CountDownLatch(1);
        CountDownLatch unblockAbort = new CountDownLatch(0);
        boolean failClaim;
        boolean missingInput;
        int aborted;
        volatile int releases;

        Device(boolean doesNotComplete) {
            this.doesNotComplete = doesNotComplete;
        }

        UsbPtpTransport transport() {
            var transport = createTransport();
            transport.open();
            return transport;
        }

        UsbPtpTransport createTransport() {
            UsbPipe out = stub(UsbPipe.class, (method, args) -> switch (method) {
                case "isOpen" -> true;
                case "createUsbIrp" -> new DefaultUsbIrp() {
                    @Override public void waitUntilComplete(long timeout) { waits.add(timeout); }
                };
                case "asyncSubmit" -> {
                    var irp = (UsbIrp) args[0];
                    int type = PtpContainer.parse(irp.getData()).type();
                    types.add(type);
                    if (!doesNotComplete) {
                        irp.setActualLength(irp.getLength() - (type == PtpConstants.CONTAINER_DATA ? 1 : 0));
                        irp.complete();
                    }
                    yield null;
                }
                case "abortAllSubmissions" -> {
                    aborted++;
                    aborting.countDown();
                    try {
                        assertTrue(unblockAbort.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        throw new AssertionError(interrupted);
                    }
                    yield null;
                }
                default -> throw new AssertionError(method);
            });
            var endpoints = List.of(endpoint(UsbConst.ENDPOINT_DIRECTION_OUT, out),
                    endpoint(UsbConst.ENDPOINT_DIRECTION_IN, null));
            var descriptor = stub(UsbInterfaceDescriptor.class, (method, args) -> switch (method) {
                case "bInterfaceClass" -> UsbConstants.INTERFACE_CLASS_STILL_IMAGE;
                case "bInterfaceSubClass" -> UsbConstants.INTERFACE_SUBCLASS_PTP;
                default -> throw new AssertionError(method);
            });
            var iface = stub(UsbInterface.class, (method, args) -> switch (method) {
                case "getUsbInterfaceDescriptor" -> descriptor;
                case "getUsbEndpoints" -> missingInput ? endpoints.subList(0, 1) : endpoints;
                case "claim" -> {
                    if (failClaim) throw new UsbClaimException("Already claimed");
                    yield null;
                }
                case "release" -> { releases++; released.countDown(); yield null; }
                default -> throw new AssertionError(method);
            });
            var config = stub(UsbConfiguration.class, (method, args) -> switch (method) {
                case "getUsbInterfaces" -> List.of(iface);
                default -> throw new AssertionError(method);
            });
            var device = stub(UsbDevice.class, (method, args) -> switch (method) {
                case "getActiveUsbConfiguration" -> config;
                case "toString" -> "USB test device";
                default -> throw new AssertionError(method);
            });
            return new UsbPtpTransport(device);
        }

        private static UsbEndpoint endpoint(byte direction, UsbPipe pipe) {
            return stub(UsbEndpoint.class, (method, args) -> switch (method) {
                case "getDirection" -> direction;
                case "getType" -> UsbConst.ENDPOINT_TYPE_BULK;
                case "getUsbPipe" -> {
                    assertNotNull(pipe, "Invalid bulk-out should prevent a subsequent bulk-in");
                    yield pipe;
                }
                default -> throw new AssertionError(method);
            });
        }

        private static <T> T stub(Class<T> type, Stub invoke) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                    (proxy, method, args) -> invoke.call(method.getName(), args)));
        }

        private interface Stub {
            Object call(String method, Object[] args) throws UsbException;
        }
    }
}
