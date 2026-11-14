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
import com.vk3tr.piroauto.protocol.Band
import com.vk3tr.piroauto.protocol.Bands
import com.vk3tr.piroauto.protocol.BinaryTag
import com.vk3tr.piroauto.protocol.MicGain
import com.vk3tr.piroauto.protocol.VoiceCommand
import com.vk3tr.piroauto.protocol.VoiceCommands
import com.vk3tr.piroauto.protocol.boolField
import com.vk3tr.piroauto.protocol.longField
import kotlinx.serialization.json.JsonElement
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

    private val mic = MicCapture(context, log).also { it.gainDb = settings.micGainDb }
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
        var tick = 0
        while (scope.isActive) {
            val l = link ?: return
            if (!_state.value.transmitting) {
                runCatching { l.call("getSMeter") }.getOrNull()?.valueAsLong()?.let { raw ->
                    _state.update { it.copy(smeterRaw = raw.toInt()) }
                }
                // Settings PiRO doesn't broadcast: one every 2 s, in turn (docs/protocol-spec.md, "Requests").
                if (tick % 4 == 0) pollSetting(l, (tick / 4) % 5)
            }
            tick++
            delay(500)
        }
    }

    private suspend fun pollSetting(l: PiroLink, which: Int) {
        val r = runCatching {
            l.call(listOf("getPreamp", "getNoiseReduction", "getNotch", "getTuner", "getTxPower")[which])
        }.getOrNull() ?: return
        _state.update {
            when (which) {
                0 -> it.copy(preamp = r.valueAsLong()?.toInt())
                1 -> it.copy(noiseReduction = r.boolField("on"))
                2 -> it.copy(notch = r.boolField("on"))
                3 -> it.copy(tuner = r.valueAsLong()?.toInt())
                else -> it.copy(txPowerW = r.longField("watts")?.toInt())
            }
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

    // ---- The controls page: band, mode and functions ----

    /** Goes to [band]: the last frequency and mode used there, or the band's default. */
    fun selectBand(band: Band) {
        val s = _state.value
        val l = link ?: return
        if (s.transmitting) {
            log.add("control", "Band ${band.name}: refused while transmitting")
            return
        }
        // Remember where we were on the band we're leaving.
        val f = s.frequencyHz
        val m = s.mode
        val here = Bands.of(f)
        if (here != null && f != null && m != null) settings.saveBandMemory(here.name, f, m)
        val (hz, mode) = settings.bandMemory(band.name) ?: (band.defaultHz to band.defaultMode)
        scope.launch {
            try {
                if (!s.freeDv && mode != s.mode) {
                    l.call("setMode", mapOf("mode" to JsonPrimitive(mode), "filter" to JsonPrimitive(s.filter ?: 1)))
                    _state.update { it.copy(mode = mode) }
                }
                pendingTarget = null
                val r = l.call("setFrequency", mapOf("value" to JsonPrimitive(hz)))
                r.valueAsLong()?.let { f -> _state.update { it.copy(frequencyHz = f) } }
                log.add("control", "Band ${band.name}: ${Display.frequency(hz)}" + if (s.freeDv) " (FreeDV)" else " $mode")
            } catch (e: Exception) {
                log.add("control", "Band ${band.name} failed: ${e.message}")
            }
        }
    }

    /** LSB, USB, AM, FM (voice, DATA off), or "FreeDV" (PiRO's FreeDV mode). */
    fun selectMode(mode: String) {
        val s = _state.value
        val l = link ?: return
        if (s.transmitting) {
            log.add("control", "Mode $mode: refused while transmitting")
            return
        }
        scope.launch {
            try {
                if (mode == FREEDV) {
                    if (!s.freeDv) setFreeDv(l, true)
                } else {
                    if (s.freeDv) setFreeDv(l, false)
                    l.call("setMode", mapOf("mode" to JsonPrimitive(mode), "filter" to JsonPrimitive(s.filter ?: 1)))
                    _state.update { it.copy(mode = mode) }
                    if (s.dataMode == true) {
                        l.call("setDataMode", mapOf("on" to JsonPrimitive(false)))
                        _state.update { it.copy(dataMode = false) }
                    }
                }
                log.add("control", "Mode $mode")
            } catch (e: Exception) {
                log.add("control", "Mode $mode failed: ${e.message}")
            }
        }
    }

    private suspend fun setFreeDv(l: PiroLink, on: Boolean) {
        l.call("setFreeDvActive", mapOf("active" to JsonPrimitive(on)))
        // PiRO doesn't send our own change back as an event.
        _state.update { it.copy(activeAppModes = if (on) it.activeAppModes + "freeDvActive" else it.activeAppModes - "freeDvActive") }
    }

    fun cyclePreamp() {
        val next = ((_state.value.preamp ?: 0) + 1) % 3
        control("Pre-amp ${listOf("off", "1", "2")[next]}", "setPreamp", "value" to JsonPrimitive(next)) { r ->
            _state.update { it.copy(preamp = r.valueAsLong()?.toInt() ?: next) }
        }
    }

    fun toggleNoiseReduction() {
        val on = _state.value.noiseReduction != true
        control("NR ${onOff(on)}", "setNoiseReduction", "on" to JsonPrimitive(on)) { _state.update { it.copy(noiseReduction = on) } }
    }

    fun toggleNotch() {
        val on = _state.value.notch != true
        control("Notch ${onOff(on)}", "setNotch", "on" to JsonPrimitive(on)) { _state.update { it.copy(notch = on) } }
    }

    fun toggleHamNoise() {
        val on = !_state.value.hamNoise
        control("HamNoise ${onOff(on)}", "setHamnoiseEnabled", "enabled" to JsonPrimitive(on)) { _state.update { it.copy(hamNoise = on) } }
    }

    fun toggleSquelch() {
        val on = !_state.value.squelchEnabled
        control("Squelch ${onOff(on)}", "setVoiceSquelch", "enabled" to JsonPrimitive(on)) { r ->
            _state.update { it.copy(squelchEnabled = r.boolField("enabled") ?: on, squelchActive = r.boolField("active") ?: it.squelchActive) }
        }
    }

    fun cycleFilter() {
        val next = (_state.value.filter ?: 1) % 3 + 1
        control("Filter $next", "setFilter", "value" to JsonPrimitive(next)) { _state.update { it.copy(filter = next) } }
    }

    fun setTxPower(watts: Int) {
        control("TX power $watts W", "setTxPower", "watts" to JsonPrimitive(watts)) { r ->
            _state.update { it.copy(txPowerW = r.longField("watts")?.toInt() ?: watts) }
        }
    }

    /** Starts the antenna tuner. It transmits a carrier, so the PTT rules apply. */
    fun startTune() {
        val refusal = PttRules.refusal(
            state = _state.value,
            connected = _connection.value is Connection.Connected,
            pttEnabled = settings.pttEnabled,
            callsign = settings.callsign,
            acknowledged = settings.pttAcknowledged,
            micPermission = true, // the tuner doesn't use the microphone
        )
        if (refusal != null || ptt.keyed) {
            log.add("control", "Tune: refused, ${refusal ?: "PTT is keyed"}")
            tones.refused()
            return
        }
        control("Tune (the tuner transmits a carrier)", "setTuner", "value" to JsonPrimitive(2)) { _state.update { it.copy(tuner = 1) } }
    }

    fun setMicGain(db: Int) {
        val g = db.coerceIn(MicGain.MIN_DB, MicGain.MAX_DB)
        settings.micGainDb = g
        mic.gainDb = g
        log.add("mic", "Mic gain ${if (g > 0) "+" else ""}$g dB")
    }

    /** Sends one setting request; refused locally while transmitting (PiRO would refuse it too). */
    private fun control(label: String, type: String, param: Pair<String, JsonElement>, onOk: (JsonElement) -> Unit) {
        val l = link ?: return
        if (_state.value.transmitting) {
            log.add("control", "$label: refused while transmitting")
            return
        }
        scope.launch {
            try {
                onOk(l.call(type, mapOf(param)))
                log.add("control", label)
            } catch (e: Exception) {
                log.add("control", "$label failed: ${e.message}")
            }
        }
    }

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    // ---- Voice commands (Google Assistant: "play QSY to 7145 on PiRO Auto") ----

    /**
     * Carries out a spoken (or typed) command. Voice never keys the radio or
     * starts the tuner; it is refused while transmitting, and band and mode
     * changes are refused while another user's digital mode runs, because a
     * voice command can't ask first. A tone says accepted or refused.
     */
    fun voice(query: String, source: String) {
        val cmd = VoiceCommands.parse(query)
        log.add("voice", "$source: \"$query\" -> ${cmd?.let(::describe) ?: "not understood (\"${VoiceCommands.normalise(query)}\")"}")
        val refusal = when {
            cmd == null -> "not understood"
            _connection.value !is Connection.Connected -> "not connected"
            _state.value.transmitting -> "the radio is transmitting"
            (cmd is VoiceCommand.ChangeBand || cmd is VoiceCommand.ChangeMode) && _state.value.otherAppModes.isNotEmpty() ->
                "a digital mode is in use (${_state.value.otherAppModes.joinToString()}); use the phone's buttons"
            cmd is VoiceCommand.TuneBy && (pendingTarget ?: _state.value.frequencyHz) == null -> "no frequency yet"
            else -> null
        }
        if (refusal != null) {
            if (cmd != null) log.add("voice", "Refused: $refusal")
            tones.refused()
            return
        }
        when (cmd) {
            is VoiceCommand.TuneTo -> tuneExact(cmd.hz, "voice")
            is VoiceCommand.TuneBy -> tuneExact((pendingTarget ?: _state.value.frequencyHz!!) + cmd.deltaHz, "voice")
            is VoiceCommand.ChangeBand -> selectBand(cmd.band)
            is VoiceCommand.ChangeMode -> selectMode(cmd.mode)
            null -> Unit
        }
        tones.accepted()
    }

    private fun describe(cmd: VoiceCommand): String = when (cmd) {
        is VoiceCommand.TuneTo -> "tune to ${Display.frequency(cmd.hz)}"
        is VoiceCommand.TuneBy -> "tune ${if (cmd.deltaHz > 0) "up" else "down"} ${kotlin.math.abs(cmd.deltaHz) / 1000.0} kHz"
        is VoiceCommand.ChangeBand -> "band ${cmd.band.name}"
        is VoiceCommand.ChangeMode -> "mode ${cmd.mode}"
    }

    /** Tunes to [hz], rounded to 10 Hz, through the fast-tuning path. */
    private fun tuneExact(hz: Long, source: String) {
        val target = Display.roundToStep(hz, 10)
        log.add("tune", "$source: -> ${Display.frequency(target)}")
        pendingTarget = target
        tuneTargets.trySend(target)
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

    companion object {
        private const val MIN_TUNE_INTERVAL_MS = 100L

        /** The mode button that turns on PiRO's FreeDV mode. */
        const val FREEDV = "FreeDV"
    }
}
