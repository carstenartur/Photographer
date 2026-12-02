package com.photographer.ptp.session;

import com.photographer.ptp.core.PtpConstants;
import com.photographer.ptp.core.PtpContainer;
import com.photographer.ptp.core.PtpException;
import com.photographer.ptp.mock.MockPtpTransport;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BoundedExchangeTest {
    @Test
    void boundedOpenDoesNotAdoptOrCloseAnExistingSession() {
        var operations = new ArrayList<Integer>();
        var transport = new MockPtpTransport() {
            @Override public boolean supportsDeadlineIo() { return true; }

            @Override public PtpContainer executeBounded(PtpContainer request, long deadlineNanos) {
                operations.add(request.code());
                return PtpContainer.createResponse(
                        PtpConstants.RC_SESSION_ALREADY_OPEN, request.transactionId());
            }
        };
        transport.open();
        var session = new PtpSession(transport);
        Duration timeout = Duration.ofSeconds(1);
        assertEquals(1, session.nextTransactionId());
        assertThrows(PtpException.class, () -> session.openBounded(timeout));
        assertEquals(2, session.nextTransactionId());
        assertFalse(session.isOpen());
        session.closeBounded(timeout);
        assertEquals(List.of(PtpConstants.OP_OPEN_SESSION), operations);
    }

    @Test
    void boundedReopenStartsTheNewSessionsTransactionsAtOne() {
        var commands = new ArrayList<PtpContainer>();
        var transport = new MockPtpTransport() {
            @Override public boolean supportsDeadlineIo() { return true; }

            @Override public PtpContainer executeBounded(PtpContainer request, long deadlineNanos) {
                return execute(request);
            }

            @Override public PtpContainer execute(PtpContainer request) {
                commands.add(request);
                return PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId());
            }
        };
        transport.open();
        var session = new PtpSession(transport);
        Duration timeout = Duration.ofSeconds(1);
        for (int cycle = 0; cycle < 2; cycle++) {
            session.openBounded(timeout);
            session.executeOperation(PtpConstants.OP_GET_STORAGE_IDS);
            session.closeBounded(timeout);
        }
        assertEquals(List.of(PtpConstants.OP_OPEN_SESSION, PtpConstants.OP_GET_STORAGE_IDS,
                PtpConstants.OP_CLOSE_SESSION, PtpConstants.OP_OPEN_SESSION, PtpConstants.OP_GET_STORAGE_IDS,
                PtpConstants.OP_CLOSE_SESSION), commands.stream().map(PtpContainer::code).toList());
        assertEquals(List.of(0, 1, 2, 0, 1, 2), commands.stream().map(PtpContainer::transactionId).toList());
    }

    @Test
    void boundedExchangeRejectsNonOperationCodesBeforeAccessingTransport() {
        var session = new PtpSession(new MockPtpTransport());
        Duration timeout = Duration.ofSeconds(1);
        byte[] request = {1};
        assertThrows(IllegalArgumentException.class,
                () -> session.exchangeBounded(0xAB01, 0x9E42, request, 100, timeout));
        assertThrows(IllegalArgumentException.class,
                () -> session.exchangeBounded(0x9E41, 0xC001, request, 100, timeout));
    }

    @Test
    void ordinaryTransactionsCannotInterleaveTheBoundedExchange() throws Exception {
        var operations = new ArrayList<Integer>();
        var insideWrite = new CountDownLatch(1);
        var releaseWrite = new CountDownLatch(1);
        var transport = new MockPtpTransport() {
            @Override public boolean supportsDeadlineIo() { return true; }

            @Override public PtpContainer executeWithDataBounded(PtpContainer request, byte[] data,
                                                                 int maxPayload, long deadlineNanos) {
                operations.add(request.code());
                insideWrite.countDown();
                try {
                    assertTrue(releaseWrite.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
                return PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId());
            }

            @Override public DataResponse executeReceiveBounded(PtpContainer request, int maxPayload,
                                                                 long deadlineNanos) {
                operations.add(request.code());
                return new DataResponse(new byte[] {1},
                        PtpContainer.createResponse(PtpConstants.RC_OK, request.transactionId()));
            }

            @Override public PtpContainer execute(PtpContainer request) {
                operations.add(request.code());
                return super.execute(request);
            }
        };
        transport.open();
        var session = new PtpSession(transport);
        session.open();
        var exchange = new FutureTask<>(() ->
                session.exchangeBounded(0x9E41, 0x9E42, new byte[] {1}, 100, Duration.ofSeconds(5)));
        Thread.ofVirtual().start(exchange);
        var ordinary = new FutureTask<>(() -> session.executeOperation(PtpConstants.OP_GET_STORAGE_IDS));
        try {
            assertTrue(insideWrite.await(5, TimeUnit.SECONDS));
            Thread.ofVirtual().start(ordinary);
            assertThrows(java.util.concurrent.TimeoutException.class, () -> ordinary.get(100, TimeUnit.MILLISECONDS));
            assertThrows(PtpException.class, () ->
                    session.exchangeBounded(0x9E41, 0x9E42, new byte[] {1}, 100, Duration.ofMillis(10)));
        } finally {
            releaseWrite.countDown();
        }
        assertArrayEquals(new byte[] {1}, exchange.get(5, TimeUnit.SECONDS));
        ordinary.get(5, TimeUnit.SECONDS);
        assertEquals(List.of(PtpConstants.OP_OPEN_SESSION, 0x9E41, 0x9E42, PtpConstants.OP_GET_STORAGE_IDS),
                operations);
    }
}
