package com.photographer.ptp.session;

import com.photographer.ptp.canon.CanonConstants;

import com.photographer.focusstack.common.camera.CapturePayload;

import com.photographer.ptp.core.*;
import com.photographer.ptp.usb.PtpTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.BufferUnderflowException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages a PTP session lifecycle and provides low-level operation methods.
 * A session must be opened before any PTP operations can be performed.
 */
public class PtpSession implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(PtpSession.class);
    private static final int BOUNDED_DEVICE_INFO_BYTES = 64 * 1024;
    private static final Duration MAX_BOUNDED_TIMEOUT = Duration.ofMinutes(2);

    private final SessionTransport transport;
    private final AtomicInteger transactionId = new AtomicInteger(1);
    private int sessionId;
    private volatile boolean open;

    public PtpSession(PtpTransport transport) {
        this.transport = transport instanceof SessionTransport owned ? owned : new SessionTransport(transport);
    }

    /** Opens a PTP session with the camera. */
    public void open() {
        sessionId = 1; // Standard: first session ID is 1
        PtpContainer request = PtpContainer.createCommand(
                PtpConstants.OP_OPEN_SESSION, 0, sessionId);
        PtpContainer response = transport.execute(request);
        if (response.code() != PtpConstants.RC_OK
                && response.code() != PtpConstants.RC_SESSION_ALREADY_OPEN) {
            throw new PtpException(response.code(),
                    "Failed to open session: 0x%04X".formatted(response.code()));
        }
        open = true;
        log.info("PTP session {} opened", sessionId);
    }

    /** Closes the PTP session. */
    @Override
    public void close() {
        if (open) {
            try {
                PtpContainer request = PtpContainer.createCommand(
                        PtpConstants.OP_CLOSE_SESSION, nextTransactionId());
                transport.execute(request);
            } catch (Exception e) {
                log.warn("Error closing PTP session", e);
            }
            open = false;
            log.info("PTP session {} closed", sessionId);
        }
    }

    /** Gets the next transaction ID. */
    public int nextTransactionId() {
        return transactionId.getAndIncrement();
    }

    /** Gets the PTP DeviceInfo. */
    public PtpDeviceInfo getDeviceInfo() {
        PtpTransport.DataResponse dr = executeReceiveData(PtpConstants.OP_GET_DEVICE_INFO);
        PtpOperationResponse.from(dr.response()).checkOk();
        return PtpDeviceInfo.parse(dr.data());
    }

    /** Opens a session using only deadline-aware I/O. */
    public void openBounded(Duration timeout) {
        long deadlineNanos = deadline(timeout);
        transport.callBefore(deadlineNanos, () -> {
            if (open) throw new PtpException("PTP session is already open on this owner");
            sessionId = 1;
            PtpContainer command = PtpContainer.createCommand(PtpConstants.OP_OPEN_SESSION, 0, sessionId);
            checkResponse(command, transport.executeBounded(command, deadlineNanos));
            transactionId.set(1);
            open = true;
            return null;
        });
    }

    /** Closes a session opened for a deadline-aware client. */
    public void closeBounded(Duration timeout) {
        long deadlineNanos = deadline(timeout);
        transport.callBefore(deadlineNanos, () -> {
            if (open) {
                open = false;
                if (transport.isOpen()) {
                    PtpContainer command = PtpContainer.createCommand(PtpConstants.OP_CLOSE_SESSION, nextTransactionId());
                    checkResponse(command, transport.executeBounded(command, deadlineNanos));
                }
            }
            return null;
        });
    }

    /** Reads standard GetDeviceInfo with a bounded data phase. */
    public PtpDeviceInfo getDeviceInfoBounded(Duration timeout) {
        long deadlineNanos = deadline(timeout);
        return transport.callBefore(deadlineNanos, () -> {
            requireOpen();
            PtpContainer command = PtpContainer.createCommand(PtpConstants.OP_GET_DEVICE_INFO, nextTransactionId());
            PtpTransport.DataResponse response =
                    transport.executeReceiveBounded(command, BOUNDED_DEVICE_INFO_BYTES, deadlineNanos);
            checkResponse(command, response.response());
            if (response.data().length > BOUNDED_DEVICE_INFO_BYTES) {
                throw new PtpException("PTP DeviceInfo exceeds the bounded receive size");
            }
            try {
                return PtpDeviceInfo.parseForVendorOperations(response.data());
            } catch (BufferUnderflowException malformed) {
                throw new PtpException("Truncated PTP DeviceInfo", malformed);
            }
        });
    }

    /** Performs a data-out/data-in request exchange under one ownership boundary and one deadline. */
    public byte[] exchangeBounded(int sendOperation, int receiveOperation, byte[] request,
                                  int maxPayload, Duration timeout) {
        if (!PtpConstants.isVendorOperation(sendOperation)
                || !PtpConstants.isVendorOperation(receiveOperation) || sendOperation == receiveOperation) {
            throw new IllegalArgumentException("Expected two distinct vendor PTP operations");
        }
        if (maxPayload < 1 || request.length < 1 || request.length > maxPayload
                || maxPayload > PtpTransport.maximumReceiveBudget(receiveOperation)) {
            throw new IllegalArgumentException("Invalid bounded PTP exchange size");
        }
        long deadlineNanos = deadline(timeout);
        return transport.callBefore(deadlineNanos, () -> {
            requireOpen();
            PtpContainer send = PtpContainer.createCommand(sendOperation, nextTransactionId());
            checkResponse(send, transport.executeWithDataBounded(send, request, maxPayload, deadlineNanos));
            PtpContainer receive = PtpContainer.createCommand(receiveOperation, nextTransactionId());
            PtpTransport.DataResponse reply = transport.executeReceiveBounded(receive, maxPayload, deadlineNanos);
            checkResponse(receive, reply.response());
            if (reply.data().length > maxPayload) {
                throw new PtpException("PTP data exceeds the bounded receive size");
            }
            return reply.data();
        });
    }

    private long deadline(Duration timeout) {
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_BOUNDED_TIMEOUT) > 0) {
            throw new IllegalArgumentException("PTP timeout must be positive and at most two minutes");
        }
        if (!transport.supportsDeadlineIo()) {
            throw new PtpException("Transport lacks deadline-aware PTP I/O");
        }
        return System.nanoTime() + timeout.toNanos();
    }

    private void requireOpen() {
        if (!open || !transport.isOpen()) throw new PtpException("PTP session is not open");
    }

    private static void checkResponse(PtpContainer command, PtpContainer response) {
        if (command.transactionId() != response.transactionId()) {
            throw new PtpException("PTP response transaction does not match the request");
        }
        PtpOperationResponse.from(response).checkOk();
    }

    /** Gets storage IDs. */
    public int[] getStorageIds() {
        PtpTransport.DataResponse dr = executeReceiveData(PtpConstants.OP_GET_STORAGE_IDS);
        PtpOperationResponse.from(dr.response()).checkOk();
        PtpTypeReader reader = new PtpTypeReader(dr.data());
        return reader.readUInt32Array();
    }

    /** Gets storage info for a given storage ID. */
    public PtpStorageInfo getStorageInfo(int storageId) {
        PtpTransport.DataResponse dr = executeReceiveData(PtpConstants.OP_GET_STORAGE_INFO, storageId);
        PtpOperationResponse.from(dr.response()).checkOk();
        return PtpStorageInfo.parse(dr.data());
    }

    /** Gets object handles from a storage ID. */
    public int[] getObjectHandles(int storageId) {
        PtpTransport.DataResponse dr = executeReceiveData(PtpConstants.OP_GET_OBJECT_HANDLES, storageId, 0, 0);
        PtpOperationResponse.from(dr.response()).checkOk();
        PtpTypeReader reader = new PtpTypeReader(dr.data());
        return reader.readUInt32Array();
    }

    /** Gets object info for a given object handle. */
    public PtpObjectInfo getObjectInfo(int objectHandle) {
        PtpTransport.DataResponse dr = executeReceiveData(PtpConstants.OP_GET_OBJECT_INFO, objectHandle);
        PtpOperationResponse.from(dr.response()).checkOk();
        return PtpObjectInfo.parse(dr.data());
    }

    /** Downloads an object by handle. */
    public byte[] getObject(int objectHandle) {
        return readCapture(PtpConstants.OP_GET_OBJECT, objectHandle);
    }

    /** Downloads an object by handle using the Canon vendor-specific command (0x9101). */
    public byte[] getCanonObject(int objectHandle) {
        return readCapture(CanonConstants.OC_EOS_GET_OBJECT, objectHandle);
    }

    private byte[] readCapture(int operation, int objectHandle) {
        PtpTransport.DataResponse dr = transport.call(() -> transport.executeReceiveBounded(
                PtpContainer.createCommand(operation, nextTransactionId(), objectHandle),
                CapturePayload.MAX_BYTES));
        PtpOperationResponse.from(dr.response()).checkOk();
        return dr.data();
    }

    /** Downloads a thumbnail by handle. */
    public byte[] getThumb(int objectHandle) {
        PtpTransport.DataResponse dr = executeReceiveData(PtpConstants.OP_GET_THUMB, objectHandle);
        PtpOperationResponse.from(dr.response()).checkOk();
        return dr.data();
    }

    /** Gets a device property value. */
    public PtpDeviceProperty getDevicePropertyDesc(int propertyCode) {
        PtpTransport.DataResponse dr = executeReceiveData(PtpConstants.OP_GET_DEVICE_PROP_DESC, propertyCode);
        PtpOperationResponse.from(dr.response()).checkOk();
        return PtpDeviceProperty.parse(dr.data());
    }

    /** Executes a generic PTP operation (no data phase). */
    public PtpContainer executeOperation(int opCode, int... params) {
        return transport.call(() -> transport.execute(PtpContainer.createCommand(opCode, nextTransactionId(), params)));
    }

    /** Executes a generic PTP operation with data-write phase. */
    public PtpContainer executeOperationWithData(int opCode, byte[] data, int... params) {
        return transport.call(() -> transport.executeWithData(
                PtpContainer.createCommand(opCode, nextTransactionId(), params), data));
    }

    /** Executes a generic PTP operation with data receive phase. */
    public PtpTransport.DataResponse executeReceiveData(int opCode, int... params) {
        return transport.call(() -> transport.executeReceiveData(
                PtpContainer.createCommand(opCode, nextTransactionId(), params)));
    }

    SessionTransport ownedTransport() { return transport; }

    public PtpTransport getTransport() {
        return transport;
    }

    public int getSessionId() {
        return sessionId;
    }

    public boolean isOpen() {
        return open;
    }
}
