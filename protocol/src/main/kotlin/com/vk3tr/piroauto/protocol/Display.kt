package com.vk3tr.piroauto.protocol

import kotlin.math.roundToInt

/** Text and tuning steps for the car and phone displays. */
object Display {
    /** 7150000 -> "7.150.000", 144200000 -> "144.200.000". */
    fun frequency(hz: Long): String {
        val mhz = hz / 1_000_000
        val khz = (hz / 1_000) % 1_000
        val h = hz % 1_000
        return "%d.%03d.%03d".format(mhz, khz, h)
    }

    /** The now-playing title: "7.150.000 LSB", or a fallback while the radio hasn't reported. */
    fun title(state: RadioState): String {
        val f = state.frequencyHz ?: return "Waiting for the radio"
        val mode = state.mode?.let { " ${modeLabel(it, state.dataMode)}" } ?: ""
        return frequency(f) + mode
    }

    fun modeLabel(mode: String, dataMode: Boolean?): String {
        val m = mode.replace("_R", "-R")
        return if (dataMode == true) "$m-D" else m
    }

    /**
     * Approximate S-meter label from the raw 0..255 reading, using Icom's
     * documented points (0 = S0, 120 = S9, 241 = S9+60 dB) with straight
     * lines between them. Per-model calibration comes later.
     */
    fun smeter(raw: Int): String {
        val r = raw.coerceIn(0, 255)
        if (r <= 120) return "S${(r * 9 / 120.0).roundToInt()}"
        val db = (((r - 120) * 60 / 121.0) / 10).roundToInt() * 10
        return if (db <= 0) "S9" else "S9+${db.coerceAtMost(60)}"
    }

    /** One steering-wheel step, by mode: 100 Hz in CW and data, 5 kHz in FM, 1 kHz otherwise. */
    fun wheelStepHz(state: RadioState): Long = when {
        state.mode == null -> 1_000
        state.mode.startsWith("CW") || state.mode.startsWith("RTTY") || state.dataMode == true -> 100
        state.mode == "FM" || state.mode == "WFM" -> 5_000
        else -> 1_000
    }

    /** Rounds a target frequency to a whole number of steps. */
    fun roundToStep(hz: Long, stepHz: Long): Long = Math.round(hz.toDouble() / stepHz) * stepHz
}
