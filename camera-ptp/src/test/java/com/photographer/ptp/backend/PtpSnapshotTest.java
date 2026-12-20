package com.photographer.ptp.backend;

import com.photographer.ptp.core.PtpDeviceInfo;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PtpSnapshotTest {
    @Test
    void reportsDistinctCodesWithoutPrivateFieldsOrControlClaims() {
        var info = new PtpDeviceInfo(100, 1, 0, "private", 0, new int[]{0x9010, 0x1001, 0x9010},
                new int[]{0x4002}, new int[]{0x5001}, new int[0], new int[]{0x3801},
                "vendor", "G5", "1.1", "secret");
        var snapshot = PtpSnapshot.from(info);
        assertEquals(List.of("ptp-operation-1001", "ptp-operation-9010", "ptp-event-4002",
                "ptp-property-5001", "ptp-image-format-3801"),
                snapshot.capabilities().stream().map(row -> row.id()).toList());
        assertTrue(snapshot.capabilities().stream().allMatch(row -> row.advertised() && !row.implemented()));
        assertFalse(snapshot.toString().contains("secret"));
        assertFalse(snapshot.toString().contains("private"));
    }
}
