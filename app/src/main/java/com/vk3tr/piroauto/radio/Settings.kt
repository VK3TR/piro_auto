package com.vk3tr.piroauto.radio

import android.content.Context
import com.vk3tr.piroauto.ptt.MicCapture

/** Settings kept on the phone. Phase 1 adds the token, PTT settings and per-car calibration. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** PiRO's WebSocket address, e.g. ws://192.168.1.20:8080/ */
    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SERVER_URL, value.trim()).apply()

    /** Whether the app should be connected (so it reconnects after a restart or a dropped link). */
    var wantConnected: Boolean
        get() = prefs.getBoolean(KEY_WANT_CONNECTED, false)
        set(value) = prefs.edit().putBoolean(KEY_WANT_CONNECTED, value).apply()

    /** PTT is off until the operator turns it on, with a callsign and the acknowledgement. */
    var pttEnabled: Boolean
        get() = prefs.getBoolean(KEY_PTT_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_PTT_ENABLED, value).apply()

    var callsign: String
        get() = prefs.getString(KEY_CALLSIGN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CALLSIGN, value.trim().uppercase()).apply()

    /** The operator confirmed they are licensed and responsible for this station's transmissions. */
    var pttAcknowledged: Boolean
        get() = prefs.getBoolean(KEY_PTT_ACK, false)
        set(value) = prefs.edit().putBoolean(KEY_PTT_ACK, value).apply()

    var micSource: MicCapture.Source
        get() = runCatching { MicCapture.Source.valueOf(prefs.getString(KEY_MIC_SOURCE, "") ?: "") }.getOrDefault(MicCapture.Source.PHONE)
        set(value) = prefs.edit().putString(KEY_MIC_SOURCE, value.name).apply()

    /**
     * Experiment: refresh Android Auto's artwork with a spectrum snapshot
     * every this many seconds; 0 is off (the default).
     */
    var artworkIntervalS: Int
        get() = prefs.getInt(KEY_ARTWORK_INTERVAL, 0)
        set(value) = prefs.edit().putInt(KEY_ARTWORK_INTERVAL, value).apply()

    /** The app's microphone gain, in dB (PiRO has no request for the radio's mic gain). */
    var micGainDb: Int
        get() = prefs.getInt(KEY_MIC_GAIN, 0)
        set(value) = prefs.edit().putInt(KEY_MIC_GAIN, value).apply()

    /** The last frequency and mode used on a band, or null. */
    fun bandMemory(band: String): Pair<Long, String>? {
        val v = prefs.getString("band_$band", null) ?: return null
        val hz = v.substringBefore(':').toLongOrNull() ?: return null
        return hz to v.substringAfter(':')
    }

    fun saveBandMemory(band: String, hz: Long, mode: String) =
        prefs.edit().putString("band_$band", "$hz:$mode").apply()

    private companion object {
        const val KEY_MIC_GAIN = "mic_gain_db"
        const val KEY_ARTWORK_INTERVAL = "artwork_interval_s"
        const val KEY_PTT_ENABLED = "ptt_enabled"
        const val KEY_CALLSIGN = "callsign"
        const val KEY_PTT_ACK = "ptt_acknowledged"
        const val KEY_MIC_SOURCE = "mic_source"
        const val KEY_SERVER_URL = "server_url"
        const val KEY_WANT_CONNECTED = "want_connected"
    }
}
