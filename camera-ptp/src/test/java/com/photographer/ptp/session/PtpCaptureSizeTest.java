package com.photographer.ptp.session;

import com.photographer.ptp.canon.CanonConstants;
import com.photographer.ptp.core.PtpConstants;
import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.mock.MockPtpTransport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PtpCaptureSizeTest {
    @Test void canonAndStandardGetObjectRequireBoundedReceiveBeforeBytesAreAllocated() {
        var operations = new java.util.ArrayList<Integer>();
        var port = new MockPtpTransport() {
            @Override public DataResponse executeReceiveData(PtpContainer request) {
                throw new AssertionError("Unbounded capture transfer");
            }
            @Override public DataResponse executeReceiveBounded(PtpContainer request, int limit) {
                assertEquals(128 * 1024 * 1024, limit);
                operations.add(request.code());
                return new DataResponse(new byte[]{1,2,3},PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId()));
            }
        };
        var session = new PtpSession(port);
        assertArrayEquals(new byte[]{1,2,3}, session.getObject(1));
        assertArrayEquals(new byte[]{1,2,3}, session.getCanonObject(2));
        assertEquals(java.util.List.of(PtpConstants.OP_GET_OBJECT, CanonConstants.OC_EOS_GET_OBJECT), operations);
    }
}
