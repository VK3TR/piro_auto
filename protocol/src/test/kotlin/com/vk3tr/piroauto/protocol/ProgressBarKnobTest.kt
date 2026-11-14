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
        assertEquals(12_000L, knob.clickMs)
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
}
