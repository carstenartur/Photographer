// SPDX-License-Identifier: MIT
package com.photographer.extension;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.EOFException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Runs the Java client against real native code; this is not camera evidence. */
@Timeout(30)
class NativeInteropIT {
    private static final TargetIdentity REFERENCE =
            new TargetIdentity("PhotographerReference", "posix-v1", "native-dso-v1");
    private static final int BEGIN = 2;
    private static final int WRITE = 3;
    private static final Duration TRANSACTION_TIMEOUT = Duration.ofSeconds(3);
    private static final Pattern PORT_LINE = Pattern.compile("(?m)^PCE_PORT=([0-9]+)$");
    @TempDir Path temporary;
    private byte[] key;
    private Path nativeDirectory;
    private Process reference;
    private int port;

    @BeforeEach
    void startReference() throws Exception {
        String configuredDirectory = System.getProperty("camera.extension.nativeDir");
        assertNotNull(configuredDirectory, "Native integration requires -Pcamera-extension-native");
        nativeDirectory = Path.of(configuredDirectory).toAbsolutePath();
        assertTrue(Files.isExecutable(nativeDirectory.resolve("pce-reference")));
        key = new byte[32];
        new SecureRandom().nextBytes(key);
        Path keyFile = temporary.resolve("controller.key");
        Files.createFile(keyFile, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------")));
        Files.write(keyFile, key);
        Path output = temporary.resolve("reference.out");
        Path error = temporary.resolve("reference.err");
        reference = new ProcessBuilder(nativeDirectory.resolve("pce-reference").toString(),
                "--port", "0", "--key-file", keyFile.toString())
                .redirectOutput(output.toFile()).redirectError(error.toFile()).start();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            var match = PORT_LINE.matcher(Files.readString(output));
            if (match.find()) {
                port = Integer.parseInt(match.group(1));
                assertTrue(port > 0 && port <= 65535);
                return;
            }
            if (!reference.isAlive()) break;
            Thread.sleep(10);
        }
        fail("Native reference did not start: " + Files.readString(error));
    }

    @AfterEach
    void stopReference() throws Exception {
        if (reference != null) {
            reference.destroy();
            if (!reference.waitFor(2, TimeUnit.SECONDS)) {
                reference.destroyForcibly();
                assertTrue(reference.waitFor(2, TimeUnit.SECONDS), "Native reference did not exit");
            }
        }
        if (key != null) Arrays.fill(key, (byte) 0);
    }

    @Test
    void actualModuleExecutesSurvivesReconnectAndUnloadsBeforeReplacement() throws Exception {
        ModulePackage first = sample("first");
        try (ExtensionClient client = connect()) {
            assertEquals(RuntimeInfo.Kind.HOST_REFERENCE, client.status().kind());
            assertEquals(RuntimeInfo.State.EMPTY, client.status().state());
            assertThrows(IOException.class, () -> client.deploy(first, false));
            assertEquals(RuntimeInfo.State.EMPTY, client.status().state());
            assertActive(client.deploy(first, true), first, "first");
        }
        try (ExtensionClient client = connect()) {
            assertActive(client.status(), first, "first");
            assertThrows(IOException.class, () -> client.deploy(sample("replacement"), true));
            assertActive(client.status(), first, "first");
            assertEquals(RuntimeInfo.State.READY, client.stop().state());
            ModulePackage replacement = sample("replacement");
            assertActive(client.deploy(replacement, true), replacement, "replacement");
            assertEquals(RuntimeInfo.State.READY, client.stop().state());
            assertEquals(RuntimeInfo.State.EMPTY, client.abort().state());
        }
    }

    @Test
    void wrongKeyAndWrongTargetNeverActivateAModule() throws Exception {
        byte[] wrongKey = key.clone();
        wrongKey[0] ^= 1;
        try (FrameTransport transport = transport()) {
            assertThrows(IOException.class, () -> ExtensionClient.connect(transport, wrongKey));
        }
        ModulePackage wrongTarget = ModulePackage.create(
                new TargetIdentity("OtherModel", "posix-v1", "native-dso-v1"),
                "wrong-target", nativeDirectory.resolve("sample-module.so"));
        RecordingTransport recording = new RecordingTransport(transport());
        try (ExtensionClient client = ExtensionClient.connect(recording, key)) {
            var rejected = assertThrows(IOException.class, () -> client.deploy(wrongTarget, true));
            assertTrue(rejected.getMessage().contains("does not match the authenticated target"),
                    rejected::getMessage);
            assertEquals(0, recording.beginCount, "Wrong target must be rejected before BEGIN");
            assertEquals(RuntimeInfo.State.EMPTY, client.status().state());
        }
    }

    @Test
    void lostStartAcknowledgementRequiresStatusReconciliation() throws Exception {
        ModulePackage module = sample("uncertain-start");
        RecordingTransport recording = new RecordingTransport(transport());
        recording.failAfterOperation = 5;
        try (ExtensionClient client = ExtensionClient.connect(recording, key)) {
            assertThrows(ExtensionClient.ActivationUncertainException.class,
                    () -> client.deploy(module, true));
            assertEquals(1, recording.startCount, "Client must not retry an uncertain START");
        }
        try (ExtensionClient client = connect()) {
            assertActive(client.status(), module, "uncertain-start");
            assertEquals(RuntimeInfo.State.READY, client.stop().state());
        }
    }

    @Test
    void incompleteUploadIsDiscardedOnDisconnect() throws Exception {
        RecordingTransport recording = new RecordingTransport(transport());
        recording.failAfterOperation = WRITE;
        try (ExtensionClient client = ExtensionClient.connect(recording, key)) {
            assertThrows(IOException.class, () -> client.deploy(sample("partial"), true));
            assertNotNull(recording.acknowledgedWrite, "Native runtime must acknowledge WRITE before disconnect");
            assertEquals(RuntimeInfo.State.RECEIVING, recording.acknowledgedWrite.state());
            assertTrue(recording.acknowledgedWrite.receivedBytes() > 0);
            assertEquals(0, recording.startCount);
        }
        try (ExtensionClient client = connect()) {
            assertEquals(RuntimeInfo.State.EMPTY, client.status().state());
        }
    }

    @Test
    void authenticatedTransferWithWrongImageDigestIsDiscarded() throws Exception {
        RecordingTransport recording = new RecordingTransport(transport());
        recording.corruptFirstWrite = true;
        try (ExtensionClient client = ExtensionClient.connect(recording, key)) {
            var rejected = assertThrows(ExtensionClient.CommandRejectedException.class,
                    () -> client.deploy(sample("corrupt-image"), true));
            assertEquals(ExtensionClient.Result.BAD_DIGEST, rejected.result());
            assertEquals(RuntimeInfo.State.EMPTY, rejected.runtimeInfo().state());
            assertEquals(RuntimeInfo.State.EMPTY, client.status().state());
            assertEquals(0, recording.startCount);
        }
    }

    @Test
    void immediateStartReplayReturnsCachedResponseButStaleReplayClosesSession() throws Exception {
        RecordingTransport recording = new RecordingTransport(transport());
        ModulePackage module = sample("replay");
        try (ExtensionClient client = ExtensionClient.connect(recording, key)) {
            assertActive(client.deploy(module, true), module, "replay");
            assertNotNull(recording.startRequest);
            assertArrayEquals(recording.startResponse,
                    recording.delegate.exchange(recording.startRequest));
            assertActive(client.status(), module, "replay");
            assertThrows(IOException.class,
                    () -> recording.delegate.exchange(recording.startRequest));
        }
        try (ExtensionClient client = connect()) {
            assertActive(client.status(), module, "replay");
            assertEquals(RuntimeInfo.State.READY, client.stop().state());
        }
    }

    @Test
    void reflectedServerResponseClosesSessionWithoutChangingActiveModule() throws Exception {
        ModulePackage module = sample("reflection");
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            socket.setSoTimeout(3000);
            RecordingTransport recording = new RecordingTransport(rawSocket(socket));
            try (ExtensionClient client = ExtensionClient.connect(recording, key)) {
                assertActive(client.deploy(module, true), module, "reflection");
                // Bypass Java's outbound validation. The reflected header alone must
                // be rejected, without waiting for or consuming a payload.
                socket.getOutputStream().write(recording.startResponse, 0, Wire.HEADER_BYTES);
                assertEquals(-1, socket.getInputStream().read(), "Native runtime must close on reflection");
            }
        }
        try (ExtensionClient client = connect()) {
            assertActive(client.status(), module, "reflection");
            assertEquals(RuntimeInfo.State.READY, client.stop().state());
        }
    }

    private ModulePackage sample(String id) throws IOException {
        return ModulePackage.create(REFERENCE, id, nativeDirectory.resolve("sample-module.so"));
    }

    private FrameTransport transport() throws IOException {
        return TcpFrameTransport.connect("127.0.0.1", port, TRANSACTION_TIMEOUT);
    }

    private ExtensionClient connect() throws IOException {
        return ExtensionClient.connect(transport(), key);
    }

    private static FrameTransport rawSocket(Socket socket) {
        return new FrameTransport() {
            @Override
            public byte[] exchange(byte[] request) throws IOException {
                socket.getOutputStream().write(request);
                byte[] header = socket.getInputStream().readNBytes(Wire.HEADER_BYTES);
                if (header.length != Wire.HEADER_BYTES) throw new EOFException("Incomplete native header");
                int length = Wire.frameLength(header, true);
                byte[] frame = Arrays.copyOf(header, length);
                byte[] body = socket.getInputStream().readNBytes(length - header.length);
                if (body.length != length - header.length) throw new EOFException("Incomplete native body");
                System.arraycopy(body, 0, frame, header.length, body.length);
                return frame;
            }

            @Override
            public void close() throws IOException { socket.close(); }
        };
    }

    private static void assertActive(RuntimeInfo state, ModulePackage module, String id) {
        assertEquals(RuntimeInfo.State.ACTIVE, state.state());
        assertEquals(RuntimeInfo.Kind.HOST_REFERENCE, state.kind());
        assertEquals(id, state.moduleId());
        assertArrayEquals(module.imageDigest(), state.imageDigest());
        assertEquals(4242L, state.lastPlatformResult(), "Sample's actual native start must execute");
    }

    /** Observes real frames; failure injection occurs only after the server replies. */
    private final class RecordingTransport implements FrameTransport {
        private final FrameTransport delegate;
        private int failAfterOperation = -1;
        private int beginCount;
        private int startCount;
        private byte[] startRequest;
        private byte[] startResponse;
        private byte[] sessionKey;
        private RuntimeInfo acknowledgedWrite;
        private boolean corruptFirstWrite;

        private RecordingTransport(FrameTransport delegate) { this.delegate = delegate; }

        @Override
        public byte[] exchange(byte[] request) throws IOException {
            int operation = ((request[6] & 255) << 8) | (request[7] & 255);
            if (operation == BEGIN) beginCount++;
            if (operation == 5) startCount++;
            if (operation == WRITE && corruptFirstWrite) {
                int sequence = ByteBuffer.wrap(request).getInt(8);
                byte[] payload = Wire.decode(request, false, operation, sequence, sessionKey);
                payload[4] ^= 1;
                request = Wire.encode(false, operation, sequence, payload, sessionKey);
                corruptFirstWrite = false;
            }
            byte[] response = delegate.exchange(request);
            if (operation == 1) {
                sessionKey = Wire.sessionKey(key,
                        Arrays.copyOfRange(request, Wire.HEADER_BYTES, Wire.HEADER_BYTES + 32),
                        Arrays.copyOfRange(response, Wire.HEADER_BYTES + 4, Wire.HEADER_BYTES + 36));
            }
            if (operation == 5) {
                startRequest = request.clone();
                startResponse = response.clone();
            }
            if (operation == failAfterOperation) {
                if (operation == WRITE) {
                    int sequence = ByteBuffer.wrap(request).getInt(8);
                    var fields = ByteBuffer.wrap(Wire.decode(response, true, operation, sequence, sessionKey));
                    assertEquals(0, fields.getInt(), "Native WRITE must succeed before interruption");
                    acknowledgedWrite = RuntimeInfo.read(fields);
                }
                delegate.close();
                throw new IOException("Injected loss after a real native response");
            }
            return response;
        }

        @Override
        public void close() throws IOException {
            if (sessionKey != null) Arrays.fill(sessionKey, (byte) 0);
            delegate.close();
        }
    }
}
