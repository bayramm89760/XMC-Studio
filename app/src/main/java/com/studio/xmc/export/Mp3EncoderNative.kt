package com.studio.xmc.export

internal object Mp3EncoderNative {
    init {
        System.loadLibrary("xmc-native")
    }

    external fun create(sampleRate: Int, bitrateKbps: Int): Long
    external fun encode(handle: Long, interleavedPcm: ShortArray): ByteArray?
    external fun flush(handle: Long): ByteArray?
    external fun close(handle: Long)
}
