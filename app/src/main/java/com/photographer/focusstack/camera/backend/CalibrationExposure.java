package com.photographer.focusstack.camera.backend;

import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.ptp.backend.PtpCameraBackend;
import com.photographer.ptp.canon.CanonPropertyDecoder;
import java.util.LinkedHashMap;
import java.util.Set;

public interface CalibrationExposure {
    record Settings(String shutter, int iso, double aperture, Set<String> choices) {
        static Settings parse(String shutter, String iso, String aperture, Set<String> choices) {
            if (iso == null || !iso.matches("[1-9][0-9]{0,5}") || aperture == null
                    || !aperture.matches("f/?[0-9]{1,2}(\\.[0-9]+)?") || !choices.contains(shutter)) {
                throw new IllegalArgumentException("Use manual exposure, fixed ISO and a supported shutter speed");
            }
            return new Settings(shutter, Integer.parseInt(iso),
                    Double.parseDouble(aperture.replaceFirst("^f/?", "")), Set.copyOf(choices));
        }
    }

    Settings settings();
    void shutter(String value);

    static CalibrationExposure forCamera(CameraBackend camera) {
        if (camera instanceof CalibrationExposure exposure) return exposure;
        if (!(camera instanceof PtpCameraBackend)) {
            throw new IllegalArgumentException("Calibration needs Canon CCAPI or Canon USB exposure control");
        }
        var codes = new LinkedHashMap<String,Integer>();
        for (int code = 0x48; code <= 0x98; code++) {
            var label = CanonPropertyDecoder.decodeShutterSpeed(code);
            if (label.startsWith("1/")) codes.put(label, code);
        }
        return new CalibrationExposure() {
            public Settings settings() {
                var info = camera.getExposureInfo();
                return Settings.parse(info.shutterSpeed(), info.iso(), info.aperture(), codes.keySet());
            }
            public void shutter(String value) { camera.setShutterSpeed(codes.get(value)); }
        };
    }
}
