package com.photographer.focusstack.camera.exception;

/** The binding selected before physical lease acquisition no longer names the current profile. */
public final class CameraProfileChangedException extends CameraException {
    public CameraProfileChangedException() {
        super("Camera profile changed during acquisition");
    }
}
