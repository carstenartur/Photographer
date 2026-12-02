package com.photographer.extension;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;

class TcpFrameTransportTest {
    private static final byte[] REQUEST = Wire.encode(false, 7, 1, new byte[0], new byte[32]);

    @Test
    void rejectsOversizeFromTheHeaderWithNoBodyAvailable() throws Exception {
        byte[] response = Wire.encode(true, 7, 1, new byte[0], new byte[32]);
        ByteBuffer.wrap(response).putInt(12, 4097);
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             var transport = TcpFrameTransport.connect(server.getInetAddress().getHostAddress(), server.getLocalPort(),
                     Duration.ofSeconds(2))) {
            var release = new CountDownLatch(1);
            var peer = new FutureTask<Void>(() -> {
                try (var socket = server.accept()) {
                    assertArrayEquals(REQUEST, socket.getInputStream().readNBytes(REQUEST.length));
                    socket.getOutputStream().write(response, 0, 16);
                    release.await();
                }
                return null;
            });
            Thread.ofVirtual().start(peer);
            try {
                IOException failure = assertThrows(IOException.class, () -> transport.exchange(REQUEST));
                assertFalse(failure instanceof SocketTimeoutException);
            } finally {
                release.countDown();
            }
            peer.get();
        }
    }

    @Test
    void partialResponseCannotExtendTheExchangeDeadline() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             var transport = TcpFrameTransport.connect(server.getInetAddress().getHostAddress(), server.getLocalPort(),
                     Duration.ofMillis(300))) {
            var release = new CountDownLatch(1);
            var peer = new FutureTask<Void>(() -> {
                try (var socket = server.accept()) {
                    assertArrayEquals(REQUEST, socket.getInputStream().readNBytes(REQUEST.length));
                    socket.getOutputStream().write('P');
                    release.await();
                }
                return null;
            });
            Thread.ofVirtual().start(peer);
            try {
                assertThrows(SocketTimeoutException.class, () -> transport.exchange(REQUEST));
            } finally {
                release.countDown();
            }
            peer.get();
        }
    }
}
