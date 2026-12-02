package com.photographer.ptp.session;

import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.mock.MockPtpTransport;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class EventLoopOwnershipTest {
    @Test void directSessionReadsShareTheSameEventOwnershipBoundary() throws Exception {
        var insidePoll = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var storage = new CountDownLatch(1);
        var transport = new MockPtpTransport() {
            @Override public DataResponse executeReceiveData(PtpContainer request) {
                if (request.code() == com.photographer.ptp.canon.CanonConstants.OC_EOS_GET_EVENT) {
                    insidePoll.countDown();
                    try { unblock.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                } else storage.countDown();
                return super.executeReceiveData(request);
            }
        };
        transport.open();
        var session = new PtpSession(transport);
        var loop = new EventLoop(session);
        loop.setCanonMode(true);
        loop.start();
        try {
            assertTrue(insidePoll.await(2, TimeUnit.SECONDS));
            var statusReader = Thread.ofVirtual().start(() -> {
                started.countDown();
                session.getStorageIds();
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(storage.await(150, TimeUnit.MILLISECONDS));
            unblock.countDown();
            assertTrue(storage.await(2,TimeUnit.SECONDS));
            statusReader.join(2000);
        } finally {
            unblock.countDown();
            loop.stop();
            transport.close();
        }
    }

    @Test void foregroundOperationWaitsForInFlightEventAndNestedOperationsKeepPollingExcluded() throws Exception {
        var insidePoll = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var foregroundStarted = new CountDownLatch(1);
        var foregroundEntered = new CountDownLatch(1);
        var releaseForeground = new CountDownLatch(1);
        var secondPoll = new CountDownLatch(1);
        var pollCount = new AtomicInteger();
        var transport = new MockPtpTransport() {
            @Override public DataResponse executeReceiveData(PtpContainer request) {
                if (pollCount.incrementAndGet() == 1) {
                    insidePoll.countDown();
                    try { unblock.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                } else secondPoll.countDown();
                return super.executeReceiveData(request);
            }
        };
        transport.open();
        var loop = new EventLoop(new PtpSession(transport));
        loop.setCanonMode(true);
        loop.start();
        try {
            assertTrue(insidePoll.await(2, TimeUnit.SECONDS));
            var owner = Thread.ofVirtual().start(() -> {
                foregroundStarted.countDown();
                loop.suspend();
                try {
                    loop.suspend();
                    loop.resume();
                    foregroundEntered.countDown();
                    releaseForeground.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally { loop.resume(); }
            });
            assertTrue(foregroundStarted.await(2, TimeUnit.SECONDS));
            assertFalse(foregroundEntered.await(150, TimeUnit.MILLISECONDS));
            unblock.countDown();
            assertTrue(foregroundEntered.await(2, TimeUnit.SECONDS));
            assertFalse(secondPoll.await(650, TimeUnit.MILLISECONDS));
            releaseForeground.countDown();
            owner.join(2000);
            assertTrue(secondPoll.await(2, TimeUnit.SECONDS));
        } finally {
            unblock.countDown();
            releaseForeground.countDown();
            loop.stop();
            transport.close();
        }
    }
}
