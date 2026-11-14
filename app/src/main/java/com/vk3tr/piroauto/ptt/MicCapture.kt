package com.vk3tr.piroauto.ptt

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.vk3tr.piroauto.log.ControlLog
import com.vk3tr.piroauto.protocol.BinaryTag
import com.vk3tr.piroauto.protocol.Decimator
import com.vk3tr.piroauto.protocol.ImaAdpcm
import com.vk3tr.piroauto.protocol.MicGain
import com.vk3tr.piroauto.protocol.tagged
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Microphone audio for PTT, and the evidence for spike S1 (can the app use
 * the car's microphone?).
 *
 * Records 48 kHz mono, lowers it to 12 kHz and encodes 20 ms IMA ADPCM
 * blocks (tag 0x08), which PiRO accepts as microphone audio
 * (docs/protocol-spec.md, "Audio formats"). Opus for transmit comes later.
 *
 * [Source.CAR_BLUETOOTH] puts the phone in communication mode and routes
 * the microphone to the car's Bluetooth hands-free link, as voice-chat apps
 * do. Every start logs which microphone Android actually used, and every
 * stop logs the level, so a silenced or wrong microphone shows in the log.
 */
class MicCapture(private val context: Context, private val log: ControlLog) {
    enum class Source(val label: String) {
        PHONE("phone microphone"),
        CAR_BLUETOOTH("car microphone (Bluetooth hands-free)"),
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)

    @Volatile private var running = false

    /** Gain applied before sending, in dB (see MicGain). */
    @Volatile var gainDb: Int = 0
    private var thread: Thread? = null
    private var commMode = false

    // Statistics for the stop summary (audio thread writes, stop() reads after join)
    private var frames = 0
    private var silentFrames = 0
    private var peak = 0
    private var sumSquares = 0.0
    private var samples = 0L
    private var device = "unknown"
    private var clippedSamples = 0L

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Starts recording; [onFrame] receives each tagged ADPCM frame on the
     * audio thread. Returns false (and logs why) if the microphone can't start.
     */
    @SuppressLint("MissingPermission") // checked by hasPermission()
    @Synchronized
    fun start(source: Source, onFrame: (ByteArray) -> Unit): Boolean {
        if (running) return true
        if (!hasPermission()) {
            log.add("mic", "No microphone permission")
            return false
        }
        frames = 0; silentFrames = 0; peak = 0; sumSquares = 0.0; samples = 0; device = "unknown"; clippedSamples = 0
        var bluetooth: AudioDeviceInfo? = null
        val audioSource = when (source) {
            Source.PHONE -> MediaRecorder.AudioSource.MIC
            Source.CAR_BLUETOOTH -> {
                bluetooth = routeToBluetooth()
                MediaRecorder.AudioSource.VOICE_COMMUNICATION
            }
        }
        val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(audioSource, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes, CHUNK * 2 * 4))
        } catch (e: Exception) {
            log.add("mic", "Couldn't open the ${source.label}: ${e.message}")
            restoreRouting()
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            log.add("mic", "Couldn't open the ${source.label} (not initialised)")
            record.release()
            restoreRouting()
            return false
        }
        if (bluetooth != null) record.setPreferredDevice(bluetooth)
        record.addOnRoutingChangedListener(
            { router -> log.add("mic", "Android changed the microphone to: ${describe(router.routedDevice)}") },
            Handler(Looper.getMainLooper()),
        )
        running = true
        thread = Thread({ run(record, onFrame, waitForBluetooth = source == Source.CAR_BLUETOOTH) }, "piro-mic").apply { start() }
        log.add("mic", "Recording from the ${source.label}")
        return true
    }

    /** Stops recording and logs the summary. Safe to call when not running. */
    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        thread?.join(1_000)
        thread = null
        restoreRouting()
        val rmsDb = if (samples > 0) db(sqrt(sumSquares / samples)) else Double.NEGATIVE_INFINITY
        log.add(
            "mic",
            "Stopped: $frames frames (${frames * 20 / 1000.0} s) from $device; peak ${"%.0f".format(db(peak.toDouble()))} dBFS, " +
                "average ${"%.0f".format(rmsDb)} dBFS, gain $gainDb dB, $clippedSamples clipped samples" +
                if (frames > 0 && silentFrames == frames) "; ALL SILENT: Android gave the app no microphone audio" else
                    if (silentFrames > 0) "; $silentFrames silent frames" else "",
        )
    }

    private fun run(record: AudioRecord, onFrame: (ByteArray) -> Unit, waitForBluetooth: Boolean) {
        val decimator = Decimator(RATE / ImaAdpcm.SAMPLE_RATE)
        val encoder = ImaAdpcm.EncoderState()
        val chunk = ShortArray(CHUNK)
        val pending = ArrayList<Short>(ImaAdpcm.BLOCK_SAMPLES * 2)
        try {
            record.startRecording()
            if (waitForBluetooth) awaitBluetooth(record, chunk)
            var first = true
            while (running) {
                var read = 0
                while (read < CHUNK && running) {
                    val n = record.read(chunk, read, CHUNK - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < CHUNK) continue
                if (first) {
                    first = false
                    device = describe(record.routedDevice)
                    log.add("mic", "Android routed the microphone to: $device")
                }
                clippedSamples += MicGain.apply(chunk, gainDb)
                var chunkPeak = 0
                for (s in chunk) {
                    val a = abs(s.toInt())
                    if (a > chunkPeak) chunkPeak = a
                    sumSquares += s.toDouble() * s
                }
                samples += CHUNK
                if (chunkPeak > peak) peak = chunkPeak
                if (chunkPeak <= 1) silentFrames++
                frames++
                for (s in decimator.process(chunk)) pending.add(s)
                while (pending.size >= ImaAdpcm.BLOCK_SAMPLES) {
                    val block = ShortArray(ImaAdpcm.BLOCK_SAMPLES) { pending[it] }
                    pending.subList(0, ImaAdpcm.BLOCK_SAMPLES).clear()
                    onFrame(tagged(BinaryTag.AUDIO_ADPCM, ImaAdpcm.encodeBlock(block, encoder)))
                }
            }
        } catch (e: Exception) {
            log.add("mic", "Microphone failed: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    /**
     * The car's Bluetooth hands-free audio link takes a moment to come up
     * after it is selected. Reads (and drops) audio until Android routes the
     * recording to it, for up to [BLUETOOTH_WAIT_MS].
     */
    private fun awaitBluetooth(record: AudioRecord, chunk: ShortArray) {
        val started = System.currentTimeMillis()
        while (running) {
            val elapsed = System.currentTimeMillis() - started
            if (record.routedDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                log.add("mic", "Bluetooth hands-free microphone ready after $elapsed ms")
                return
            }
            if (elapsed > BLUETOOTH_WAIT_MS) {
                log.add("mic", "Bluetooth hands-free microphone not ready after $BLUETOOTH_WAIT_MS ms; using ${describe(record.routedDevice)}")
                return
            }
            if (record.read(chunk, 0, chunk.size) <= 0) Thread.sleep(10)
        }
    }

    /** Selects the car's hands-free link as the communication device; returns it, or null if there is none. */
    private fun routeToBluetooth(): AudioDeviceInfo? {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        commMode = true
        if (Build.VERSION.SDK_INT >= 31) {
            val sco = audioManager.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            if (sco == null) {
                log.add("mic", "No Bluetooth hands-free device available; Android will use its default microphone")
                return null
            }
            val ok = audioManager.setCommunicationDevice(sco)
            log.add("mic", "Bluetooth hands-free (${sco.productName}): ${if (ok) "selected" else "refused"}")
            return sco
        } else {
            @Suppress("DEPRECATION")
            audioManager.startBluetoothSco()
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = true
            log.add("mic", "Asked for Bluetooth hands-free (Android 10/11 method)")
            return null
        }
    }

    private fun restoreRouting() {
        if (!commMode) return
        commMode = false
        if (Build.VERSION.SDK_INT >= 31) {
            audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            audioManager.stopBluetoothSco()
        }
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    private fun describe(d: AudioDeviceInfo?): String {
        if (d == null) return "unknown (Android didn't say)"
        val type = when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "phone's built-in microphone"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth hands-free"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB audio"
            AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
            else -> "device type ${d.type}"
        }
        return "$type \"${d.productName}\""
    }

    private fun db(amplitude: Double): Double = if (amplitude <= 0) -96.0 else 20 * log10(amplitude / 32768.0)

    private companion object {
        const val RATE = 48_000
        const val CHUNK = 960 // 20 ms at 48 kHz
        const val BLUETOOTH_WAIT_MS = 2_000L
    }
}
