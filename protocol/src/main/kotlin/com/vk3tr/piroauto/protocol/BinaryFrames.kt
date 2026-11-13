package com.vk3tr.piroauto.protocol

/**
 * Tag bytes of PiRO's binary WebSocket frames. Every binary message starts
 * with one of these; the rest is the payload. See docs/protocol-spec.md,
 * "Binary frames". Unknown tags must be ignored.
 */
object BinaryTag {
    const val AUDIO_PCM = 0x01
    const val SCOPE_LINE = 0x02
    const val FT8_SPECTRUM = 0x03
    const val HELL_COLUMNS = 0x04
    const val SSTV_LINE = 0x05
    const val FAX_LINE = 0x06
    const val AUDIO_OPUS = 0x07
    const val AUDIO_ADPCM = 0x08
}

/** The tag of a binary frame, or null for an empty frame. */
fun binaryTag(frame: ByteArray): Int? = if (frame.isEmpty()) null else frame[0].toInt() and 0xFF

/** A binary frame with the tag byte prepended, ready to send. */
fun tagged(tag: Int, payload: ByteArray): ByteArray {
    val out = ByteArray(payload.size + 1)
    out[0] = tag.toByte()
    payload.copyInto(out, destinationOffset = 1)
    return out
}

/**
 * One line of the radio's spectrum scope (tag 0x02). See
 * docs/protocol-spec.md, "Scope lines".
 *
 * @property mode 0 Center, 1 Fixed, 2 Scroll-C, 3 Scroll-F
 * @property receiver 0 main, 1 sub
 * @property lowHz frequency of the first point
 * @property highHz frequency of the last point
 * @property dialInRange in Fixed and Scroll-F, whether the dial is inside the range; null in Center modes
 * @property points raw amplitude per point (0..255), lowest frequency first
 */
class ScopeLine(
    val mode: Int,
    val receiver: Int,
    val lowHz: Long,
    val highHz: Long,
    val dialInRange: Boolean?,
    val points: IntArray,
) {
    val isCenterMode: Boolean get() = mode == MODE_CENTER || mode == MODE_SCROLL_C

    companion object {
        const val MODE_CENTER = 0
        const val MODE_FIXED = 1
        const val MODE_SCROLL_C = 2
        const val MODE_SCROLL_F = 3
        private const val HEADER = 12

        /** Parses a whole frame, tag included. Returns null if it isn't a well-formed scope line. */
        fun parse(frame: ByteArray): ScopeLine? {
            if (frame.size < HEADER || binaryTag(frame) != BinaryTag.SCOPE_LINE) return null
            val mode = frame[1].toInt() and 0xFF
            val receiver = frame[2].toInt() and 0xFF
            val a = uint32le(frame, 3)
            val b = uint32le(frame, 7)
            val center = mode == MODE_CENTER || mode == MODE_SCROLL_C
            val points = IntArray(frame.size - HEADER) { frame[HEADER + it].toInt() and 0xFF }
            return if (center) {
                // a = centre, b = span on each side of the centre
                ScopeLine(mode, receiver, a - b, a + b, null, points)
            } else {
                ScopeLine(mode, receiver, a, b, frame[11].toInt() == 1, points)
            }
        }

        private fun uint32le(b: ByteArray, at: Int): Long =
            (b[at].toLong() and 0xFF) or
                ((b[at + 1].toLong() and 0xFF) shl 8) or
                ((b[at + 2].toLong() and 0xFF) shl 16) or
                ((b[at + 3].toLong() and 0xFF) shl 24)
    }
}
