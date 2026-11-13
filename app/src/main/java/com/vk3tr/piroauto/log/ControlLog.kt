package com.vk3tr.piroauto.log

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The test build's record of everything the car and the server do: every
 * player command and which app sent it, progress-bar seeks, audio focus
 * changes, connection events and audio statistics. This is the evidence
 * for spikes S2 and S3 (docs/phase1-plan.md, "Milestones").
 *
 * Kept in memory for the phone screen and appended to
 * Android/data/<app>/files/control-log.txt, which can be shared from the app
 * or pulled with adb.
 */
class ControlLog(context: Context) {
    private val file: File? = context.getExternalFilesDir(null)?.let { File(it, FILE_NAME) }
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "control-log").apply { isDaemon = true } }
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _lines = MutableStateFlow<List<String>>(emptyList())

    /** Newest last, at most [KEEP] lines. */
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    val filePath: String? get() = file?.absolutePath

    fun add(category: String, message: String) {
        val line = "${synchronized(time) { time.format(Date()) }} [$category] $message"
        Log.i(TAG, line)
        _lines.update { (it + line).takeLast(KEEP) }
        writer.execute { runCatching { file?.appendText(line + "\n") } }
    }

    fun clear() {
        _lines.value = emptyList()
        writer.execute { runCatching { file?.writeText("") } }
    }

    /** The whole file (or the in-memory lines if there is no file), for sharing. */
    fun export(): String = runCatching { file?.takeIf { it.exists() }?.readText() }.getOrNull()
        ?: _lines.value.joinToString("\n")

    private companion object {
        const val TAG = "PiroAuto"
        const val FILE_NAME = "control-log.txt"
        const val KEEP = 300
    }
}
