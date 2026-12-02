package com.photographer.extension;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;

/** Authenticated controller for one ordered extension session. Closing the client closes its transport. */
public final class ExtensionClient implements AutoCloseable {
    private static final int HELLO = 1;
    private static final int BEGIN = 2;
    private static final int WRITE = 3;
    private static final int COMMIT = 4;
    private static final int START = 5;
    private static final int STOP = 6;
    private static final int STATUS = 7;
    private static final int ABORT = 8;
    private static final byte[] EMPTY_PAYLOAD = new byte[0];

    public enum Result {
        OK, UNSUPPORTED, INVALID_STATE, BAD_MANIFEST, WRONG_TARGET, TOO_LARGE, BAD_OFFSET,
        BAD_DIGEST, PLATFORM_ERROR
    }

    /** The runtime authenticated and rejected a command. Its returned state is available for inspection. */
    public static final class CommandRejectedException extends IOException {
        private final Result result;
        private final RuntimeInfo runtimeInfo;

        private CommandRejectedException(Result result, RuntimeInfo runtimeInfo) {
            super("Extension command rejected (" + result + "), runtime state is " + runtimeInfo.state());
            this.result = result;
            this.runtimeInfo = runtimeInfo;
        }

        public Result result() { return result; }

        public RuntimeInfo runtimeInfo() { return runtimeInfo; }
    }

    /** START was attempted and its outcome must be reconciled via authenticated STATUS. */
    public static final class ActivationUncertainException extends IOException {
        private ActivationUncertainException(IOException cause) {
            super("Module activation is uncertain. Reconnect and request authenticated STATUS before deploying again.",
                    cause);
        }
    }

    private final FrameTransport transport;
    private final byte[] sessionKey;
    private RuntimeInfo lastInfo;
    private int sequence = 1;
    private boolean closed;

    private ExtensionClient(FrameTransport transport, byte[] sessionKey, RuntimeInfo handshake) {
        this.transport = transport;
        this.sessionKey = sessionKey;
        this.lastInfo = handshake;
    }

    /** Takes ownership of the transport, including when authentication fails. */
    public static ExtensionClient connect(FrameTransport transport, byte[] key) throws IOException {
        Objects.requireNonNull(transport, "transport");
        byte[] sessionKey = null;
        try {
            if (key == null || key.length != Wire.TAG_BYTES) {
                throw new IllegalArgumentException("Provisioning key must contain exactly 32 bytes");
            }
            byte[] clientNonce = new byte[Wire.TAG_BYTES];
            new SecureRandom().nextBytes(clientNonce);
            byte[] request = Wire.encode(false, HELLO, 0, clientNonce, key);
            byte[] response = transport.exchange(request);
            Wire.checkFrame(response, true);
            int helloLength = Integer.BYTES + Wire.TAG_BYTES + RuntimeInfo.BYTES;
            if (response.length != Wire.MIN_FRAME_BYTES + helloLength) {
                throw new IOException("Invalid extension HELLO response size");
            }
            int nonceOffset = Wire.HEADER_BYTES + Integer.BYTES;
            byte[] serverNonce = Arrays.copyOfRange(response, nonceOffset, nonceOffset + Wire.TAG_BYTES);
            sessionKey = Wire.sessionKey(key, clientNonce, serverNonce);
            byte[] payload = Wire.decode(response, true, HELLO, 0, sessionKey);
            var fields = ByteBuffer.wrap(payload);
            Result result = readResult(fields);
            fields.position(Integer.BYTES + Wire.TAG_BYTES);
            RuntimeInfo info = RuntimeInfo.read(fields);
            if (result != Result.OK) throw new CommandRejectedException(result, info);
            return new ExtensionClient(transport, sessionKey, info);
        } catch (IOException | RuntimeException failure) {
            if (sessionKey != null) Arrays.fill(sessionKey, (byte) 0);
            closeAfterFailure(transport, failure);
            throw failure;
        }
    }

    public synchronized RuntimeInfo status() throws IOException {
        return request(STATUS, EMPTY_PAYLOAD);
    }

    /**
     * Stages, verifies and starts a module for the authenticated runtime identity.
     * Each command is sent once. A missing START result requires a new authenticated STATUS.
     */
    public synchronized RuntimeInfo deploy(ModulePackage module, boolean allowHostReference) throws IOException {
        Objects.requireNonNull(module, "module");
        RuntimeInfo current = status();
        if (current.kind() == RuntimeInfo.Kind.UNAVAILABLE) throw new IOException("Extension runtime is unavailable");
        if (current.kind() == RuntimeInfo.Kind.HOST_REFERENCE && !allowHostReference) {
            throw new IOException("Deploying to the host reference requires --allow-host-reference");
        }
        if (!module.target().equals(current.target())) {
            throw new IOException("Module model, firmware or architecture does not match the authenticated target");
        }
        if (module.imageLength() > current.maximumImageBytes()) {
            throw new IOException("Module image exceeds the runtime limit");
        }
        if (current.state() != RuntimeInfo.State.EMPTY && current.state() != RuntimeInfo.State.READY) {
            throw new IOException("Module staging requires EMPTY or READY, runtime state is " + current.state());
        }

        RuntimeInfo reply = request(BEGIN, module.manifest());
        requireModule(reply, module, RuntimeInfo.State.RECEIVING, 0);
        int chunkSize = current.maximumChunkBytes();
        for (int offset = 0; offset < module.imageLength();) {
            int length = Math.min(chunkSize, module.imageLength() - offset);
            reply = request(WRITE, module.chunk(offset, length));
            offset += length;
            requireModule(reply, module, RuntimeInfo.State.RECEIVING, offset);
        }
        reply = request(COMMIT, EMPTY_PAYLOAD);
        requireModule(reply, module, RuntimeInfo.State.READY, module.imageLength());

        try {
            reply = request(START, EMPTY_PAYLOAD);
            requireModule(reply, module, RuntimeInfo.State.ACTIVE, module.imageLength());
            return reply;
        } catch (CommandRejectedException explicitRejection) {
            RuntimeInfo failure = explicitRejection.runtimeInfo();
            RuntimeInfo.State expected = failure.state() == RuntimeInfo.State.FAULT
                    && explicitRejection.result() == Result.PLATFORM_ERROR
                    ? RuntimeInfo.State.FAULT : RuntimeInfo.State.READY;
            if (!matchesModule(failure, module, expected, module.imageLength())) {
                var contradiction = new IOException("Authenticated START rejection conflicts with the runtime state",
                        explicitRejection);
                closeAfterFailure(this, contradiction);
                throw new ActivationUncertainException(contradiction);
            }
            throw explicitRejection;
        } catch (IOException unknown) {
            throw new ActivationUncertainException(unknown);
        }
    }

    public synchronized RuntimeInfo stop() throws IOException {
        return request(STOP, EMPTY_PAYLOAD);
    }

    public synchronized RuntimeInfo abort() throws IOException {
        return request(ABORT, EMPTY_PAYLOAD);
    }

    private RuntimeInfo request(int operation, byte[] payload) throws IOException {
        if (closed) throw new IOException("Extension session is closed");
        RuntimeInfo info;
        Result result;
        try {
            if (sequence == 0) throw new IOException("Extension sequence exhausted");
            byte[] response = transport.exchange(Wire.encode(false, operation, sequence, payload, sessionKey));
            var fields = ByteBuffer.wrap(Wire.decode(response, true, operation, sequence, sessionKey));
            result = readResult(fields);
            info = RuntimeInfo.read(fields);
            if (info.kind() != lastInfo.kind() || !info.target().equals(lastInfo.target())
                    || info.maximumImageBytes() != lastInfo.maximumImageBytes()
                    || info.maximumChunkBytes() != lastInfo.maximumChunkBytes()) {
                throw new IOException("Authenticated extension runtime identity or limits changed during the session");
            }
            if (operation == STOP) validateStopReply(result, lastInfo, info);
            if (operation == ABORT) validateAbortReply(result, lastInfo, info);
            lastInfo = info;
            sequence++;
        } catch (IOException failure) {
            closeAfterFailure(this, failure);
            throw failure;
        }
        if (result != Result.OK) throw new CommandRejectedException(result, info);
        return info;
    }

    private void requireModule(RuntimeInfo info, ModulePackage module, RuntimeInfo.State state, int received)
            throws IOException {
        if (!matchesModule(info, module, state, received)) {
            var failure = new IOException("Authenticated runtime reported unexpected staged or active module state");
            closeAfterFailure(this, failure);
            throw failure;
        }
    }

    private static boolean matchesModule(RuntimeInfo info, ModulePackage module, RuntimeInfo.State state, int received) {
        return info.state() == state && module.moduleId().equals(info.moduleId())
                && info.receivedBytes() == received && info.declaredBytes() == module.imageLength()
                && MessageDigest.isEqual(module.imageDigest(), info.imageDigest());
    }

    private static void validateStopReply(Result result, RuntimeInfo before, RuntimeInfo after) throws IOException {
        boolean valid = switch (before.state()) {
            case EMPTY, READY -> result == Result.OK && after.state() == before.state();
            case RECEIVING -> result == Result.INVALID_STATE && after.state() == RuntimeInfo.State.RECEIVING;
            case ACTIVE, FAULT -> (result == Result.OK && after.state() == RuntimeInfo.State.READY)
                    || (result == Result.PLATFORM_ERROR && after.state() == RuntimeInfo.State.FAULT);
        };
        if (!valid || !sameModule(before, after)) {
            throw new IOException("Authenticated STOP reply conflicts with the prior runtime state or module");
        }
    }

    private static void validateAbortReply(Result result, RuntimeInfo before, RuntimeInfo after) throws IOException {
        boolean valid = switch (before.state()) {
            case EMPTY, RECEIVING, READY -> result == Result.OK && after.state() == RuntimeInfo.State.EMPTY;
            case ACTIVE, FAULT -> result == Result.INVALID_STATE && after.state() == before.state()
                    && sameModule(before, after);
        };
        if (!valid) {
            throw new IOException("Authenticated ABORT reply conflicts with the prior runtime state or module");
        }
    }

    private static boolean sameModule(RuntimeInfo before, RuntimeInfo after) {
        return before.moduleId().equals(after.moduleId())
                && before.receivedBytes() == after.receivedBytes()
                && before.declaredBytes() == after.declaredBytes()
                && MessageDigest.isEqual(before.imageDigest(), after.imageDigest());
    }

    private static Result readResult(ByteBuffer fields) throws IOException {
        if (fields.remaining() < Integer.BYTES) throw new IOException("Missing extension command result");
        int code = fields.getInt();
        Result[] results = Result.values();
        if (code < 0 || code >= results.length) throw new IOException("Invalid extension command result");
        return results[code];
    }

    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            Arrays.fill(sessionKey, (byte) 0);
            transport.close();
        }
    }

    private static void closeAfterFailure(AutoCloseable resource, Exception failure) {
        try {
            resource.close();
        } catch (Exception closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }
}
