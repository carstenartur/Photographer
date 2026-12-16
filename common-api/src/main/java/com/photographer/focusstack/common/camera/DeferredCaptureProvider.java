package com.photographer.focusstack.common.camera;

import java.util.function.Consumer;

/**
 * Optional, synchronous capture to camera storage under the caller's exclusive camera lease.
 * The caller drives focus and exposure between triggers and restores settings. Preparation
 * checks the transport and snapshots the card without firing the shutter.
 */
public interface DeferredCaptureProvider {
    DeferredSequence prepareDeferredCapture(int expectedFrames, boolean preferRaw);

    interface DeferredSequence extends AutoCloseable {
        /** Release once without AF, waiting for evidence of a distinct shot before returning. */
        void trigger();

        /**
         * Finish a complete sequence or a deliberately shortened prefix. Verify the media
         * against the observed shots and deliver one original per trigger, in order, once.
         * An uncertain shutter outcome invalidates the association and must not be retried.
         */
        void transfer(Consumer<CaptureResult> sink);

        /** No additional shutter, transfer or deletion. Untransferred originals stay on the card. */
        @Override void close();
    }
}
