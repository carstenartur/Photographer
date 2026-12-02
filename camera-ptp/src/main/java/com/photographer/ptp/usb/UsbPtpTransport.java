package com.photographer.ptp.usb;

import com.photographer.focusstack.common.camera.CapturePayload;

import com.photographer.ptp.core.PtpConstants;
import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.core.PtpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.usb.*;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * USB transport implementation for PTP using usb4java (javax.usb API).
 * Communicates with PTP/Still Image Class devices via bulk and interrupt endpoints.
 *
 * <p>This implementation requires a USB camera to be physically connected.
 * For testing without hardware, use {@code MockPtpTransport} instead.</p>
 */
public class UsbPtpTransport implements PtpTransport {
    private static final Logger log = LoggerFactory.getLogger(UsbPtpTransport.class);

    private final UsbDevice device;
    private UsbInterface usbInterface;
    private UsbEndpoint bulkIn;
    private UsbEndpoint bulkOut;
    private UsbEndpoint interruptIn;
    private volatile boolean open;
    private boolean quarantined;

    public UsbPtpTransport(UsbDevice device) {
        this.device = device;
    }

    @Override
    public synchronized void open() throws PtpException {
        if (open || quarantined) throw new PtpException("USB transport cannot be opened in its current state");
        try {
            UsbConfiguration config = device.getActiveUsbConfiguration();
            if (config == null) {
                throw new PtpException("No active USB configuration on device "
                        + "(device may need to be configured first)");
            }
            UsbInterface candidate = findPtpInterface(config);
            candidate.claim(usbIface -> true);
            usbInterface = candidate;

            bulkIn = null;
            bulkOut = null;
            interruptIn = null;
            for (UsbEndpoint endpoint : (List<UsbEndpoint>) candidate.getUsbEndpoints()) {
                byte direction = endpoint.getDirection();
                byte type = endpoint.getType();
                if (type == UsbConst.ENDPOINT_TYPE_BULK && direction == UsbConst.ENDPOINT_DIRECTION_IN) {
                    bulkIn = endpoint;
                } else if (type == UsbConst.ENDPOINT_TYPE_BULK && direction == UsbConst.ENDPOINT_DIRECTION_OUT) {
                    bulkOut = endpoint;
                } else if (type == UsbConst.ENDPOINT_TYPE_INTERRUPT && direction == UsbConst.ENDPOINT_DIRECTION_IN) {
                    interruptIn = endpoint;
                }
            }

            if (bulkIn == null || bulkOut == null) {
                throw new PtpException("Required USB endpoints not found on PTP interface");
            }

            open = true;
            log.info("USB PTP transport opened for device: {}", device);
        } catch (UsbException | UsbDisconnectedException | UsbNotActiveException e) {
            close();
            throw new PtpException("Failed to open USB PTP transport", e);
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    @Override
    public PtpContainer execute(PtpContainer request) throws PtpException {
        checkOpen();
        sendContainer(request);
        return receiveContainer(bulkIn);
    }

    @Override
    public PtpContainer executeWithData(PtpContainer request, byte[] data) throws PtpException {
        checkOpen();
        sendContainer(request);

        // Send data phase
        PtpContainer dataContainer = PtpContainer.create(
                PtpConstants.CONTAINER_DATA, request.code(), request.transactionId(), data);
        sendContainer(dataContainer);

        return receiveContainer(bulkIn);
    }

    @Override
    public DataResponse executeReceiveData(PtpContainer request) throws PtpException {
        checkOpen();
        sendContainer(request);

        // Receive first container — may be DATA or RESPONSE (on error)
        PtpContainer firstContainer = receiveContainer(bulkIn);
        if (firstContainer.type() == PtpConstants.CONTAINER_RESPONSE) {
            // Error: camera returned response without data phase
            return new DataResponse(new byte[0], firstContainer);
        }
        byte[] data = firstContainer.payload();

        // Receive response
        PtpContainer response = receiveContainer(bulkIn);
        return new DataResponse(data, response);
    }

    @Override
    public boolean supportsBoundedReceive() { return true; }

    @Override
    public boolean supportsDeadlineIo() { return true; }

    @Override
    public PtpContainer executeBounded(PtpContainer request, long deadlineNanos) {
        return executeBounded(request, null, deadlineNanos);
    }

    @Override
    public PtpContainer executeWithDataBounded(PtpContainer request, byte[] data, int maxPayload, long deadlineNanos) {
        if (maxPayload < 1 || data.length < 1 || data.length > maxPayload
                || maxPayload > PtpTransport.maximumReceiveBudget(request.code())) {
            throw new IllegalArgumentException("Invalid bounded PTP write size");
        }
        return executeBounded(request, data, deadlineNanos);
    }

    private PtpContainer executeBounded(PtpContainer request, byte[] data, long deadlineNanos) {
        checkOpen();
        try {
            sendContainer(request, true, deadlineNanos);
            if (data != null) {
                PtpContainer outgoing = PtpContainer.create(
                        PtpConstants.CONTAINER_DATA, request.code(), request.transactionId(), data);
                sendContainer(outgoing, true, deadlineNanos);
            }
            PtpContainer response = receiveContainer(bulkIn, 20, true, deadlineNanos);
            checkResponseContainer(request, response);
            return response;
        } catch (PtpException failure) {
            quarantine(null);
            throw failure;
        } catch (UsbDisconnectedException | UsbNotActiveException | UsbNotClaimedException | UsbNotOpenException failure) {
            quarantine(null);
            throw new PtpException("USB transport became unavailable during bounded write", failure);
        }
    }

    @Override
    public DataResponse executeReceiveBounded(PtpContainer request, int maxPayload) {
        return receiveBounded(request, maxPayload, null);
    }

    @Override
    public DataResponse executeReceiveBounded(PtpContainer request, int maxPayload, long deadlineNanos) {
        return receiveBounded(request, maxPayload, deadlineNanos);
    }

    private DataResponse receiveBounded(PtpContainer request, int maxPayload, Long deadlineNanos) {
        if (maxPayload < 1 || maxPayload > PtpTransport.maximumReceiveBudget(request.code())) {
            throw new IllegalArgumentException("Invalid bounded PTP receive size");
        }
        checkOpen();
        try {
            sendContainer(request, true, deadlineNanos);
            PtpContainer first = receiveContainer(bulkIn, Math.max(maxPayload, 20), true, deadlineNanos);
            if (first.transactionId() != request.transactionId()) throw new PtpException("Unexpected transaction");
            if (first.type() == PtpConstants.CONTAINER_RESPONSE) return new DataResponse(new byte[0], first);
            if (first.type() != PtpConstants.CONTAINER_DATA || first.code() != request.code()
                    || first.payload().length > maxPayload) throw new PtpException("Unexpected data container");
            PtpContainer response = receiveContainer(bulkIn, 20, true, deadlineNanos);
            checkResponseContainer(request, response);
            return new DataResponse(first.payload(), response);
        } catch (PtpException | CapturePayload.TooLarge failure) {
            // A rejected or interrupted data phase may still have unread packets on bulk-in.
            // Prevent the event loop or a subsequent command from treating them as a new container.
            closeAfterBoundedFailure(deadlineNanos);
            throw failure;
        } catch (UsbDisconnectedException | UsbNotActiveException | UsbNotClaimedException | UsbNotOpenException failure) {
            closeAfterBoundedFailure(deadlineNanos);
            throw new PtpException("USB transport became unavailable during bounded receive", failure);
        }
    }

    private static void checkResponseContainer(PtpContainer request, PtpContainer response) {
        if (response.type() != PtpConstants.CONTAINER_RESPONSE || response.transactionId() != request.transactionId()) {
            throw new PtpException("Unexpected response container");
        }
    }

    @Override
    public PtpContainer readEvent(long timeoutMs) throws PtpException {
        checkOpen();
        if (interruptIn == null) {
            throw new PtpException("No interrupt endpoint available for events");
        }
        try {
            byte[] buffer = new byte[64]; // Event containers are small
            UsbPipe pipe = interruptIn.getUsbPipe();
            if (!pipe.isOpen()) {
                pipe.open();
            }
            // Use an IRP with async submit + wait to honour the timeout
            UsbIrp irp = pipe.createUsbIrp();
            irp.setData(buffer);
            pipe.asyncSubmit(irp);
            irp.waitUntilComplete(timeoutMs);
            if (!irp.isComplete()) {
                irp.setComplete(true);
                throw new PtpException("Event read timed out after " + timeoutMs + " ms");
            }
            if (irp.isUsbException()) {
                throw new PtpException("Failed to read event", irp.getUsbException());
            }
            int received = irp.getActualLength();
            if (received >= PtpConstants.CONTAINER_HEADER_SIZE) {
                byte[] actual = new byte[received];
                System.arraycopy(buffer, 0, actual, 0, received);
                return PtpContainer.parse(actual);
            }
            throw new PtpException("Event data too short: " + received + " bytes");
        } catch (UsbException e) {
            throw new PtpException("Failed to read event", e);
        }
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void close() {
        release(detachClaim());
    }

    private synchronized UsbInterface detachClaim() {
        open = false;
        UsbInterface claimed = usbInterface;
        usbInterface = null;
        return claimed;
    }

    private static void release(UsbInterface claimed) {
        if (claimed != null) {
            try {
                claimed.release();
            } catch (UsbException | UsbDisconnectedException | UsbNotActiveException e) {
                log.warn("Error releasing USB interface", e);
            }
        }
    }

    private void closeAfterBoundedFailure(Long deadlineNanos) {
        if (deadlineNanos == null) close();
        else quarantine(null);
    }

    private synchronized void quarantine(UsbPipe pending) {
        if (quarantined) return;
        quarantined = true;
        UsbInterface claimed = detachClaim();
        // usb4java's abort waits for its native worker. Transfer ownership of the
        // claim to cleanup so the caller can return at its deadline.
        Thread.ofPlatform().daemon().name("ptp-usb-cleanup").start(() -> {
            if (pending != null) {
                try {
                    pending.abortAllSubmissions();
                } catch (UsbDisconnectedException disconnected) {
                    // The device is gone, so its worker cannot submit further device I/O.
                } catch (RuntimeException failure) {
                    log.warn("Unable to drain USB transfers. The transport remains quarantined", failure);
                    return;
                }
            }
            release(claimed);
        });
    }

    private void checkOpen() {
        if (!open) {
            throw new PtpException("Transport is not open");
        }
    }

    private void sendContainer(PtpContainer container) {
        sendContainer(container, false, null);
    }

    private void sendContainer(PtpContainer container, boolean bounded, Long deadlineNanos) throws PtpException {
        try {
            byte[] data = container.serialize();
            UsbPipe pipe = bulkOut.getUsbPipe();
            if (!pipe.isOpen()) {
                pipe.open();
            }
            int written = submit(pipe, data, bounded, deadlineNanos);
            if (deadlineNanos != null && written != data.length) {
                throw new PtpException("Incomplete bounded USB write");
            }
        } catch (UsbException e) {
            throw new PtpException("Failed to send PTP container", e);
        }
    }

    private int submit(UsbPipe pipe, byte[] bytes, boolean bounded, Long deadlineNanos) throws UsbException {
        if (!bounded) return pipe.syncSubmit(bytes);
        if (deadlineNanos != null) remainingTransferMillis(deadlineNanos);
        UsbIrp irp = pipe.createUsbIrp();
        irp.setData(bytes);
        pipe.asyncSubmit(irp);
        try {
            irp.waitUntilComplete(deadlineNanos == null ? 5_000 : remainingTransferMillis(deadlineNanos));
            if (!irp.isComplete()) throw new PtpException("Bounded USB transfer timed out");
            if (deadlineNanos != null) remainingTransferMillis(deadlineNanos);
        } finally {
            if (!irp.isComplete()) {
                if (deadlineNanos == null) pipe.abortAllSubmissions();
                else quarantine(pipe);
            }
        }
        if (irp.isUsbException()) throw irp.getUsbException();
        return irp.getActualLength();
    }

    private static long remainingTransferMillis(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0 || Thread.currentThread().isInterrupted()) {
            throw new PtpException("Bounded USB transfer interrupted or timed out");
        }
        return Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining));
    }

    private PtpContainer receiveContainer(UsbEndpoint endpoint) {
        return receiveContainer(endpoint, Integer.MAX_VALUE - PtpConstants.CONTAINER_HEADER_SIZE, false, null);
    }

    private PtpContainer receiveContainer(UsbEndpoint endpoint, int maxPayload,
                                          boolean bounded, Long deadlineNanos) throws PtpException {
        try {
            UsbPipe pipe = endpoint.getUsbPipe();
            if (!pipe.isOpen()) {
                pipe.open();
            }
            // First read: get at least the 12-byte header
            byte[] headerBuf = new byte[UsbConstants.MAX_BULK_TRANSFER_SIZE];
            int received = submit(pipe, headerBuf, bounded, deadlineNanos);
            if (received < PtpConstants.CONTAINER_HEADER_SIZE) {
                throw new PtpException("Received data too short: " + received + " bytes");
            }
            // Parse declared length from the header (little-endian, first 4 bytes)
            int declaredLength = (headerBuf[0] & 0xFF)
                    | ((headerBuf[1] & 0xFF) << 8)
                    | ((headerBuf[2] & 0xFF) << 16)
                    | ((headerBuf[3] & 0xFF) << 24);
            var header = java.nio.ByteBuffer.wrap(headerBuf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int type = Short.toUnsignedInt(header.getShort(4));
            int code = Short.toUnsignedInt(header.getShort(6));
            int transaction = header.getInt(8);
            int effectiveLimit = bounded && type == PtpConstants.CONTAINER_RESPONSE ? 20 : maxPayload;
            validateContainerLength(declaredLength, received, effectiveLimit, bounded);
            int payloadLength = declaredLength - PtpConstants.CONTAINER_HEADER_SIZE;
            byte[] payload = new byte[payloadLength];
            int copied = Math.min(payloadLength, received - PtpConstants.CONTAINER_HEADER_SIZE);
            System.arraycopy(headerBuf, PtpConstants.CONTAINER_HEADER_SIZE, payload, 0, copied);
            int timeoutSeconds = maxPayload == CapturePayload.MAX_BYTES ? 120 : 15;
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (copied < payloadLength) {
                if (bounded && deadlineNanos == null
                        && (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline)) {
                    throw new PtpException("Bounded USB receive interrupted or timed out");
                }
                int chunkSize = submit(pipe, headerBuf, bounded, deadlineNanos);
                if (bounded && chunkSize > payloadLength - copied) throw new PtpException("Excess USB data");
                if (chunkSize <= 0) throw new PtpException("USB read ended before the complete payload");
                int toCopy = Math.min(chunkSize, payloadLength - copied);
                System.arraycopy(headerBuf, 0, payload, copied, toCopy);
                copied += toCopy;
            }
            return new PtpContainer(declaredLength, type, code, transaction, payload);
        } catch (UsbException e) {
            throw new PtpException("Failed to receive PTP container", e);
        }
    }

    static void validateContainerLength(int declaredLength, int received, int maxPayload, boolean bounded) {
        long payloadLength = Integer.toUnsignedLong(declaredLength) - PtpConstants.CONTAINER_HEADER_SIZE;
        if (maxPayload == CapturePayload.MAX_BYTES && payloadLength > maxPayload) {
            throw new CapturePayload.TooLarge();
        }
        if (payloadLength < 0 || payloadLength > maxPayload || bounded && declaredLength < received) {
            throw new PtpException("Invalid PTP container length");
        }
    }

    @SuppressWarnings("unchecked")
    private UsbInterface findPtpInterface(UsbConfiguration config) throws PtpException {
        for (UsbInterface iface : (List<UsbInterface>) config.getUsbInterfaces()) {
            UsbInterfaceDescriptor desc = iface.getUsbInterfaceDescriptor();
            if (desc.bInterfaceClass() == UsbConstants.INTERFACE_CLASS_STILL_IMAGE
                    && desc.bInterfaceSubClass() == UsbConstants.INTERFACE_SUBCLASS_PTP) {
                return iface;
            }
        }
        throw new PtpException("No PTP interface found on USB device");
    }
}
