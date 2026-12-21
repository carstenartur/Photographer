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

    record Exposure(int iso, double aperture) {}
    default Exposure current() {
        var settings = settings();
        return new Exposure(settings.iso(), settings.aperture());
    }
    Set<Integer> isoChoices();
    void iso(int value);
    Settings settings();
    void shutter(String value);

    static CalibrationExposure forCamera(CameraBackend camera) {
        if (camera instanceof CalibrationExposure exposure) return exposure;
        if (!(camera instanceof PtpCameraBackend ptp)) {
            throw new IllegalArgumentException("Calibration needs Canon CCAPI or Canon USB exposure control");
        }
        var codes = new LinkedHashMap<String,Integer>();
        for (int code = 0x20; code <= 0x98; code++) {
            var label = CanonPropertyDecoder.decodeShutterSpeed(code);
            if (label.startsWith("1/") || label.endsWith("\"")) codes.put(label, code);
        }
        return new CalibrationExposure() {
            private java.util.Map<Integer,Integer> isoMap() {
                var values = new LinkedHashMap<Integer,Integer>();
                for (int code : ptp.isoCodes()) {
                    String value = CanonPropertyDecoder.decodeIso(code);
                    if (value.matches("[1-9][0-9]{0,5}")) values.put(Integer.valueOf(value), code);
                }
                return values;
            }
            public Set<Integer> isoChoices() { return isoMap().keySet(); }
            public void iso(int value) {
                var code = isoMap().get(value);
                if (code == null) throw new IllegalArgumentException("USB camera did not advertise ISO " + value);
                camera.setIso(code);
            }
            public Exposure current() {
                var info = camera.getExposureInfo();
                return new Exposure(Integer.parseInt(info.iso()), Double.parseDouble(info.aperture().replaceFirst("^f/?", "")));
            }
            public Settings settings() {
                var info = camera.getExposureInfo();
                return Settings.parse(info.shutterSpeed(), info.iso(), info.aperture(), codes.keySet());
            }
            public void shutter(String value) { camera.setShutterSpeed(codes.get(value)); }
        };
    }
}
