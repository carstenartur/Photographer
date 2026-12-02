package com.photographer.ptp.session;

import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.core.PtpException;
import com.photographer.ptp.usb.PtpTransport;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/** A session owns one physical transport. Every complete transaction uses its same reentrant lock. */
final class SessionTransport implements PtpTransport {
    private final PtpTransport delegate;
    private final ReentrantLock ownership = new ReentrantLock(true);

    SessionTransport(PtpTransport delegate) { this.delegate = delegate; }

    void acquire() {
        try {
            ownership.lockInterruptibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new PtpException("Camera operation interrupted before transport access", interrupted);
        }
    }

    void release() { ownership.unlock(); }

    void drain() {
        ownership.lock();
        ownership.unlock();
    }

    <T> T call(Supplier<T> operation) {
        acquire();
        try { return operation.get(); }
        finally { release(); }
    }

    <T> T callBefore(long deadlineNanos, Supplier<T> operation) {
        try {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0 || !ownership.tryLock(remaining, TimeUnit.NANOSECONDS)) {
                throw new PtpException("Deadline expired waiting for PTP transaction ownership");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new PtpException("Camera operation interrupted before transport access", interrupted);
        }
        try { return operation.get(); }
        finally { release(); }
    }

    @Override public PtpContainer execute(PtpContainer request) {
        return call(() -> delegate.execute(request));
    }

    @Override public PtpContainer executeWithData(PtpContainer request, byte[] data) {
        return call(() -> delegate.executeWithData(request,data));
    }

    @Override public DataResponse executeReceiveData(PtpContainer request) {
        return call(() -> delegate.executeReceiveData(request));
    }

    @Override public DataResponse executeReceiveBounded(PtpContainer request, int maxPayload) {
        return call(() -> delegate.executeReceiveBounded(request,maxPayload));
    }

    @Override public boolean supportsDeadlineIo() { return delegate.supportsDeadlineIo(); }

    @Override public PtpContainer executeBounded(PtpContainer request, long deadlineNanos) {
        return callBefore(deadlineNanos, () -> delegate.executeBounded(request, deadlineNanos));
    }

    @Override public PtpContainer executeWithDataBounded(
            PtpContainer request, byte[] data, int maxPayload, long deadlineNanos) {
        return callBefore(deadlineNanos,
                () -> delegate.executeWithDataBounded(request, data, maxPayload, deadlineNanos));
    }

    @Override public DataResponse executeReceiveBounded(
            PtpContainer request, int maxPayload, long deadlineNanos) {
        return callBefore(deadlineNanos,
                () -> delegate.executeReceiveBounded(request, maxPayload, deadlineNanos));
    }

    @Override public PtpContainer readEvent(long timeoutMs) {
        return call(() -> delegate.readEvent(timeoutMs));
    }

    @Override public boolean supportsBoundedReceive() { return delegate.supportsBoundedReceive(); }
    @Override public boolean isOpen() { return delegate.isOpen(); }

    @Override public void open() {
        acquire();
        try { delegate.open(); }
        finally { release(); }
    }

    @Override public void close() {
        ownership.lock();
        try { delegate.close(); }
        finally { release(); }
    }
}
