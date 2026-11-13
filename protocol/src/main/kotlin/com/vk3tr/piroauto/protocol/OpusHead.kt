package com.vk3tr.piroauto.protocol

/**
 * The Opus identification header (RFC 7845, section 5.1). PiRO sends bare
 * Opus packets with no container; decoders such as Android's MediaCodec
 * still want this header as their codec-specific data (docs/protocol-spec.md,
 * "Audio formats").
 */
object OpusHead {
    const val SIZE = 19

    fun build(channels: Int = 1, inputSampleRate: Int = 16_000, preSkip: Int = 0): ByteArray {
        require(channels in 1..2) { "Mapping family 0 allows 1 or 2 channels" }
        require(preSkip in 0..0xFFFF)
        val b = ByteArray(SIZE)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(b)
        b[8] = 1 // version
        b[9] = channels.toByte()
        b[10] = preSkip.toByte()
        b[11] = (preSkip shr 8).toByte()
        for (i in 0..3) b[12 + i] = (inputSampleRate shr (8 * i)).toByte()
        // bytes 16-17: output gain 0; byte 18: channel mapping family 0
        return b
    }
}
