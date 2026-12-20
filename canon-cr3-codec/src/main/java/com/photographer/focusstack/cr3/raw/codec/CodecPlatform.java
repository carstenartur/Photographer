package com.photographer.focusstack.cr3.raw.codec;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/** Operations that require the JVM rather than the portable decoder. */
final class CodecPlatform {
    private CodecPlatform() {}
    private static final VarHandle BIG_ENDIAN_INT =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle BIG_ENDIAN_LONG =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

    static int word(byte[] data, int offset) { return (int) BIG_ENDIAN_INT.get(data, offset); }
    static long longWord(byte[] data, int offset) { return (long) BIG_ENDIAN_LONG.get(data, offset); }

    static CrxWaveletTile.VectorKernel load() {
        if (Runtime.version().feature() != 25
                || ModuleLayer.boot().findModule("jdk.incubator.vector").isEmpty()) {
            return null;
        }
        try {
            Class<?> implementation = Class.forName("com.photographer.focusstack.cr3.raw.codec.CrxWaveletVectors");
            return (CrxWaveletTile.VectorKernel) implementation.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
