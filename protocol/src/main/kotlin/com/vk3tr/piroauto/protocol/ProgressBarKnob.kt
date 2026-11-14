package com.vk3tr.piroauto.protocol

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Turns Android Auto progress-bar seeks into knob clicks
 * (docs/phase1-plan.md, "Tuning with the console knob: the progress bar").
 *
 * What the first car test showed:
 * - Each click of the console knob sends one seek, straight away.
 * - A seek goes to Android Auto's own idea of the bar's position plus one
 *   click, and that idea follows the last seek, not the position the app
 *   reports. If the app reports a different position, the bar jumps there
 *   on the next screen update, and clicks made just before are counted from
 *   the old place.
 *
 * So the player reports [positionMs], which follows every seek. Clicks are
 * the change from the previous position divided by the click size. The
 * click size is learnt from the first move (and corrected by a clearly
 * smaller one), so it works whether a click is a fixed time or a share of
 * the track. The position goes back to the middle only near an end of the
 * bar.
 */
class ProgressBarKnob(
    val durationMs: Long = DEFAULT_DURATION_MS,
    private val edgeFraction: Double = DEFAULT_EDGE_FRACTION,
) {
    init {
        require(durationMs > 0)
        require(edgeFraction in 0.0..0.5)
    }

    val centreMs: Long get() = durationMs / 2

    /** The position the player reports; follows the seeks. */
    var positionMs: Long = centreMs
        private set

    /** The size of one click, once seen; null before the first move. */
    var clickMs: Long? = null
        private set

    data class Turn(
        /** Knob clicks, positive clockwise (forward). */
        val clicks: Int,
        /** The raw change in position, for the log. */
        val deltaMs: Long,
        /** True if the position went back to the middle after this seek. */
        val recentred: Boolean,
    )

    /** Handles one seek to [targetMs] and returns how many clicks it was. */
    fun onSeek(targetMs: Long): Turn {
        val target = targetMs.coerceIn(0, durationMs)
        val delta = target - positionMs
        positionMs = target
        val clicks = if (abs(delta) < MIN_CLICK_MS) {
            0 // rounding noise, like a seek to 299999 for 300000
        } else {
            val known = clickMs
            // A clearly smaller move means the first one was several clicks;
            // a millisecond or so less is just Android Auto's rounding.
            val size = if (known == null || abs(delta) < known * 3 / 4) abs(delta) else known
            clickMs = size
            (delta.toDouble() / size).roundToInt()
        }
        val edge = (durationMs * edgeFraction).toLong()
        val recentred = positionMs < edge || positionMs > durationMs - edge
        if (recentred) positionMs = centreMs
        return Turn(clicks, delta, recentred)
    }

    companion object {
        const val DEFAULT_DURATION_MS = 600_000L
        const val DEFAULT_EDGE_FRACTION = 0.1

        /** Moves smaller than this aren't clicks. One click was 12 s in the first car tested. */
        const val MIN_CLICK_MS = 500L
    }
}
