package com.vk3tr.piroauto.protocol

import kotlin.math.roundToLong

/**
 * Turns Android Auto progress-bar seeks into frequency changes
 * (docs/phase1-plan.md, "Tuning with the console knob: the progress bar").
 *
 * The player reports a fixed-length track whose position rests at [centreMs].
 * A seek to a new position means "tune by (position - centre) x [hzPerMs]";
 * afterwards the position goes back to the centre, so the knob has no end stops.
 *
 * How many milliseconds one knob click moves is unknown until spike S2
 * measures it per car, so [hzPerMs] is adjustable. The default treats a
 * 10-second click as 100 Hz.
 */
class ProgressBarTuner(
    val durationMs: Long = DEFAULT_DURATION_MS,
    var hzPerMs: Double = DEFAULT_HZ_PER_MS,
) {
    init {
        require(durationMs > 0)
    }

    val centreMs: Long get() = durationMs / 2

    /** The seek's distance from the centre, in milliseconds (positive = forward). */
    fun offsetMs(positionMs: Long): Long = positionMs.coerceIn(0, durationMs) - centreMs

    /** The tuning change a seek to [positionMs] stands for. */
    fun deltaHz(positionMs: Long): Long = (offsetMs(positionMs) * hzPerMs).roundToLong()

    companion object {
        const val DEFAULT_DURATION_MS = 600_000L
        const val DEFAULT_HZ_PER_MS = 0.01
    }
}
