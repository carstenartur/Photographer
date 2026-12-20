package com.photographer.focusstack.cr3.raw.codec;

/** Browser adapter for unaligned words and scalar wavelet lifting. */
final class CodecPlatform {
    private CodecPlatform() {}
    static int word(byte[] data, int index) { return browser.BigEndian.word(data, index); }
    static long longWord(byte[] data, int index) { return browser.BigEndian.longWord(data, index); }
    static CrxWaveletTile.VectorKernel load() { return null; }
}
