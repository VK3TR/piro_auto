package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The microphone path: 48 kHz -> Decimator -> 12 kHz -> IMA ADPCM blocks. */
class MicPathTest {
    private fun tone(hz: Double, rate: Int, samples: Int, amplitude: Double = 10_000.0, start: Int = 0) =
        ShortArray(samples) { (amplitude * sin(2 * PI * hz * (start + it) / rate)).roundToInt().toShort() }

    private fun rms(s: ShortArray, skip: Int = 0): Double =
        sqrt(s.drop(skip).sumOf { it.toDouble() * it } / (s.size - skip))

    @Test
    fun `decimator keeps speech and passes DC at unity`() {
        val d = Decimator(4)
        val dc = d.process(ShortArray(4_800) { 10_000 })
        assertEquals(10_000.0, dc.last().toDouble(), 2.0)

        val d2 = Decimator(4)
        val out = d2.process(tone(1_000.0, 48_000, 48_000))
        assertEquals(12_000, out.size)
        val ratio = rms(out, skip = 100) / (10_000 / sqrt(2.0))
        assertTrue("1 kHz kept, ratio $ratio", ratio > 0.95 && ratio < 1.05)
    }

    @Test
    fun `decimator removes what would alias`() {
        val d = Decimator(4)
        val out = d.process(tone(9_000.0, 48_000, 48_000))
        val ratio = rms(out, skip = 100) / (10_000 / sqrt(2.0))
        assertTrue("9 kHz removed, ratio $ratio", ratio < 0.03)
    }

    @Test
    fun `blocks join seamlessly`() {
        val whole = Decimator(4).process(tone(700.0, 48_000, 9_600))
        val d = Decimator(4)
        val parts = (0 until 10).flatMap { d.process(tone(700.0, 48_000, 960, start = it * 960)).toList() }
        assertEquals(whole.toList(), parts)
    }

    @Test
    fun `ADPCM round trip follows a speech-band tone`() {
        val state = ImaAdpcm.EncoderState()
        var maxError = 0
        for (b in 0 until 50) { // one second of 20 ms blocks
            val samples = tone(800.0, 12_000, ImaAdpcm.BLOCK_SAMPLES, start = b * ImaAdpcm.BLOCK_SAMPLES)
            val block = ImaAdpcm.encodeBlock(samples, state)
            assertEquals(124, block.size)
            val decoded = ImaAdpcm.decodeBlock(block, ImaAdpcm.BLOCK_SAMPLES)
            if (b > 0) { // the first block is still adapting
                for (i in samples.indices) maxError = maxOf(maxError, abs(samples[i] - decoded[i]))
            }
        }
        assertTrue("max error $maxError of 10000", maxError < 1_000)
    }

    @Test
    fun `ADPCM encodes silence as silence`() {
        val block = ImaAdpcm.encodeBlock(ShortArray(ImaAdpcm.BLOCK_SAMPLES))
        val decoded = ImaAdpcm.decodeBlock(block, ImaAdpcm.BLOCK_SAMPLES)
        assertTrue(decoded.all { abs(it.toInt()) < 10 })
    }
}
