package com.vk3tr.piroauto.protocol

/**
 * IMA ADPCM decoder for PiRO's tag 0x08 audio, written from the IMA ADPCM
 * algorithm (IMA Digital Audio Focus and Technical Working Groups, 1992)
 * and the mono WAV IMA ADPCM block layout (format tag 0x0011):
 *
 *   bytes 0-1  first sample, signed 16-bit little-endian (the starting predictor)
 *   byte  2    starting step index, 0..88
 *   byte  3    reserved (0)
 *   bytes 4..  one 4-bit code per following sample, low nibble first
 *
 * See docs/protocol-spec.md, "Audio formats". Each block carries its own
 * starting state, so blocks decode independently.
 */
object ImaAdpcm {
    /** Sample rate of PiRO's ADPCM audio. */
    const val SAMPLE_RATE = 12_000

    /** Samples in one 20 ms block. */
    const val BLOCK_SAMPLES = 240

    private val STEPS = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )

    private val INDEX_ADJUST = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)

    /**
     * Decodes one block. [samples] is how many samples it holds; it defaults to
     * everything the block can carry (1 + 2 per code byte), which includes a
     * padding sample when the real count is even. PiRO's blocks hold
     * [BLOCK_SAMPLES].
     */
    fun decodeBlock(block: ByteArray, samples: Int = maxSamples(block.size)): ShortArray {
        require(block.size >= 4) { "An IMA ADPCM block has a 4-byte header" }
        require(samples in 1..maxSamples(block.size)) { "Block too short for $samples samples" }
        val out = ShortArray(samples)
        var predictor = ((block[0].toInt() and 0xFF) or (block[1].toInt() shl 8)).toShort().toInt()
        var index = (block[2].toInt() and 0xFF).coerceIn(0, STEPS.size - 1)
        out[0] = predictor.toShort()
        for (n in 1 until samples) {
            val byte = block[4 + (n - 1) / 2].toInt() and 0xFF
            val code = if ((n - 1) % 2 == 0) byte and 0x0F else byte shr 4
            val step = STEPS[index]
            var diff = step shr 3
            if (code and 4 != 0) diff += step
            if (code and 2 != 0) diff += step shr 1
            if (code and 1 != 0) diff += step shr 2
            predictor = if (code and 8 != 0) predictor - diff else predictor + diff
            predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            index = (index + INDEX_ADJUST[code and 7]).coerceIn(0, STEPS.size - 1)
            out[n] = predictor.toShort()
        }
        return out
    }

    /**
     * Encodes one block in the same layout, for microphone audio. The step
     * index carries over from block to block in [state] so the encoder
     * stays adapted to the signal; each block still decodes on its own.
     */
    fun encodeBlock(samples: ShortArray, state: EncoderState = EncoderState()): ByteArray {
        require(samples.isNotEmpty())
        val out = ByteArray(4 + samples.size / 2) // 1 + 2 per byte; an even count leaves one padding nibble
        var predictor = samples[0].toInt()
        var index = state.index.coerceIn(0, STEPS.size - 1)
        out[0] = predictor.toByte()
        out[1] = (predictor shr 8).toByte()
        out[2] = index.toByte()
        out[3] = 0
        for (n in 1 until samples.size) {
            val step = STEPS[index]
            var diff = samples[n] - predictor
            var code = 0
            if (diff < 0) {
                code = 8
                diff = -diff
            }
            var delta = step shr 3
            if (diff >= step) {
                code = code or 4
                diff -= step
                delta += step
            }
            if (diff >= step shr 1) {
                code = code or 2
                diff -= step shr 1
                delta += step shr 1
            }
            if (diff >= step shr 2) {
                code = code or 1
                delta += step shr 2
            }
            predictor = if (code and 8 != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            index = (index + INDEX_ADJUST[code and 7]).coerceIn(0, STEPS.size - 1)
            val at = 4 + (n - 1) / 2
            out[at] = (out[at].toInt() or if ((n - 1) % 2 == 0) code else code shl 4).toByte()
        }
        state.index = index
        return out
    }

    /** Encoder state carried between blocks. */
    class EncoderState(var index: Int = 0)

    private fun maxSamples(blockBytes: Int): Int = 1 + 2 * (blockBytes - 4)
}
