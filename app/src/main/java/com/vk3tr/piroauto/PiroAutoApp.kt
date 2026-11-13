package com.vk3tr.piroauto

import android.app.Application
import com.vk3tr.piroauto.log.ControlLog
import com.vk3tr.piroauto.radio.RadioController
import com.vk3tr.piroauto.radio.Settings

/**
 * Holds the app-wide objects. The media service (car) and the activity
 * (phone) run in one process and share these, so both screens always show
 * the same connection and state.
 */
class PiroAutoApp : Application() {
    lateinit var log: ControlLog
        private set
    lateinit var settings: Settings
        private set
    lateinit var radio: RadioController
        private set

    override fun onCreate() {
        super.onCreate()
        log = ControlLog(this)
        settings = Settings(this)
        radio = RadioController(this, log, settings)
        log.add("app", "Started, version ${BuildConfig.VERSION_NAME} (test build: receive only, no PTT)")
    }
}
