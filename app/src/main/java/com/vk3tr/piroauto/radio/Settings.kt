package com.vk3tr.piroauto.radio

import android.content.Context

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

    private companion object {
        const val KEY_SERVER_URL = "server_url"
        const val KEY_WANT_CONNECTED = "want_connected"
    }
}
