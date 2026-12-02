package com.photographer.extension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionClientTest {
    private static final TargetIdentity TARGET = new TargetIdentity("PhotographerReference", "posix-v1", "native-dso-v1");
    private static final byte[] KEY = new byte[32];

    @TempDir Path temp;

    @Test
    void refusesHostReferenceDeploymentWithoutOptIn() throws IOException {
        var runtime = new Reference();
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrows(IOException.class, () -> client.deploy(sample(TARGET), false));
        }
        assertEquals(List.of(1, 7), runtime.requests);
    }

    @Test
    void refusesTargetMismatchBeforeBegin() throws IOException {
        var runtime = new Reference();
        var wrong = new TargetIdentity(TARGET.model(), "other-firmware", TARGET.architecture());
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrows(IOException.class, () -> client.deploy(sample(wrong), true));
        }
        assertEquals(List.of(1, 7), runtime.requests);
    }

    @Test
    void reportsAnUncertainStartAndNeverReplaysIt() throws IOException {
        var runtime = new Reference();
        runtime.loseStart = true;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrows(ExtensionClient.ActivationUncertainException.class, () -> client.deploy(sample(TARGET), true));
            assertTrue(runtime.closed);
            assertThrows(IOException.class, client::status);
        }
        assertEquals(List.of(1, 7, 2, 3, 4, 5), runtime.requests);
    }

    @Test
    void closesWhenTheHelloTagIsWrong() {
        var runtime = new Reference();
        byte[] wrong = KEY.clone();
        wrong[0] = 1;
        assertThrows(IOException.class, () -> ExtensionClient.connect(runtime, wrong));
        assertTrue(runtime.closed);
    }

    @Test
    void closesWhenSuccessfulStopStillReportsActive() throws IOException {
        var runtime = new Reference();
        runtime.stopState = 3;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            client.deploy(sample(TARGET), true);
            assertThrows(IOException.class, client::stop);
            assertTrue(runtime.closed);
        }
    }

    @Test
    void closesWhenSuccessfulStopDiscardsTheActiveModule() throws IOException {
        var runtime = new Reference();
        runtime.stopState = 0;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            client.deploy(sample(TARGET), true);
            assertThrows(IOException.class, client::stop);
            assertTrue(runtime.closed);
        }
    }

    @Test
    void closesWhenSuccessfulStopChangesTheStagedModuleId() throws IOException {
        var runtime = new Reference();
        runtime.stopModuleId = "replacement";
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            client.deploy(sample(TARGET), true);
            assertThrows(IOException.class, client::stop);
            assertTrue(runtime.closed);
        }
    }

    @Test
    void closesWhenSuccessfulStopChangesTheStagedImageDigest() throws IOException {
        var runtime = new Reference();
        runtime.changeStopDigest = true;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            client.deploy(sample(TARGET), true);
            assertThrows(IOException.class, client::stop);
            assertTrue(runtime.closed);
        }
    }

    @Test
    void closesWhenStopContradictsTheReceivingState() throws IOException {
        var runtime = new Reference();
        runtime.state = 1;
        runtime.received = 3;
        runtime.declared = 3;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrows(IOException.class, client::stop);
            assertTrue(runtime.closed);
        }
    }

    @Test
    void stopLeavesEmptyRuntimeEmpty() throws IOException {
        var runtime = new Reference();
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertEquals(RuntimeInfo.State.EMPTY, client.stop().state());
            assertFalse(runtime.closed);
        }
    }

    @Test
    void stopPreservesTheModuleWhenUnloadingAndWhenAlreadyReady() throws IOException {
        var runtime = new Reference();
        ModulePackage module = sample(TARGET);
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            client.deploy(module, true);
            for (int attempt = 0; attempt < 2; attempt++) {
                RuntimeInfo stopped = client.stop();
                assertEquals(RuntimeInfo.State.READY, stopped.state());
                assertEquals(module.moduleId(), stopped.moduleId());
                assertArrayEquals(module.imageDigest(), stopped.imageDigest());
                assertEquals(module.imageLength(), stopped.declaredBytes());
                assertEquals(module.imageLength(), stopped.receivedBytes());
            }
        }
    }

    @Test
    void propagatesAnAuthenticatedStopPlatformErrorWithRetainedFault() throws IOException {
        var runtime = new Reference();
        runtime.stopResult = 8;
        runtime.stopState = 4;
        ModulePackage module = sample(TARGET);
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            client.deploy(module, true);
            var failure = assertThrows(ExtensionClient.CommandRejectedException.class, client::stop);
            assertEquals(ExtensionClient.Result.PLATFORM_ERROR, failure.result());
            assertEquals(RuntimeInfo.State.FAULT, failure.runtimeInfo().state());
            assertArrayEquals(module.imageDigest(), failure.runtimeInfo().imageDigest());
            assertFalse(runtime.closed);
            runtime.stopResult = 0;
            runtime.stopState = 2;
            assertEquals(RuntimeInfo.State.READY, client.stop().state());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"empty", "ready", "moduleId", "digest", "size"})
    void closesWhenStopPlatformErrorDoesNotRetainTheModuleInFault(String contradiction) throws IOException {
        var runtime = new Reference(3);
        runtime.stopResult = 8;
        runtime.stopState = 4;
        switch (contradiction) {
            case "empty" -> runtime.stopState = 0;
            case "ready" -> runtime.stopState = 2;
            case "moduleId" -> runtime.stopModuleId = "replacement";
            case "digest" -> runtime.changeStopDigest = true;
            case "size" -> runtime.changeStopSize = true;
            default -> throw new AssertionError(contradiction);
        }
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrowsExactly(IOException.class, client::stop);
            assertTrue(runtime.closed);
            assertThrows(IOException.class, client::status);
        }
    }

    @Test
    void preservesAnAuthenticatedStopRejectionWhileReceiving() throws IOException {
        var runtime = new Reference(1);
        runtime.stopResult = 2;
        runtime.stopState = 1;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            var failure = assertThrows(ExtensionClient.CommandRejectedException.class, client::stop);
            assertEquals(ExtensionClient.Result.INVALID_STATE, failure.result());
            assertEquals(RuntimeInfo.State.RECEIVING, failure.runtimeInfo().state());
            assertEquals("sample", failure.runtimeInfo().moduleId());
            assertFalse(runtime.closed);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 4})
    void closesWhenSuccessfulAbortDiscardsALiveModule(int priorState) throws IOException {
        var runtime = new Reference(priorState);
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrowsExactly(IOException.class, client::abort);
            assertTrue(runtime.closed);
            assertThrows(IOException.class, client::status);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void acceptsAbortFromAnEmptyOrStagedRuntime(int priorState) throws IOException {
        var runtime = new Reference(priorState);
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertEquals(RuntimeInfo.State.EMPTY, client.abort().state());
            assertFalse(runtime.closed);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 4})
    void preservesAnAuthenticatedAbortRejectionWithAnUnchangedLiveModule(int priorState) throws IOException {
        var runtime = new Reference(priorState);
        runtime.abortResult = 2;
        runtime.abortState = priorState;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            RuntimeInfo before = client.status();
            var failure = assertThrows(ExtensionClient.CommandRejectedException.class, client::abort);
            assertEquals(ExtensionClient.Result.INVALID_STATE, failure.result());
            RuntimeInfo retained = failure.runtimeInfo();
            assertEquals(before.state(), retained.state());
            assertEquals(before.moduleId(), retained.moduleId());
            assertArrayEquals(before.imageDigest(), retained.imageDigest());
            assertFalse(runtime.closed);
        }
    }

    @Test
    void closesWhenRejectedAbortClaimsTheLiveModuleWasDiscarded() throws IOException {
        var runtime = new Reference(3);
        runtime.abortResult = 2;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrowsExactly(IOException.class, client::abort);
            assertTrue(runtime.closed);
        }
    }

    @Test
    void closesWhenSuccessfulAbortStillReportsReady() throws IOException {
        var runtime = new Reference();
        runtime.abortState = 2;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            client.deploy(sample(TARGET), true);
            assertEquals(RuntimeInfo.State.READY, client.stop().state());
            assertThrows(IOException.class, client::abort);
            assertTrue(runtime.closed);
        }
    }

    @Test
    void treatsRejectedStartWithAnActiveModuleAsUncertain() throws IOException {
        var runtime = new Reference();
        runtime.startResult = 8;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            assertThrows(ExtensionClient.ActivationUncertainException.class, () -> client.deploy(sample(TARGET), true));
            assertTrue(runtime.closed);
            assertThrows(IOException.class, client::status);
        }
        assertEquals(List.of(1, 7, 2, 3, 4, 5), runtime.requests);
    }

    @Test
    void propagatesAnAuthenticatedPlatformErrorWithRetainedFault() throws IOException {
        var runtime = new Reference();
        runtime.startResult = 8;
        runtime.startState = 4;
        try (var client = ExtensionClient.connect(runtime, KEY)) {
            var failure = assertThrows(ExtensionClient.CommandRejectedException.class,
                    () -> client.deploy(sample(TARGET), true));
            assertEquals(ExtensionClient.Result.PLATFORM_ERROR, failure.result());
            assertEquals(RuntimeInfo.State.FAULT, failure.runtimeInfo().state());
            assertFalse(runtime.closed);
            assertEquals(RuntimeInfo.State.FAULT, client.status().state());
        }
    }

    private ModulePackage sample(TargetIdentity target) throws IOException {
        return ModulePackage.create(target, "sample", Files.writeString(temp.resolve("image"), "abc"));
    }

    /** In-memory transport simulates wire replies and a link that drops the START response. */
    private static final class Reference implements FrameTransport {
        private final List<Integer> requests = new ArrayList<>();
        private byte[] sessionKey;
        private byte[] imageDigest = new byte[32];
        private boolean loseStart;
        private boolean closed;
        private int received;
        private int declared;
        private int state;
        private int startResult;
        private int startState = 3;
        private int stopResult;
        private int stopState = -1;
        private String moduleId = "sample";
        private String stopModuleId;
        private boolean changeStopDigest;
        private boolean changeStopSize;
        private int abortResult;
        private int abortState;

        Reference() {}

        Reference(int state) {
            this.state = state;
            if (state != 0) {
                declared = 3;
                received = state == 1 ? 1 : 3;
                imageDigest[0] = 7;
            }
        }

        @Override public byte[] exchange(byte[] request) throws IOException {
            var header = ByteBuffer.wrap(request);
            int operation = Short.toUnsignedInt(header.getShort(6));
            int sequence = header.getInt(8);
            requests.add(operation);
            assertEquals(requests.size() - 1, sequence);
            if (operation == 1) {
                byte[] clientNonce = Wire.decode(request, false, 1, 0, KEY);
                byte[] serverNonce = new byte[32];
                serverNonce[0] = 7;
                sessionKey = Wire.sessionKey(KEY, clientNonce, serverNonce);
                byte[] response = ByteBuffer.allocate(212).putInt(0).put(serverNonce).put(info(state)).array();
                return Wire.encode(true, 1, 0, response, sessionKey);
            }
            byte[] payload = Wire.decode(request, false, operation, sequence, sessionKey);
            if (operation == 5 && loseStart) throw new IOException("lost START response");
            state = switch (operation) {
                case 2 -> {
                    imageDigest = java.util.Arrays.copyOfRange(payload, 128, 160);
                    declared = ByteBuffer.wrap(payload).getInt(8);
                    yield 1;
                }
                case 3 -> {
                    assertEquals(received, ByteBuffer.wrap(payload).getInt());
                    received += payload.length - 4;
                    yield 1;
                }
                case 4 -> 2;
                case 5 -> startState;
                case 6 -> {
                    if (stopModuleId != null) moduleId = stopModuleId;
                    if (changeStopDigest) imageDigest[0] ^= 1;
                    if (changeStopSize) {
                        received++;
                        declared++;
                    }
                    if (stopState >= 0) yield stopState;
                    yield state == 0 ? 0 : 2;
                }
                case 7 -> state;
                case 8 -> abortState;
                default -> throw new AssertionError(operation);
            };
            int result = switch (operation) {
                case 5 -> startResult;
                case 6 -> stopResult;
                case 8 -> abortResult;
                default -> 0;
            };
            return Wire.encode(true, operation, sequence,
                    ByteBuffer.allocate(180).putInt(result).put(info(state)).array(), sessionKey);
        }

        private byte[] info(int state) {
            var info = ByteBuffer.allocate(176);
            info.putInt(1048576).putInt(1024).putInt(state).putInt(1).putShort((short) 1).putShort((short) 0);
            field(info, TARGET.model(), 32);
            field(info, TARGET.firmware(), 32);
            field(info, TARGET.architecture(), 16);
            field(info, state == 0 ? "" : moduleId, 32);
            return info.putInt(state == 0 ? 0 : received).putInt(state == 0 ? 0 : declared).putInt(0)
                    .put(state == 0 ? new byte[32] : imageDigest).array();
        }

        private static void field(ByteBuffer buffer, String value, int width) {
            int end = buffer.position() + width;
            buffer.put(value.getBytes(StandardCharsets.US_ASCII)).position(end);
        }

        @Override public void close() { closed = true; }
    }
}
