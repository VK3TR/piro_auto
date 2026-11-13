package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class OpusHeadTest {
    @Test
    fun `mono 16 kHz header`() {
        val expected = byteArrayOf(
            'O'.code.toByte(), 'p'.code.toByte(), 'u'.code.toByte(), 's'.code.toByte(),
            'H'.code.toByte(), 'e'.code.toByte(), 'a'.code.toByte(), 'd'.code.toByte(),
            1, 1, 0, 0, // version, channels, pre-skip
            0x80.toByte(), 0x3E, 0, 0, // 16000 little-endian
            0, 0, 0, // gain, mapping family
        )
        assertArrayEquals(expected, OpusHead.build())
    }
}
