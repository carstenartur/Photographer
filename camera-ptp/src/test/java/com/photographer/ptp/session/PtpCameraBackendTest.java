package com.photographer.ptp.session;

import com.photographer.focusstack.common.camera.*;
import com.photographer.ptp.backend.PtpCameraBackend;
import com.photographer.ptp.mock.MockPtpTransport;
import com.photographer.ptp.canon.CanonConstants;
import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.core.PtpException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PtpCameraBackendTest {
    private MockPtpTransport transport;
    private PtpCamera camera;
    private PtpCameraBackend backend;

    @BeforeEach
    void setUp() {
        transport = new MockPtpTransport();
        camera = PtpCamera.open(transport, PtpCamera.Config.zeroDelays());
        backend = new PtpCameraBackend(camera);
    }

    @AfterEach
    void tearDown() {
        if (camera != null) {
            camera.close();
        }
    }

    @Test
    void partialLiveViewStartTurnsEvfModeBackOffBeforeReturningFailure() {
        var modes = new ArrayList<Integer>();
        var failing = new MockPtpTransport() {
            @Override public PtpContainer executeWithData(PtpContainer request, byte[] data) {
                if (request.code() == CanonConstants.OC_EOS_SET_DEVICE_PROP) {
                    var value = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                    int property = value.getInt(4);
                    if (property == CanonConstants.DPC_EOS_EVF_MODE) modes.add(value.getInt(8));
                    if (property == CanonConstants.DPC_EOS_EVF_OUTPUT
                            && value.getInt(8) == CanonConstants.EVF_OUTPUT_PC) throw new PtpException("Unavailable");
                }
                return super.executeWithData(request,data);
            }
        };
        try (var device = PtpCamera.open(failing, PtpCamera.Config.zeroDelays())) {
            var adapter = new PtpCameraBackend(device);
            assertThrows(PtpException.class, adapter::getLiveView);
            assertEquals(List.of(1,0),modes);
            adapter.stopLiveView();
            assertEquals(List.of(1,0),modes);
        }
    }

    @Test
    void getInfo() {
        CameraInfo info = backend.getInfo();
        assertNotNull(info);
        assertTrue(info.id().startsWith("ptp-"));
        assertEquals("ptp-usb", info.backendType());
        assertTrue(info.model().contains("Canon") || info.model().contains("PowerShot"));
    }

    @Test
    void capture() {
        CaptureResult result = backend.capture();
        assertNotNull(result);
        assertNotNull(result.fileName());
        assertNotNull(result.imageData());
        assertTrue(result.imageData().length > 0, "Capture should return non-empty image data");
        assertTrue(result.fileSize() > 0);
    }

    @Test
    void getState() {
        CameraState state = backend.getState();
        assertNotNull(state);
        assertTrue(state.connected());
        assertTrue(state.batteryLevel() > 0);
    }

    @Test
    void supportsOperations() {
        assertTrue(backend.supports(Operation.CAPTURE));
        assertTrue(backend.supports(Operation.FOCUS_CONTROL));
        assertTrue(backend.supports(Operation.LIVE_VIEW));
    }

    @Test
    void setFocusNear() {
        FocusCommand cmd = new FocusCommand(FocusCommand.Direction.NEAR, 3);
        assertDoesNotThrow(() -> backend.setFocus(cmd));
    }

    @Test
    void setFocusFar() {
        FocusCommand cmd = new FocusCommand(FocusCommand.Direction.FAR, 1);
        assertDoesNotThrow(() -> backend.setFocus(cmd));
    }
}
