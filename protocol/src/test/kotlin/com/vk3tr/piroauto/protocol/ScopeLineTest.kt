package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopeLineTest {
    private fun frame(mode: Int, a: Long, b: Long, extra: Int, vararg points: Int): ByteArray {
        val f = ByteArray(12 + points.size)
        f[0] = BinaryTag.SCOPE_LINE.toByte()
        f[1] = mode.toByte()
        for (i in 0..3) {
            f[3 + i] = (a shr (8 * i)).toByte()
            f[7 + i] = (b shr (8 * i)).toByte()
        }
        f[11] = extra.toByte()
        points.forEachIndexed { i, p -> f[12 + i] = p.toByte() }
        return f
    }

    @Test
    fun `center mode gives centre plus and minus span`() {
        val line = ScopeLine.parse(frame(ScopeLine.MODE_CENTER, 7_100_000, 100_000, 0xFF, 0, 80, 160))!!
        assertEquals(7_000_000L, line.lowHz)
        assertEquals(7_200_000L, line.highHz)
        assertNull(line.dialInRange)
        assertTrue(line.isCenterMode)
        assertEquals(listOf(0, 80, 160), line.points.toList())
    }

    @Test
    fun `fixed mode gives edges and in-range flag`() {
        val line = ScopeLine.parse(frame(ScopeLine.MODE_FIXED, 14_000_000, 14_350_000, 1, 200))!!
        assertEquals(14_000_000L, line.lowHz)
        assertEquals(14_350_000L, line.highHz)
        assertEquals(true, line.dialInRange)
        assertEquals(200, line.points[0])
    }

    @Test
    fun `frequencies above 2 GHz stay unsigned`() {
        val line = ScopeLine.parse(frame(ScopeLine.MODE_FIXED, 3_000_000_000, 3_000_500_000, 0))!!
        assertEquals(3_000_000_000L, line.lowHz)
    }

    @Test
    fun `wrong tag or short frame is rejected`() {
        assertNull(ScopeLine.parse(ByteArray(11)))
        val wrongTag = frame(0, 1, 1, 0).also { it[0] = BinaryTag.AUDIO_OPUS.toByte() }
        assertNull(ScopeLine.parse(wrongTag))
    }
}
