package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressBarTunerTest {
    @Test
    fun `seek offsets from the centre become hertz`() {
        val t = ProgressBarTuner(durationMs = 600_000, hzPerMs = 0.01)
        assertEquals(300_000L, t.centreMs)
        assertEquals(100L, t.deltaHz(310_000))
        assertEquals(-100L, t.deltaHz(290_000))
        assertEquals(0L, t.deltaHz(300_000))
    }

    @Test
    fun `seeks past the ends are clamped`() {
        val t = ProgressBarTuner(durationMs = 600_000, hzPerMs = 0.01)
        assertEquals(3_000L, t.deltaHz(10_000_000))
        assertEquals(-3_000L, t.deltaHz(-5))
    }
}
