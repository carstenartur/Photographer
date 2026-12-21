package com.photographer.ptp.backend;

import com.photographer.focusstack.common.camera.*;
import com.photographer.ptp.core.PtpDeviceInfo;
import com.photographer.ptp.core.PtpStorageInfo;
import com.photographer.ptp.session.CameraCapabilities;
import com.photographer.ptp.session.ImageDownload;
import com.photographer.ptp.session.PtpCamera;

import java.time.Instant;

/**
 * Adapter: PtpCamera → CameraBackend interface.
 * Makes the PTP module compatible with the Focus Stack application.
 */
public class PtpCameraBackend implements CameraBackend, CameraCapabilityProvider, ProcessingCaptureProvider, OriginalMediaProvider {
    private final PtpCamera camera;
    private volatile boolean liveViewActive;

    public PtpCameraBackend(PtpCamera camera) {
        this.camera = camera;
    }

    @Override public String originalSourceIdentity() {
        return camera.withOriginalReader(OriginalMediaProvider::originalSourceIdentity);
    }

    @Override public Catalog listOriginals() {
        return camera.withOriginalReader(reader -> reader.listOriginals());
    }

    @Override public Catalog listOriginals(Cursor after) {
        return camera.withOriginalReader(reader -> reader.listOriginals(after));
    }

    @Override public Item inspectOriginal(Item listed) {
        return camera.withOriginalReader(reader -> reader.inspectOriginal(listed));
    }

    @Override public Chunk readOriginal(Item item, long offset, int limit) {
        return camera.withOriginalReader(reader -> reader.readOriginal(item, offset, limit));
    }

    @Override
    public CameraCapabilitySnapshot getCapabilitySnapshot() {
        return PtpSnapshot.from(camera.getDeviceInfo());
    }

    @Override
    public CameraInfo getInfo() {
        PtpDeviceInfo info = camera.getDeviceInfo();
        return new CameraInfo(
                "ptp-" + info.serialNumber(),
                info.manufacturer() + " " + info.model(),
                info.model(),
                "ptp-usb",
                "usb-local",
                info.deviceVersion());
    }

    @Override
    public CaptureResult capture() {
        return toCaptureResult(camera.capture());
    }

    @Override
    public CaptureResult captureForProcessing() {
        return toCaptureResult(camera.captureForProcessing());
    }

    private static CaptureResult toCaptureResult(ImageDownload download) {
        return new CaptureResult(
                download.objectId(),
                download.fileName(),
                "usb://local/" + download.fileName(),
                Instant.now(),
                0,
                download.size(),
                download.data());
    }

    @Override
    public LiveViewFrame getLiveView() {
        if (!liveViewActive) {
            camera.startLiveView();
            liveViewActive = true;
        }
        byte[] jpeg = camera.getLiveViewFrame();
        // Dimensions are not reliably extractable from all JPEG streams;
        // report 0 to indicate "unknown" rather than hardcoding incorrect values.
        return new LiveViewFrame(jpeg, 0, 0, Instant.now(), "image/jpeg");
    }

    @Override
    public void stopLiveView() {
        if (liveViewActive) {
            camera.stopLiveView();
            liveViewActive = false;
        }
    }

    @Override
    public void setFocus(FocusCommand command) {
        int magnitude = mapStepsToMagnitude(command.steps());
        if (command.direction() == FocusCommand.Direction.NEAR) {
            camera.driveFocusNear(magnitude);
        } else {
            camera.driveFocusFar(magnitude);
        }
    }

    @Override
    public CameraState getState() {
        int battery = camera.getBatteryLevel();
        long storageAvailable = 0;
        try {
            int[] storageIds = camera.getSession().getStorageIds();
            if (storageIds.length > 0) {
                PtpStorageInfo storageInfo = camera.getSession().getStorageInfo(storageIds[0]);
                storageAvailable = storageInfo.freeSpaceInBytes();
            }
        } catch (Exception e) {
            // Storage info may not be available
        }
        String aperture = "";
        String shutterSpeed = "";
        String iso = "";
        try {
            aperture = camera.getAperture();
            shutterSpeed = camera.getShutterSpeed();
            iso = camera.getIso();
        } catch (Exception e) {
            // Properties may not be available
        }
        return new CameraState(
                true,
                battery,
                storageAvailable,
                0,
                shutterSpeed,
                aperture,
                iso,
                liveViewActive);
    }

    @Override
    public boolean supports(Operation operation) {
        CameraCapabilities caps = camera.getCapabilities();
        return switch (operation) {
            case LIVE_VIEW      -> caps.liveView();
            case CAPTURE        -> caps.capture();
            case FOCUS_CONTROL  -> caps.focusDrive();
            case ZOOM_CONTROL   -> caps.zoom();
            case SETTINGS_READ  -> caps.propertiesRead();
            case SETTINGS_WRITE -> caps.propertiesWrite();
        };
    }

    @Override
    public ExposureInfo getExposureInfo() {
        try {
            return new ExposureInfo(
                    camera.getAperture(), camera.getApertureRaw(),
                    camera.getShutterSpeed(), camera.getShutterSpeedRaw(),
                    camera.getIso(), camera.getIsoRaw(),
                    camera.getExposureCompensation(), camera.getExposureCompensationRaw());
        } catch (Exception e) {
            return ExposureInfo.ofStrings("unknown", "unknown", "unknown");
        }
    }

    public java.util.List<Integer> isoCodes() { return camera.isoCodes(); }

    @Override
    public void setIso(int rawValue) {
        camera.setIso(rawValue);
    }

    @Override
    public void setShutterSpeed(int rawValue) {
        camera.setShutterSpeed(rawValue);
    }

    @Override
    public void setAperture(int rawValue) {
        camera.setAperture(rawValue);
    }

    /**
     * Maps focus steps (1+) to Canon magnitude (1-3).
     * Small steps=1, medium steps=2-5, large steps=6+.
     */
    private static int mapStepsToMagnitude(int steps) {
        if (steps <= 1) return 1;
        if (steps <= 5) return 2;
        return 3;
    }

    /** Returns the underlying PtpCamera. */
    /** A local transport flag; checking it performs no camera I/O. */
    public boolean isTransportOpen() { return camera.getSession().getTransport().isOpen(); }

    public PtpCamera getCamera() {
        return camera;
    }
}
