package com.photographer.focusstack.camera.session;

/** Camera workflows that must finish transport cleanup before backend shutdown. */
public interface CameraShutdownParticipant {
    void requestCameraShutdown();
    int activeCameraExecutions();
}
