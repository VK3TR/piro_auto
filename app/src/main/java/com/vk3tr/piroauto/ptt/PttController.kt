package com.vk3tr.piroauto.ptt

import com.vk3tr.piroauto.log.ControlLog
import com.vk3tr.piroauto.net.PiroLink
import com.vk3tr.piroauto.protocol.PttRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

enum class PttPhase { OFF, KEYING, ON_AIR, UNKEYING }

data class PttState(val phase: PttPhase = PttPhase.OFF, val secondsLeft: Int = 0)

/**
 * Keys and unkeys the radio (docs/phase1-plan.md, "PTT design and safety").
 *
 * Order matters, because PiRO plays any microphone audio it receives:
 * 1. key-up tone, receive muted;
 * 2. `setPtt {value: true}`; microphone frames go out only after its result;
 * 3. the over counts down ([PttRules.OVER_LIMIT_NO_LEASE_S]; PiRO 146 has no
 *    PTT lease), with a warning tone near the end;
 * 4. unkey: microphone frames stop first, then `setPtt {value: false}`,
 *    unkey tone, receive back.
 *
 * It never re-keys by itself; after a lost connection it comes back in receive.
 */
class PttController(
    private val scope: CoroutineScope,
    private val log: ControlLog,
    private val mic: MicCapture,
    private val tones: Tones,
    private val link: () -> PiroLink?,
    private val muteReceive: (Boolean) -> Unit,
) {
    private val _state = MutableStateFlow(PttState())
    val state: StateFlow<PttState> = _state.asStateFlow()

    /** Read on the microphone thread to decide whether frames may go out. */
    @Volatile private var onAir = false
    private var timerJob: Job? = null
    private var lastToggleAt = 0L

    val keyed: Boolean get() = _state.value.phase != PttPhase.OFF
    val msSinceLastToggle: Long get() = System.currentTimeMillis() - lastToggleAt

    /** Keys the radio if [refusal] is null; otherwise logs it and plays the refusal tone. */
    fun key(source: String, refusal: String?, micSource: MicCapture.Source) {
        if (keyed) return
        if (refusal != null) {
            log.add("ptt", "$source: refused, $refusal")
            tones.refused()
            return
        }
        val l = link() ?: return
        lastToggleAt = System.currentTimeMillis()
        _state.value = PttState(PttPhase.KEYING, PttRules.OVER_LIMIT_NO_LEASE_S)
        log.add("ptt", "$source: keying")
        tones.keyUp()
        muteReceive(true)
        scope.launch {
            try {
                l.call("setPtt", mapOf("value" to JsonPrimitive(true)))
            } catch (e: Exception) {
                log.add("ptt", "setPtt on failed: ${e.message}")
                tones.refused()
                finish()
                return@launch
            }
            if (_state.value.phase != PttPhase.KEYING) {
                // Unkeyed while waiting for PiRO: release straight away.
                sendUnkey(l)
                return@launch
            }
            onAir = true
            val started = mic.start(micSource) { frame -> if (onAir) l.sendBinary(frame) }
            if (!started) {
                unkey("microphone didn't start")
                return@launch
            }
            _state.value = PttState(PttPhase.ON_AIR, PttRules.OVER_LIMIT_NO_LEASE_S)
            log.add("ptt", "On the air (limit ${PttRules.OVER_LIMIT_NO_LEASE_S} s)")
            timerJob = scope.launch { countdown() }
        }
    }

    /** Unkeys: microphone first, then PTT off. */
    fun unkey(reason: String) {
        val phase = _state.value.phase
        if (phase == PttPhase.OFF || phase == PttPhase.UNKEYING) return
        lastToggleAt = System.currentTimeMillis()
        onAir = false
        timerJob?.cancel()
        timerJob = null
        mic.stop()
        log.add("ptt", "Unkeying: $reason")
        if (phase == PttPhase.KEYING) {
            // The keying coroutine sees this and sends PTT off when PiRO answers.
            _state.value = PttState(PttPhase.UNKEYING)
            return
        }
        _state.value = PttState(PttPhase.UNKEYING)
        val l = link()
        if (l == null) {
            linkLost()
            return
        }
        scope.launch { sendUnkey(l) }
    }

    /** The connection went while keyed: PiRO releases PTT itself when it notices, after 15 to 30 s. */
    fun linkLost() {
        if (_state.value.phase == PttPhase.OFF) return
        onAir = false
        timerJob?.cancel()
        mic.stop()
        log.add("ptt", "CONNECTION LOST WHILE KEYED: PiRO releases PTT when it notices the connection has gone (15 to 30 s). Check the radio.")
        tones.alarm()
        finish()
    }

    private suspend fun sendUnkey(l: PiroLink) {
        try {
            l.call("setPtt", mapOf("value" to JsonPrimitive(false)))
            log.add("ptt", "Unkeyed")
            tones.unkey()
        } catch (e: Exception) {
            log.add("ptt", "PTT OFF FAILED: ${e.message}. The radio may still be transmitting; PiRO's watchdog releases it after 10 minutes at most.")
            tones.alarm()
        }
        finish()
    }

    private suspend fun countdown() {
        var elapsed = 0
        while (true) {
            delay(1_000)
            elapsed++
            val left = PttRules.secondsLeft(elapsed)
            _state.value = PttState(PttPhase.ON_AIR, left)
            if (left == PttRules.WARNING_BEFORE_S) tones.warning()
            if (left == 0) {
                unkey("over time limit (${PttRules.OVER_LIMIT_NO_LEASE_S} s)")
                return
            }
        }
    }

    private fun finish() {
        onAir = false
        _state.value = PttState()
        muteReceive(false)
    }

    /** For the phone screen and car title. */
    fun describe(): String? = when (_state.value.phase) {
        PttPhase.OFF -> null
        PttPhase.KEYING -> "Keying..."
        PttPhase.ON_AIR -> "TRANSMITTING ${_state.value.secondsLeft} s"
        PttPhase.UNKEYING -> "Unkeying..."
    }
}
