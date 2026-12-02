package com.photographer.focusstack.camera.exception;

public final class CameraProfileAlreadyExistsException extends CameraException {
    public CameraProfileAlreadyExistsException() {
        super("Camera profile ID already exists");
    }
}
