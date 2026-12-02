package com.photographer.extension;

import com.photographer.ptp.core.PtpConstants;
import com.photographer.ptp.core.PtpDeviceInfo;
import com.photographer.ptp.core.PtpException;
import com.photographer.ptp.session.PtpSession;

import java.io.IOException;
import java.time.Duration;
import java.util.regex.Pattern;

/** Extension link using only the two operations advertised by a running USB adapter. */
public final class UsbFrameTransport implements FrameTransport {
    private static final String DESCRIPTOR_PREFIX = "PhotographerExtension/1;";
    private static final Pattern DESCRIPTOR = Pattern.compile(
            "PhotographerExtension/1;send=([0-9A-F]{4});receive=([0-9A-F]{4})");

    private final PtpSession session;
    private final Duration timeout;
    private final int sendOperation;
    private final int receiveOperation;
    private boolean closed;

    private UsbFrameTransport(PtpSession session, Duration timeout, int sendOperation, int receiveOperation) {
        this.session = session;
        this.timeout = timeout;
        this.sendOperation = sendOperation;
        this.receiveOperation = receiveOperation;
    }

    /**
     * Checks normal PTP DeviceInfo before binding custom operations. On success the link owns
     * session closure, which a USB runtime uses to discard its authenticated session state.
     * The caller remains responsible for the physical transport.
     */
    public static UsbFrameTransport open(PtpSession session, Duration timeout) throws IOException {
        PtpDeviceInfo deviceInfo;
        try {
            deviceInfo = session.getDeviceInfoBounded(timeout);
        } catch (PtpException failure) {
            throw new IOException("Cannot read bounded USB DeviceInfo: " + failure.getMessage(), failure);
        }

        int send = 0;
        int receive = 0;
        for (String token : deviceInfo.vendorExtensionDesc().split("\\s+")) {
            if (!token.startsWith(DESCRIPTOR_PREFIX)) continue;
            var matcher = DESCRIPTOR.matcher(token);
            if (send != 0 || !matcher.matches()) {
                throw new IOException("USB device has an ambiguous or malformed Photographer extension descriptor");
            }
            send = Integer.parseInt(matcher.group(1), 16);
            receive = Integer.parseInt(matcher.group(2), 16);
            if (!PtpConstants.isVendorOperation(send) || !PtpConstants.isVendorOperation(receive) || send == receive) {
                throw new IOException("USB Photographer extension must advertise two distinct vendor operations");
            }
        }
        if (send == 0 || !deviceInfo.supportsOperation(send) || !deviceInfo.supportsOperation(receive)) {
            throw new IOException("USB device does not advertise the Photographer extension and both operations");
        }
        return new UsbFrameTransport(session, timeout, send, receive);
    }

    @Override
    public synchronized byte[] exchange(byte[] request) throws IOException {
        if (closed) throw new IOException("USB extension link is closed");
        Wire.checkFrame(request, false);
        try {
            byte[] reply = session.exchangeBounded(sendOperation, receiveOperation, request, Wire.MAX_FRAME_BYTES, timeout);
            Wire.checkFrame(reply, true);
            return reply;
        } catch (PtpException failure) {
            throw new IOException("Bounded USB extension exchange failed: " + failure.getMessage(), failure);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            try {
                session.closeBounded(timeout);
            } catch (PtpException failure) {
                throw new IOException("Bounded USB extension session close failed: " + failure.getMessage(), failure);
            }
        }
    }
}
