package com.photographer.ptp.usb;

import com.photographer.ptp.canon.CanonConstants;

import com.photographer.focusstack.common.camera.CapturePayload;

import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.core.PtpException;

/**
 * Transport interface for PTP communication.
 * Abstracts the underlying transport (USB, IP, mock) to enable testing without hardware.
 */
public interface PtpTransport extends AutoCloseable {

    /** Opens the connection to the camera. */
    void open() throws PtpException;

    /** Sends an operation request and receives a response. */
    PtpContainer execute(PtpContainer request) throws PtpException;

    /** Sends an operation request with data phase, receives a response. */
    PtpContainer executeWithData(PtpContainer request, byte[] data) throws PtpException;

    /** Sends an operation request and receives data + response. */
    DataResponse executeReceiveData(PtpContainer request) throws PtpException;

    /** Full-object capture has a separate budget. Keep EVF, metadata and partial reads at their smaller ceiling. */
    static int maximumReceiveBudget(int operation) {
        return switch (operation) {
            case com.photographer.ptp.core.PtpConstants.OP_GET_OBJECT,
                    CanonConstants.OC_EOS_GET_OBJECT ->
                    CapturePayload.MAX_BYTES;
            default -> 9 * 1024 * 1024;
        };
    }

    /** True only when the receive bound is enforced before allocating the data container. */
    default boolean supportsBoundedReceive() { return false; }

    default DataResponse executeReceiveBounded(PtpContainer request, int maxPayload) {
        throw new UnsupportedOperationException("Bounded PTP receive unavailable");
    }

    /** True when command, data-out and data-in transfers honor a shared absolute deadline. */
    default boolean supportsDeadlineIo() { return false; }

    /** Executes a command without a data phase before a System.nanoTime() deadline. */
    default PtpContainer executeBounded(PtpContainer request, long deadlineNanos) {
        throw new UnsupportedOperationException("Deadline-aware PTP commands unavailable");
    }

    /** Checks the data length before writing and bounds the complete data-out transaction. */
    default PtpContainer executeWithDataBounded(PtpContainer request, byte[] data, int maxPayload, long deadlineNanos) {
        throw new UnsupportedOperationException("Bounded PTP write unavailable");
    }

    /** Bounds input size before allocation and all I/O by the supplied deadline. */
    default DataResponse executeReceiveBounded(PtpContainer request, int maxPayload, long deadlineNanos) {
        throw new UnsupportedOperationException("Deadline-aware PTP receive unavailable");
    }

    /** Reads an event from the interrupt endpoint (blocking with timeout). */
    PtpContainer readEvent(long timeoutMs) throws PtpException;

    /** Returns true if the transport is connected and open. */
    boolean isOpen();

    /** Closes the transport connection. */
    @Override
    void close();

    /** Response that includes both data and the response container. */
    record DataResponse(byte[] data, PtpContainer response) {}
}
