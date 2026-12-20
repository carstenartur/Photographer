package com.photographer.focusstack.analysis.service;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MetricDepthTest {
    @Test void boundedReverseSweep() {
        var c = new MetricDepth.Calibration("lens", List.of(3., 2., 1.), 0.02);
        float[] p = {2, 1, 2, 2.5f, Float.NaN};
        float[] q = {1, 1, 0, 1, 1};
        var map = MetricDepth.convert(c, "lens", 5, 1, p, q, 0.25);
        assertEquals(1.73, map.lower()[0], 1e-8);
        assertEquals(2.27, map.upper()[0], 1e-8);
        assertEquals(1.5, map.z()[3]);
        assertEquals(0.45, map.project(3,0,10,10,0,0).x(), 1e-8);
        for (int i : new int[]{1,2,4}) assertTrue(Double.isNaN(map.z()[i]));
        assertThrows(IllegalArgumentException.class, () -> map.project(1,0,10,10,0,0));
        assertThrows(IllegalArgumentException.class, () -> MetricDepth.convert(c,"other",5,1,p,q,0));
        assertThrows(IllegalArgumentException.class, () -> new MetricDepth.Calibration("x",List.of(1.,1.),0));
    }
}
