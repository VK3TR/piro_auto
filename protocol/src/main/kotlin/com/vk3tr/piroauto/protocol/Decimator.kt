package com.vk3tr.piroauto.protocol

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Lowers the sample rate by a whole [factor] with a windowed-sinc low-pass
 * filter, e.g. 48 kHz microphone audio to the 12 kHz PiRO's ADPCM uses.
 * Streaming: state carries over between calls, so blocks join seamlessly.
 *
 * @param cutoffFraction the pass band edge as a fraction of the output
 *   Nyquist frequency (0.83 of 6 kHz = 5 kHz for 48 to 12 kHz). Radio speech
 *   needs only 3 kHz.
 */
class Decimator(
    val factor: Int,
    taps: Int = 63,
    cutoffFraction: Double = 0.83,
) {
    init {
        require(factor >= 1)
        require(taps % 2 == 1) { "Use an odd number of taps" }
    }

    private val coefficients: DoubleArray = run {
        val fc = cutoffFraction / (2.0 * factor) // cycles per input sample
        val mid = taps / 2
        val c = DoubleArray(taps) { i ->
            val n = i - mid
            val sinc = if (n == 0) 2 * fc else sin(2 * PI * fc * n) / (PI * n)
            val hamming = 0.54 - 0.46 * cos(2 * PI * i / (taps - 1))
            sinc * hamming
        }
        val sum = c.sum()
        DoubleArray(taps) { c[it] / sum } // unity gain at DC
    }

    private val history = DoubleArray(taps)
    private var write = 0
    private var phase = 0

    /** Filters and decimates [input]; returns about input.size / factor samples. */
    fun process(input: ShortArray): ShortArray {
        val out = ShortArray(input.size / factor + 1)
        var count = 0
        for (s in input) {
            history[write] = s.toDouble()
            write = (write + 1) % history.size
            phase++
            if (phase == factor) {
                phase = 0
                var acc = 0.0
                var idx = write // oldest sample
                for (c in coefficients) {
                    acc += c * history[idx]
                    idx++
                    if (idx == history.size) idx = 0
                }
                out[count++] = acc.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return out.copyOf(count)
    }
}
