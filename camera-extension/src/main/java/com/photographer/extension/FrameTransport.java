package com.photographer.extension;

import java.io.IOException;

/** One ordered extension link with at most one frame exchange in progress. */
public interface FrameTransport extends AutoCloseable {
    byte[] exchange(byte[] request) throws IOException;

    @Override
    void close() throws IOException;
}
