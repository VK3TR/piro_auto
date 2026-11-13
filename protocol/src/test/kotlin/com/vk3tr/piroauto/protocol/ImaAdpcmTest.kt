package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ImaAdpcmTest {
    private fun block(first: Int, index: Int, vararg codes: Int): ByteArray {
        val bytes = ByteArray(4 + (codes.size + 1) / 2)
        bytes[0] = (first and 0xFF).toByte()
        bytes[1] = (first shr 8).toByte()
        bytes[2] = index.toByte()
        codes.forEachIndexed { i, c ->
            val at = 4 + i / 2
            bytes[at] = (bytes[at].toInt() or (if (i % 2 == 0) c else c shl 4)).toByte()
        }
        return bytes
    }

    @Test
    fun `first sample is the header predictor`() {
        val out = ImaAdpcm.decodeBlock(block(-1234, 0, 0), samples = 1)
        assertEquals(-1234, out[0].toInt())
    }

    @Test
    fun `code 7 at step index 0 adds the whole step`() {
        // step 7: diff = 7>>3 + 7 + 7>>1 + 7>>2 = 0 + 7 + 3 + 1 = 11; index moves to 8 (step 16)
        // second code 7 at step 16: diff = 2 + 16 + 8 + 4 = 30
        val out = ImaAdpcm.decodeBlock(block(1000, 0, 7, 7), samples = 3)
        assertArrayEquals(shortArrayOf(1000, 1011, 1041), out)
    }

    @Test
    fun `sign bit subtracts`() {
        // code 15 = sign + 7: 1000 - 11
        val out = ImaAdpcm.decodeBlock(block(1000, 0, 15), samples = 2)
        assertEquals(989, out[1].toInt())
    }

    @Test
    fun `output is clamped to 16 bits`() {
        val out = ImaAdpcm.decodeBlock(block(32760, 88, 7), samples = 2)
        assertEquals(Short.MAX_VALUE, out[1])
    }

    @Test
    fun `a full PiRO block is 124 bytes for 240 samples`() {
        val bytes = ByteArray(124)
        assertEquals(ImaAdpcm.BLOCK_SAMPLES, ImaAdpcm.decodeBlock(bytes, ImaAdpcm.BLOCK_SAMPLES).size)
    }
}
