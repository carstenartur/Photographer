package com.photographer.extension;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Ordered TCP link with deadlines for endpoint resolution, connection, writes and reads. */
public final class TcpFrameTransport implements FrameTransport {
    private static final Duration MAX_TIMEOUT = Duration.ofMinutes(2);

    private final SocketChannel channel;
    private final Selector selector;
    private final SelectionKey key;
    private final long timeoutNanos;

    private TcpFrameTransport(SocketChannel channel, Selector selector, long timeoutNanos) throws IOException {
        this.channel = channel;
        this.selector = selector;
        this.timeoutNanos = timeoutNanos;
        channel.configureBlocking(false);
        this.key = channel.register(selector, 0);
    }

    public static TcpFrameTransport connect(String host, int port, Duration timeout) throws IOException {
        if (host == null || host.isBlank() || port < 1 || port > 65_535) {
            throw new IllegalArgumentException("An explicit TCP host and port are required");
        }
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("TCP timeout must be positive and at most two minutes");
        }
        long timeoutNanos = timeout.toNanos();
        long deadlineNanos = System.nanoTime() + timeoutNanos;
        InetAddress address = resolve(host, deadlineNanos);
        Selector selector = Selector.open();
        SocketChannel channel = null;
        try {
            channel = SocketChannel.open();
            var transport = new TcpFrameTransport(channel, selector, timeoutNanos);
            remaining(deadlineNanos);
            if (!channel.connect(new InetSocketAddress(address, port))) {
                do {
                    transport.await(SelectionKey.OP_CONNECT, deadlineNanos);
                    remaining(deadlineNanos);
                } while (!channel.finishConnect());
            }
            return transport;
        } catch (IOException | RuntimeException failure) {
            try (selector; SocketChannel partialChannel = channel) {
                throw failure;
            }
        }
    }

    @Override
    public synchronized byte[] exchange(byte[] request) throws IOException {
        Wire.checkFrame(request, false);
        long deadlineNanos = System.nanoTime() + timeoutNanos;
        try {
            var outgoing = ByteBuffer.wrap(request);
            while (outgoing.hasRemaining()) {
                remaining(deadlineNanos);
                if (channel.write(outgoing) == 0) await(SelectionKey.OP_WRITE, deadlineNanos);
            }

            byte[] header = new byte[Wire.HEADER_BYTES];
            read(ByteBuffer.wrap(header), deadlineNanos);
            int length = Wire.frameLength(header, true);
            byte[] reply = new byte[length];
            System.arraycopy(header, 0, reply, 0, header.length);
            read(ByteBuffer.wrap(reply, header.length, length - header.length), deadlineNanos);
            return reply;
        } catch (IOException failure) {
            try {
                close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private void read(ByteBuffer buffer, long deadlineNanos) throws IOException {
        while (buffer.hasRemaining()) {
            remaining(deadlineNanos);
            int count = channel.read(buffer);
            if (count < 0) throw new EOFException("TCP connection closed during the extension response");
            if (count == 0) await(SelectionKey.OP_READ, deadlineNanos);
        }
    }

    private void await(int operation, long deadlineNanos) throws IOException {
        key.interestOps(operation);
        long waitMillis = Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining(deadlineNanos)));
        selector.select(waitMillis);
        selector.selectedKeys().clear();
    }

    private static InetAddress resolve(String host, long deadlineNanos) throws IOException {
        var address = new FutureTask<>(() -> InetAddress.getByName(host));
        Thread.ofVirtual().name("extension-dns").start(address);
        try {
            return address.get(remaining(deadlineNanos), TimeUnit.NANOSECONDS);
        } catch (TimeoutException timedOut) {
            throw new SocketTimeoutException("TCP extension host resolution timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("TCP extension host resolution interrupted");
        } catch (ExecutionException failed) {
            throw new IOException("Unable to resolve TCP extension host", failed.getCause());
        } finally {
            address.cancel(true);
        }
    }

    private static long remaining(long deadlineNanos) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("TCP extension I/O interrupted");
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) throw new SocketTimeoutException("TCP extension I/O timed out");
        return remaining;
    }

    @Override
    public synchronized void close() throws IOException {
        try (selector) {
            channel.close();
        }
    }
}
