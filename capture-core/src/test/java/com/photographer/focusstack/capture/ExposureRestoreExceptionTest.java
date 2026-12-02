package com.photographer.focusstack.capture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExposureRestoreExceptionTest {
    @Test
    void findsWrappedAndSuppressedRestorationFailuresWithoutLoopingOnCycles() {
        var cancelled = new java.util.concurrent.CancellationException("Stopped");
        var restore = new ExposureRestoreException(new IllegalStateException("Device disconnected"));
        cancelled.addSuppressed(restore);
        assertTrue(ExposureRestoreException.occurred(new RuntimeException(cancelled)));
        var first = new RuntimeException();
        var second = new RuntimeException(first);
        first.addSuppressed(second);
        assertFalse(ExposureRestoreException.occurred(first));
        assertFalse(ExposureRestoreException.occurred(null));
    }
}
