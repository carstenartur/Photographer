package com.photographer.ptp.backend;

import com.photographer.focusstack.common.camera.CameraCapabilitySnapshot;
import com.photographer.focusstack.common.camera.CameraCapabilitySnapshot.Capability;
import com.photographer.ptp.core.PtpDeviceInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** DeviceInfo evidence only. No command probing or inference about executable operations. */
final class PtpSnapshot {
    private PtpSnapshot() {}

    static CameraCapabilitySnapshot from(PtpDeviceInfo info) {
        List<Capability> rows = new ArrayList<>();
        append(rows, "operation", info.operationsSupported());
        append(rows, "event", info.eventsSupported());
        append(rows, "property", info.devicePropertiesSupported());
        append(rows, "capture-format", info.captureFormats());
        append(rows, "image-format", info.imageFormats());
        return new CameraCapabilitySnapshot(info.model(), info.deviceVersion(), false, rows, List.of(), null);
    }

    private static void append(List<Capability> rows, String kind, int[] codes) {
        Arrays.stream(codes).filter(code -> code >= 0 && code <= 0xffff).distinct().sorted()
                .forEach(code -> rows.add(new Capability(
                        String.format(Locale.ROOT, "ptp-%s-%04x", kind, code), true, false,
                        CameraCapabilitySnapshot.Availability.ADVERTISED_ONLY,
                        Set.of(), Set.of(), false, null)));
    }
}
