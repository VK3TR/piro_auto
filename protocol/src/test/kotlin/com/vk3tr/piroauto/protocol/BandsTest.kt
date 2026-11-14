package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BandsTest {
    @Test
    fun `frequencies find their band`() {
        assertEquals("40 m", Bands.of(7_150_000)?.name)
        assertEquals("20 m", Bands.of(14_195_000)?.name)
        assertEquals("6 m", Bands.of(50_150_000)?.name)
        assertNull(Bands.of(6_967_500)) // below 40 m, where the runaway knob went
        assertNull(Bands.of(null))
        assertNull(Bands.of(5_360_000)) // 60 m isn't an amateur band in Australia
    }

    @Test
    fun `every default is inside its band and is a voice mode`() {
        for (b in Bands.ALL) {
            assertTrue(b.name, b.defaultHz in b)
            assertTrue(b.name, b.defaultMode in setOf("LSB", "USB"))
        }
    }

    @Test
    fun `mic gain scales and counts clipping`() {
        val s = shortArrayOf(1000, -1000, 20_000)
        val clipped = MicGain.apply(s, 6)
        assertEquals(1995, s[0].toInt())
        assertEquals(-1995, s[1].toInt())
        assertEquals(Short.MAX_VALUE, s[2])
        assertEquals(1, clipped)
        val q = shortArrayOf(2000)
        MicGain.apply(q, -6)
        assertEquals(1002, q[0].toInt())
    }
}
