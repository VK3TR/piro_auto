package com.vk3tr.piroauto.protocol

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Turns Android Auto progress-bar seeks into knob clicks
 * (docs/phase1-plan.md, "Tuning with the console knob: the progress bar").
 *
 * What the car tests showed:
 * - Each click of the console knob sends one seek, straight away; a click
 *   moved the bar about 12 s.
 * - Android Auto counts each seek from its own idea of the bar's position,
 *   which follows its last seek. It takes the position the app reports only
 *   once the knob has been still for a moment.
 * - So when the app moved the bar back to the middle near an end, the
 *   following seeks still came from near the end (or stuck at it), and were
 *   counted from the middle as dozens of clicks.
 *
 * So two positions are kept: [positionMs], what the player reports, and the
 * position of Android Auto's last seek. Each seek is measured from
 * whichever of the two is nearer, which is the one Android Auto used. The
 * click size is the median of recent single-click moves, so one odd move
 * can't skew it, and no seek counts for more than [MAX_CLICKS_PER_SEEK].
 * The track is long (6 h by default) so the ends are rarely reached.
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

    /** The position the player reports. */
    var positionMs: Long = centreMs
        private set

    /** Where Android Auto's bar was after its last seek. */
    private var lastSeekMs: Long = centreMs

    private val recentMoves = ArrayList<Long>()

    /** The size of one click, once seen; null before the first move. */
    var clickMs: Long? = null
        private set

    data class Turn(
        /** Knob clicks, positive clockwise (forward). */
        val clicks: Int,
        /** The change in position this seek was measured as, for the log. */
        val deltaMs: Long,
        /** True if the reported position went back to the middle after this seek. */
        val recentred: Boolean,
        /** True if the clicks were cut to [MAX_CLICKS_PER_SEEK]. */
        val capped: Boolean = false,
    )

    /** Handles one seek to [targetMs] and returns how many clicks it was. */
    fun onSeek(targetMs: Long): Turn {
        val target = targetMs.coerceIn(0, durationMs)
        val fromLastSeek = target - lastSeekMs
        val fromReported = target - positionMs
        val delta = if (abs(fromReported) < abs(fromLastSeek)) fromReported else fromLastSeek
        lastSeekMs = target
        positionMs = target

        var clicks = 0
        var capped = false
        if (abs(delta) >= MIN_CLICK_MS) {
            learn(abs(delta))
            val size = clickMs ?: abs(delta)
            val raw = (delta.toDouble() / size).roundToInt()
            clicks = raw.coerceIn(-MAX_CLICKS_PER_SEEK, MAX_CLICKS_PER_SEEK)
            capped = clicks != raw
        }

        val edge = (durationMs * edgeFraction).toLong()
        val recentred = positionMs < edge || positionMs > durationMs - edge
        if (recentred) positionMs = centreMs
        return Turn(clicks, delta, recentred, capped)
    }

    /** Learns the click size from moves that look like one click (or the first move). */
    private fun learn(move: Long) {
        val current = clickMs
        if (current != null && move > current * 3 / 2) return // several clicks at once
        recentMoves.add(move)
        if (recentMoves.size > RECENT) recentMoves.removeAt(0)
        val sorted = recentMoves.sorted()
        clickMs = sorted[(sorted.size - 1) / 2]
    }

    companion object {
        const val DEFAULT_DURATION_MS = 6 * 3_600_000L
        const val DEFAULT_EDGE_FRACTION = 0.1

        /** Moves smaller than this aren't clicks (Android Auto's rounding). */
        const val MIN_CLICK_MS = 500L

        /** No single seek tunes more than this many clicks. */
        const val MAX_CLICKS_PER_SEEK = 10

        private const val RECENT = 9
    }
}
