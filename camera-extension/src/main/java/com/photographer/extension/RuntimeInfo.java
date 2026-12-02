package com.photographer.extension;

import java.io.IOException;
import java.nio.ByteBuffer;

/** Authenticated state and target information reported by the runtime. */
public record RuntimeInfo(int maximumImageBytes, int maximumChunkBytes, State state, Kind kind,
                          TargetIdentity target, String moduleId, int receivedBytes, int declaredBytes,
                          long lastPlatformResult, byte[] imageDigest) {
    static final int BYTES = 176;

    public enum State { EMPTY, RECEIVING, READY, ACTIVE, FAULT }

    public enum Kind { UNAVAILABLE, HOST_REFERENCE, HARDWARE_ADAPTER }

    public RuntimeInfo {
        imageDigest = imageDigest.clone();
    }

    @Override public byte[] imageDigest() { return imageDigest.clone(); }

    static RuntimeInfo read(ByteBuffer payload) throws IOException {
        if (payload.remaining() != BYTES) throw new IOException("Invalid extension runtime information size");
        int maximumImage = payload.getInt();
        int maximumChunk = payload.getInt();
        int stateCode = payload.getInt();
        int kindCode = payload.getInt();
        State[] states = State.values();
        Kind[] kinds = Kind.values();
        if (maximumImage < 1 || maximumImage > Wire.MAX_IMAGE_BYTES
                || maximumChunk < 1 || maximumChunk > Wire.MAX_CHUNK_BYTES
                || stateCode < 0 || stateCode >= states.length || kindCode < 0 || kindCode >= kinds.length
                || payload.getShort() != Wire.ABI || payload.getShort() != 0) {
            throw new IOException("Invalid extension runtime limits, state, kind or ABI");
        }
        State state = states[stateCode];
        TargetIdentity target = TargetIdentity.read(payload);
        String moduleId = Wire.readIdentifier(payload, 32, "module ID", true);
        int received = payload.getInt();
        int declared = payload.getInt();
        long result = Integer.toUnsignedLong(payload.getInt());
        byte[] digest = new byte[Wire.TAG_BYTES];
        payload.get(digest);

        if (received < 0 || declared < received || declared > maximumImage
                || (state == State.EMPTY) != moduleId.isEmpty()
                || (state == State.EMPTY) != (declared == 0)
                || (state != State.RECEIVING && received != declared)
                || (state == State.EMPTY && !java.util.Arrays.equals(digest, new byte[Wire.TAG_BYTES]))) {
            throw new IOException("Inconsistent extension runtime module state");
        }
        return new RuntimeInfo(maximumImage, maximumChunk, state, kinds[kindCode], target, moduleId,
                received, declared, result, digest);
    }
}
