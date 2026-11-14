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
import com.vk3tr.piroauto.protocol.BinaryTag
import com.vk3tr.piroauto.protocol.PttRules
import com.vk3tr.piroauto.protocol.ScopeLine
import com.vk3tr.piroauto.protocol.ServerMessage
import com.vk3tr.piroauto.protocol.binaryTag
import com.vk3tr.piroauto.ptt.MicCapture
import com.vk3tr.piroauto.ptt.PttController
import com.vk3tr.piroauto.ptt.PttPhase
import com.vk3tr.piroauto.ptt.Tones
import com.vk3tr.piroauto.scope.ScopeModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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
 * Owns the link to PiRO, the radio state, receive audio, tuning, PTT and
 * the RF waterfall, for both the car (through the media service) and the
 * phone screen.
 *
 * PTT follows docs/phase1-plan.md, "PTT design and safety": [PttRules]
 * decides, [PttController] carries it out. PTT is off until enabled in
 * settings with a callsign and the acknowledgement.
 */
class RadioController(
    private val context: Context,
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

    // Focus changes are logged by the pipeline; losing focus (a phone call, say) unkeys.
    private val audio: AudioPipeline = AudioPipeline(context, log) { event ->
        if (event == AudioPipeline.FocusEvent.LOST || event == AudioPipeline.FocusEvent.LOST_TRANSIENT) {
            scope.launch { ptt.unkey("audio focus lost ($event)") }
        }
    }
    val audioStats: StateFlow<AudioStats> get() = audio.stats

    /** The RF waterfall's data, from PiRO's scope lines. */
    val spectrum = ScopeModel()

    private val mic = MicCapture(context, log)
    private val tones = Tones()
    val ptt: PttController = PttController(scope, log, mic, tones, { link }) { muted -> audio.setPttMuted(muted) }

    private val _micTesting = MutableStateFlow(false)
    val micTesting: StateFlow<Boolean> = _micTesting.asStateFlow()

    /** The app that sent the latest player command, set by the media service before the player acts on it. */
    @Volatile
    var lastCommandFrom: String? = null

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
        scope.launch {
            if (ptt.keyed) {
                // Release PTT properly before the connection goes.
                ptt.unkey("disconnecting")
                withTimeoutOrNull(3_000) { ptt.state.first { it.phase == PttPhase.OFF } }
            }
            closeLink()
            _connection.value = Connection.Idle
            log.add("link", "Disconnected by the operator")
        }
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
        if (ptt.keyed) ptt.linkLost()
        if (_micTesting.value) mic.stop()
        sessionJob?.cancel()
        sessionJob = null
        spectrum.clear()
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

        override fun onBinary(frame: ByteArray) {
            if (binaryTag(frame) == BinaryTag.SCOPE_LINE) {
                ScopeLine.parse(frame)?.let(spectrum::add)
            } else {
                audio.offer(frame)
            }
        }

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
                "of ${knob.clickMs ?: "?"} ms" +
                (if (turn.capped) " (capped at ${ProgressBarKnob.MAX_CLICKS_PER_SEEK})" else "") +
                (if (turn.recentred) "; bar back to the middle" else ""),
        )
        if (turn.clicks != 0) tuneBy(turn.clicks, Display.knobStepHz(_state.value, _tuneRate.value), "knob")
    }

    /** Tunes to [hz] (a tap on the RF waterfall), rounded to the knob's Normal step for the mode. */
    fun tuneTo(hz: Long, source: String) {
        val s = _state.value
        if (s.transmitting) {
            log.add("tune", "$source: radio is transmitting, ignored")
            return
        }
        val step = Display.knobStepHz(s, Display.TuneRate.NORMAL)
        val target = Display.roundToStep(hz, step)
        log.add("tune", "$source: -> ${Display.frequency(target)}")
        pendingTarget = target
        tuneTargets.trySend(target)
    }

    /** Asks the radio for a scope span (each side of centre); PiRO rounds up to the radio's presets. */
    fun setScopeSpan(spanHz: Long) {
        val l = link ?: return
        scope.launch {
            try {
                val result = l.call("setScopeSpan", mapOf("spanHz" to JsonPrimitive(spanHz)))
                log.add("scope", "Span set: $result")
            } catch (e: Exception) {
                log.add("scope", "setScopeSpan failed: ${e.message}")
            }
        }
    }

    /**
     * A play or pause from the player (the car's play/pause key, its screen,
     * or the phone). Returns true if the player should take the new state
     * (PTT off: play/pause mutes), false to stay playing (PTT on: pause keys).
     */
    fun onPlayPause(playWhenReady: Boolean): Boolean {
        val from = lastCommandFrom
        val d = PttRules.onPlayPause(
            pause = !playWhenReady,
            fromPackage = from,
            ownPackage = context.packageName,
            pttEnabled = settings.pttEnabled,
            keyed = ptt.keyed,
            msSinceLastToggle = ptt.msSinceLastToggle,
        )
        when (d.action) {
            PttRules.Action.KEY -> pttKey("${if (playWhenReady) "play" else "pause"} from $from")
            PttRules.Action.UNKEY -> ptt.unkey(d.reason)
            PttRules.Action.MUTE -> setMuted(true, "player")
            PttRules.Action.UNMUTE -> setMuted(false, "player")
            PttRules.Action.IGNORE -> log.add("ptt", "Ignored: ${d.reason}")
        }
        return d.action == PttRules.Action.MUTE || d.action == PttRules.Action.UNMUTE
    }

    /** The phone's PTT button: keys, or unkeys if keyed. */
    fun pttToggle(source: String) {
        if (ptt.keyed) ptt.unkey(source) else pttKey(source)
    }

    private fun pttKey(source: String) {
        if (_micTesting.value) {
            log.add("ptt", "$source: refused, the microphone test is running")
            return
        }
        val refusal = PttRules.refusal(
            state = _state.value,
            connected = _connection.value is Connection.Connected,
            pttEnabled = settings.pttEnabled,
            callsign = settings.callsign,
            acknowledged = settings.pttAcknowledged,
            micPermission = mic.hasPermission(),
        )
        if (refusal == null && _muted.value) setMuted(false, "PTT")
        ptt.key(source, refusal, settings.micSource)
    }

    /** Records 5 s from the chosen microphone and logs where it came from and how loud it was. Never transmits. */
    fun micTest() {
        if (ptt.keyed || _micTesting.value) return
        val source = settings.micSource
        if (!mic.start(source) { /* discarded: nothing is sent */ }) return
        _micTesting.value = true
        log.add("mic", "Microphone test: speak for 5 s (nothing is transmitted)")
        scope.launch {
            delay(5_000)
            mic.stop()
            _micTesting.value = false
        }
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
