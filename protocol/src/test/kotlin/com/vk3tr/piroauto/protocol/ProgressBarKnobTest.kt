package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressBarKnobTest {
    @Test
    fun `the first car test's seeks are one click each`() {
        // Seeks logged in the first car test: two clicks forward, two back.
        val knob = ProgressBarKnob(durationMs = 600_000)
        assertEquals(1, knob.onSeek(312_000).clicks)
        assertEquals(1, knob.onSeek(323_999).clicks)
        assertEquals(-1, knob.onSeek(312_000).clicks)
        assertEquals(-1, knob.onSeek(299_999).clicks)
        assertEquals(12_000.0, knob.clickMs!!.toDouble(), 1.0)
    }

    @Test
    fun `the position follows the seeks`() {
        val knob = ProgressBarKnob(durationMs = 600_000)
        knob.onSeek(312_000)
        assertEquals(312_000L, knob.positionMs)
    }

    @Test
    fun `rounding noise is not a click`() {
        val knob = ProgressBarKnob(durationMs = 600_000)
        knob.onSeek(312_000)
        val turn = knob.onSeek(311_999)
        assertEquals(0, turn.clicks)
    }

    @Test
    fun `a fast turn arriving as one seek counts several clicks once the size is known`() {
        val knob = ProgressBarKnob(durationMs = 600_000)
        knob.onSeek(312_000) // learns 12 s
        assertEquals(3, knob.onSeek(348_000).clicks)
        assertEquals(-2, knob.onSeek(324_000).clicks)
    }

    @Test
    fun `a bigger first move is corrected by the next smaller one`() {
        val knob = ProgressBarKnob(durationMs = 600_000)
        assertEquals(1, knob.onSeek(324_000).clicks) // two clicks seen as one at first
        assertEquals(1, knob.onSeek(336_000).clicks)
        assertEquals(12_000L, knob.clickMs)
    }

    @Test
    fun `near an end the position goes back to the middle`() {
        val knob = ProgressBarKnob(durationMs = 600_000, edgeFraction = 0.1)
        knob.onSeek(312_000) // learns 12 s
        var turn = knob.onSeek(312_000)
        while (!turn.recentred) {
            turn = knob.onSeek(knob.positionMs + 12_000)
            assertEquals(1, turn.clicks)
        }
        // recentred on the first seek past 540 s (the last 10%)
        assertEquals(300_000L, knob.positionMs)
        assertFalse(knob.onSeek(312_000).recentred)
    }

    @Test
    fun `after moving back to the middle, clicks still counted from where Android Auto's bar is`() {
        // From the second car test: the bar neared the end, the app reported the
        // middle, but Android Auto's next seeks came from near the end.
        val knob = ProgressBarKnob(durationMs = 600_000)
        knob.onSeek(312_000) // learns 12 s
        var pos = 312_000L
        var turn: ProgressBarKnob.Turn
        do {
            pos += 12_000
            turn = knob.onSeek(pos)
            assertEquals(1, turn.clicks)
        } while (!turn.recentred)
        assertEquals(300_000L, knob.positionMs)
        // Android Auto ignores the move and carries on from its own place
        assertEquals(1, knob.onSeek(pos + 12_000).clicks)
        assertEquals(1, knob.onSeek(pos + 24_000).clicks)
        // At the very end its seeks stick at 600000: no tuning, not 32 clicks
        knob.onSeek(600_000)
        assertEquals(0, knob.onSeek(600_000).clicks)
        assertEquals(0, knob.onSeek(600_000).clicks)
        // Once the knob rests, Android Auto takes the middle again
        assertEquals(1, knob.onSeek(313_005).clicks)
        assertEquals(1, knob.onSeek(325_513).clicks)
    }

    @Test
    fun `a stale first move doesn't skew the click size`() {
        // From the second car test: the first move after connecting was 9.5 s.
        val knob = ProgressBarKnob(durationMs = 600_000)
        assertEquals(-1, knob.onSeek(290_510).clicks)
        repeat(4) { knob.onSeek(knob.positionMs - 12_000) }
        assertEquals(12_000.0, knob.clickMs!!.toDouble(), 10.0)
        // Two clicks arriving as one seek count as two, not three
        assertEquals(2, knob.onSeek(knob.positionMs + 23_999).clicks)
    }

    @Test
    fun `no seek tunes more than the cap`() {
        val knob = ProgressBarKnob(durationMs = 6 * 3_600_000L)
        knob.onSeek(knob.centreMs + 12_000)
        val turn = knob.onSeek(knob.centreMs + 12_000 + 20 * 12_000)
        assertEquals(ProgressBarKnob.MAX_CLICKS_PER_SEEK, turn.clicks)
        assertTrue(turn.capped)
    }

    @Test
    fun `the default track is long enough that a fixed 12 s click rarely reaches an end`() {
        val knob = ProgressBarKnob()
        knob.onSeek(knob.centreMs + 12_000)
        var recentred = false
        repeat(500) { recentred = recentred || knob.onSeek(knob.positionMs + 12_000).recentred }
        assertFalse(recentred)
    }
}
