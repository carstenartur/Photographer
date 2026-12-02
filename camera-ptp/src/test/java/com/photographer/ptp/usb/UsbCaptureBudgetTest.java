package com.photographer.ptp.usb;

import com.photographer.focusstack.common.camera.CapturePayload;
import com.photographer.ptp.canon.CanonConstants;
import com.photographer.ptp.core.PtpConstants;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UsbCaptureBudgetTest {
    @Test void rejectsOversizeDeclaredContainerBeforeAllocatingPayload() {
        int maximum = CapturePayload.MAX_BYTES;
        int header = PtpConstants.CONTAINER_HEADER_SIZE;
        assertDoesNotThrow(() -> UsbPtpTransport.validateContainerLength(maximum + header, header, maximum, true));
        assertThrows(CapturePayload.TooLarge.class,
                () -> UsbPtpTransport.validateContainerLength(maximum + header + 1, header, maximum, true));
        assertThrows(CapturePayload.TooLarge.class,
                () -> UsbPtpTransport.validateContainerLength(-1, header, maximum, true));
        assertEquals(maximum, PtpTransport.maximumReceiveBudget(PtpConstants.OP_GET_OBJECT));
        assertEquals(maximum, PtpTransport.maximumReceiveBudget(CanonConstants.OC_EOS_GET_OBJECT));
        assertEquals(9 * 1024 * 1024, PtpTransport.maximumReceiveBudget(CanonConstants.OC_EOS_GET_LIVEVIEW_DATA));
    }
}
