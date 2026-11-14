package com.vk3tr.piroauto.radio

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import com.vk3tr.piroauto.audio.AudioPipeline
import com.vk3tr.piroauto.audio.AudioStats
import com.vk3tr.piroauto.log.ControlLog
import com.vk3tr.piroauto.net.PiroLink
import com.vk3tr.piroauto.protocol.Display
import com.vk3tr.piroauto.protocol.ProgressBarKnob
import com.vk3tr.piroauto.protocol.RadioState
import com.vk3tr.piroauto.protocol.RadioStateReducer
import com.vk3tr.piroauto.protocol.ServerMessage
import com.vk3tr.piroauto.protocol.valueAsLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Where the link to PiRO is. */
sealed interface Connection {
    data object Idle : Connection
    data class Connecting(val url: String) : Connection
    data class Connected(val url: String) : Connection
    data class Retrying(val reason: String, val inSeconds: Int) : Connection
}

/**
 * Owns the link to PiRO, the radio state, receive audio and tuning, for both
 * the car (through the media service) and the phone screen.
 *
 * Test build: receive only. Nothing here can key the radio: there is no PTT
 * request and no microphone code. Progress-bar seeks are logged with the
 * tuning they stand for but don't tune.
 */
class RadioController(
    context: Context,
    private val log: ControlLog,
    private val settings: Settings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // the server pings every 15 s; OkHttp answers
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(RadioState())
    val state: StateFlow<RadioState> = _state.asStateFlow()

    private val _connection = MutableStateFlow<Connection>(Connection.Idle)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    /** True while the car (or phone) has paused playback; audio is muted, not stopped. */
    private val _muted = MutableStateFlow(false)
    val muted: StateFlow<Boolean> = _muted.asStateFlow()

    /** The console knob on Android Auto's progress bar (docs/phase1-plan.md, "Console and steering-wheel controls"). */
    val knob = ProgressBarKnob()

    private val _tuneRate = MutableStateFlow(Display.TuneRate.NORMAL)
    val tuneRate: StateFlow<Display.TuneRate> = _tuneRate.asStateFlow()

    // Focus changes are logged by the pipeline; a receive-only build needs no other action.
    private val audio = AudioPipeline(context, log) { }
    val audioStats: StateFlow<AudioStats> get() = audio.stats

    private var link: PiroLink? = null
    private var url: String = ""
    private var sessionJob: Job? = null
    private var reconnectJob: Job? = null
    private var attempts = 0

    // Fast tuning (docs/protocol-spec.md, "Fast tuning"): one request in
    // flight, newest target only, at most 10 a second.
    private val tuneTargets = Channel<Long>(Channel.CONFLATED)
    private var pendingTarget: Long? = null

    private val opusAvailable: Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .any { info -> !info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_AUDIO_OPUS, true) } }

    init {
        scope.launch { tuneLoop() }
        if (settings.wantConnected && settings.serverUrl.isNotEmpty()) connect(settings.serverUrl)
    }

    fun connect(serverUrl: String) {
        val u = serverUrl.trim()
        if (u.isEmpty()) return
        settings.serverUrl = u
        settings.wantConnected = true
        url = u
        attempts = 0
        open()
    }

    fun disconnect() {
        settings.wantConnected = false
        reconnectJob?.cancel()
        closeLink()
        _connection.value = Connection.Idle
        log.add("link", "Disconnected by the operator")
    }

    private fun open() {
        closeLink()
        reconnectJob?.cancel()
        _connection.value = Connection.Connecting(url)
        log.add("link", "Connecting to $url")
        val l = PiroLink(http, Listener())
        link = l
        runCatching { l.connect(url) }.onFailure { failed(it.message ?: "Bad address") }
    }

    private fun closeLink() {
        sessionJob?.cancel()
        sessionJob = null
        link?.close()
        link = null
        audio.stop()
    }

    private fun failed(reason: String) {
        closeLink()
        if (!settings.wantConnected) return
        val delaySeconds = minOf(30, 1 shl minOf(attempts, 5))
        attempts++
        _connection.value = Connection.Retrying(reason, delaySeconds)
        log.add("link", "Lost: $reason; retrying in $delaySeconds s")
        ConnectionHints.forFailure(reason, url)?.let { log.add("hint", it) }
        reconnectJob = scope.launch {
            delay(delaySeconds * 1000L)
            open()
        }
    }

    private inner class Listener : PiroLink.Listener {
        override fun onOpen() {
            scope.launch {
                attempts = 0
                _connection.value = Connection.Connected(url)
                log.add("link", "Connected")
            }
        }

        override fun onEvent(event: ServerMessage.Event) {
            scope.launch { handle(event) }
        }

        override fun onBinary(frame: ByteArray) = audio.offer(frame)

        override fun onClosed(reason: String) {
            scope.launch { failed(reason) }
        }
    }

    private fun handle(event: ServerMessage.Event) {
        val before = _state.value
        val after = RadioStateReducer.apply(before, event)
        _state.value = after
        when (event.type) {
            "connected" -> onSnapshot(after)
            "transmitting" -> if (after.transmitting != before.transmitting) log.add("radio", "Transmitting (another client): ${after.transmitting}")
            "lan-control" -> log.add("radio", "LAN control: ${after.lanControlClient ?: "released"}")
            "rig-error", "audio-error" -> log.add("radio", "${event.type}: ${event.data}")
        }
    }

    private fun onSnapshot(s: RadioState) {
        log.add(
            "radio",
            "Snapshot: PiRO build ${s.appVersion ?: "?"}, ${Display.title(s)}, codecs ${s.audioCodecs}, " +
                "scope ${if (s.scopeEnabled) "on" else "off"}, ${s.clients} client(s)" +
                if (s.activeAppModes.isNotEmpty()) ", app modes ${s.activeAppModes}" else "",
        )
        sessionJob?.cancel()
        sessionJob = scope.launch {
            startAudio(s)
            pollMeters()
        }
    }

    private suspend fun startAudio(s: RadioState) {
        val l = link ?: return
        val codec = when {
            "opus" in s.audioCodecs && opusAvailable -> "opus"
            "adpcm" in s.audioCodecs -> "adpcm"
            else -> null
        }
        if (codec == null) {
            log.add("audio", "Server offers no compressed audio (${s.audioCodecs}); no receive audio")
            return
        }
        try {
            l.call("setAudioCodec", mapOf("codec" to JsonPrimitive(codec)))
            audio.setUserMuted(_muted.value)
            audio.start()
            log.add("audio", "Asked the server for $codec")
        } catch (e: Exception) {
            log.add("audio", "setAudioCodec failed: ${e.message}")
        }
    }

    private suspend fun pollMeters() {
        while (scope.isActive) {
            val l = link ?: return
            if (!_state.value.transmitting) {
                runCatching { l.call("getSMeter") }.getOrNull()?.valueAsLong()?.let { raw ->
                    _state.update { it.copy(smeterRaw = raw.toInt()) }
                }
            }
            delay(500)
        }
    }

    /** Tunes by [steps] wheel steps (next/previous, or the phone's buttons). */
    fun step(steps: Int, source: String) {
        val step = Display.wheelStepHz(_state.value)
        tuneBy(steps, step, source)
    }

    /**
     * A progress-bar seek from the console knob or a drag: turned into knob
     * clicks by [knob] and tuned at the current tune rate.
     */
    fun progressBarSeek(positionMs: Long, source: String) {
        val turn = knob.onSeek(positionMs)
        log.add(
            "seek",
            "$source: position $positionMs ms, moved ${turn.deltaMs} ms = ${turn.clicks} click(s) " +
                "of ${knob.clickMs ?: "?"} ms" + if (turn.recentred) "; bar back to the middle" else "",
        )
        if (turn.clicks != 0) tuneBy(turn.clicks, Display.knobStepHz(_state.value, _tuneRate.value), "knob")
    }

    /** Cycles the knob's tune rate: Fine, Normal, Fast. */
    fun cycleTuneRate(source: String) {
        val next = _tuneRate.value.next()
        _tuneRate.value = next
        log.add("tune", "$source: tune rate ${next.label} (${Display.knobStepHz(_state.value, next)} Hz a click)")
    }

    private fun tuneBy(steps: Int, stepHz: Long, source: String) {
        val s = _state.value
        val base = pendingTarget ?: s.frequencyHz ?: run {
            log.add("tune", "$source: no frequency yet, ignored")
            return
        }
        if (s.transmitting) {
            log.add("tune", "$source: radio is transmitting, ignored")
            return
        }
        val target = Display.roundToStep(base + steps * stepHz, stepHz)
        log.add("tune", "$source: ${if (steps > 0) "+" else ""}$steps x $stepHz Hz -> ${Display.frequency(target)}")
        pendingTarget = target
        tuneTargets.trySend(target)
    }

    fun setMuted(muted: Boolean, source: String) {
        if (_muted.value == muted) return
        _muted.value = muted
        audio.setUserMuted(muted)
        log.add("player", "$source: ${if (muted) "muted" else "unmuted"}")
    }

    private suspend fun tuneLoop() {
        for (target in tuneTargets) {
            val l = link
            if (l == null) {
                pendingTarget = null
                continue
            }
            val started = System.currentTimeMillis()
            try {
                val result = l.call("setFrequency", mapOf("value" to JsonPrimitive(target)))
                result.valueAsLong()?.let { hz -> _state.update { it.copy(frequencyHz = hz) } }
            } catch (e: Exception) {
                log.add("tune", "setFrequency ${Display.frequency(target)} failed: ${e.message}")
            }
            val elapsed = System.currentTimeMillis() - started
            log.add("tune", "setFrequency took $elapsed ms")
            delay(maxOf(0, MIN_TUNE_INTERVAL_MS - elapsed))
            if (pendingTarget == target) pendingTarget = null // no newer target: the burst is over
        }
    }

    private companion object {
        const val MIN_TUNE_INTERVAL_MS = 100L
    }
}
