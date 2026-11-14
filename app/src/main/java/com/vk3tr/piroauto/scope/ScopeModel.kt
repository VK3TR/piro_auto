package com.vk3tr.piroauto.scope

import com.vk3tr.piroauto.protocol.ScopeLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The RF waterfall's data: the latest scope line (for the spectrum trace)
 * and the last [ROWS] lines as colours (for the waterfall), newest first.
 * Fed from the network thread; read by the phone screen.
 *
 * Amplitude is the radio's raw value; Icom documents 0..160 on the IC-7300
 * (docs/protocol-spec.md, "Scope lines"), so [FULL_SCALE] is 160 for now.
 */
class ScopeModel {
    private val lock = Any()
    private var width = 0
    private var ring = IntArray(0)
    private var head = 0 // next row to write
    private var filled = 0

    @Volatile
    var latest: ScopeLine? = null
        private set

    private val _version = MutableStateFlow(0L)

    /** Changes with every line, so the screen knows to redraw. */
    val version: StateFlow<Long> = _version.asStateFlow()

    fun add(line: ScopeLine) {
        if (line.points.isEmpty()) return
        synchronized(lock) {
            if (line.points.size != width) {
                width = line.points.size
                ring = IntArray(width * ROWS)
                head = 0
                filled = 0
            }
            val base = head * width
            for (i in 0 until width) ring[base + i] = PALETTE[level(line.points[i])]
            head = (head + 1) % ROWS
            if (filled < ROWS) filled++
        }
        latest = line
        _version.value = _version.value + 1
    }

    fun clear() {
        synchronized(lock) {
            width = 0
            ring = IntArray(0)
            head = 0
            filled = 0
        }
        latest = null
        _version.value = _version.value + 1
    }

    /**
     * Copies the waterfall into [dest] (resized if needed), newest row at
     * the top, and returns its width; 0 if there is nothing yet.
     */
    fun copyWaterfall(dest: IntArray): Pair<Int, IntArray> = synchronized(lock) {
        if (width == 0) return 0 to dest
        val out = if (dest.size == width * ROWS) dest else IntArray(width * ROWS)
        out.fill(PALETTE[0])
        for (r in 0 until filled) {
            val src = ((head - 1 - r + ROWS) % ROWS) * width
            System.arraycopy(ring, src, out, r * width, width)
        }
        width to out
    }

    companion object {
        const val ROWS = 200
        const val FULL_SCALE = 160

        /** 0..255 from a raw amplitude, scaled to [FULL_SCALE]. */
        fun level(raw: Int): Int = (raw.coerceIn(0, FULL_SCALE) * 255) / FULL_SCALE

        /** Black, deep blue, sky blue, yellow, red: weak signals stay dark, strong ones stand out. */
        val PALETTE: IntArray = run {
            val stops = arrayOf(
                0.00 to intArrayOf(0, 0, 0),
                0.25 to intArrayOf(10, 20, 140),
                0.50 to intArrayOf(0, 170, 255),
                0.75 to intArrayOf(255, 230, 0),
                1.00 to intArrayOf(255, 40, 0),
            )
            IntArray(256) { i ->
                val t = i / 255.0
                val k = stops.indexOfLast { it.first <= t }.coerceAtMost(stops.size - 2)
                val (t0, c0) = stops[k]
                val (t1, c1) = stops[k + 1]
                val f = ((t - t0) / (t1 - t0)).coerceIn(0.0, 1.0)
                val rgb = IntArray(3) { (c0[it] + (c1[it] - c0[it]) * f).toInt() }
                (0xFF shl 24) or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
            }
        }
    }
}
