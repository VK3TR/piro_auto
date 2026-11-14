package com.vk3tr.piroauto.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * What a voice client knows about the station, built from the `connected`
 * snapshot and kept current from events (docs/protocol-spec.md, "Connect
 * snapshot" and "Events"). The server and radio are the source of truth.
 */
data class RadioState(
    val frequencyHz: Long? = null,
    val mode: String? = null,
    val filter: Int? = null,
    val dataMode: Boolean? = null,
    val ptt: Boolean = false,
    val transmitting: Boolean = false,
    /** Name of the program holding the radio through PiRO's Icom LAN server, or null. */
    val lanControlClient: String? = null,
    val smeterRaw: Int? = null,
    val audioCodecs: List<String> = emptyList(),
    val scopeEnabled: Boolean = false,
    val appVersion: String? = null,
    val clients: Int = 0,
    /** Digital-mode features running, by snapshot key (e.g. "ft8Active"). */
    val activeAppModes: Set<String> = emptySet(),
    /** The latest decoded text (CW, RTTY or speech-to-text), newest last. */
    val decodedText: String = "",
    /** PiRO's HamNoise receive denoiser. */
    val hamNoise: Boolean = false,
    /** PiRO's voice squelch: switched on, and working (a voice mode). */
    val squelchEnabled: Boolean = false,
    val squelchActive: Boolean = false,
    // Radio settings PiRO doesn't broadcast; filled by polling and by our own requests.
    val preamp: Int? = null,
    val noiseReduction: Boolean? = null,
    val notch: Boolean? = null,
    /** Antenna tuner: 0 off, 1 on (2 = tuning, only as a request). */
    val tuner: Int? = null,
    val txPowerW: Int? = null,
) {
    /** PiRO's FreeDV mode is running. */
    val freeDv: Boolean get() = "freeDvActive" in activeAppModes

    /** Digital modes other than FreeDV, which a voice client must not disturb without asking. */
    val otherAppModes: Set<String> get() = activeAppModes - "freeDvActive"
}

object RadioStateReducer {
    private const val DECODED_TEXT_MAX = 120

    /** Applies one server event. Unknown events leave the state unchanged. */
    fun apply(state: RadioState, event: ServerMessage.Event): RadioState {
        val data = event.data as? JsonObject
        return when (event.type) {
            "connected" -> data?.let(::fromSnapshot) ?: state
            "frequency" -> data.long("value")?.let { state.copy(frequencyHz = it) } ?: state
            "mode" -> (data?.get("value") as? JsonObject)?.let { state.withMode(it) } ?: state
            "data-mode" -> state.copy(dataMode = data.bool("on"))
            "ptt" -> data.bool("value")?.let { state.copy(ptt = it) } ?: state
            "transmitting" -> data.bool("active")?.let { state.copy(transmitting = it) } ?: state
            "lan-control" -> state.copy(lanControlClient = lanClient(data))
            "clients" -> data.int("count")?.let { state.copy(clients = it) } ?: state
            "app-modes" -> data?.let { state.copy(activeAppModes = activeModes(it)) } ?: state
            "cw-text", "rtty-text" -> data.str("text")?.let { state.appendText(it) } ?: state
            "stt-text" -> sttText(data)?.let { state.copy(decodedText = it.takeLast(DECODED_TEXT_MAX)) } ?: state
            "hamnoise-enabled" -> data.bool("enabled")?.let { state.copy(hamNoise = it) } ?: state
            "voice-squelch" -> state.copy(
                squelchEnabled = data.bool("enabled") ?: state.squelchEnabled,
                squelchActive = data.bool("active") ?: state.squelchActive,
            )
            else -> state
        }
    }

    private fun fromSnapshot(s: JsonObject): RadioState {
        val audio = s["audio"] as? JsonObject
        val base = RadioState(
            frequencyHz = s.long("frequency"),
            dataMode = s.bool("dataMode"),
            ptt = s.bool("ptt") ?: false,
            transmitting = s.bool("transmitting") ?: false,
            lanControlClient = lanClient(s["lanControl"] as? JsonObject),
            smeterRaw = s.int("smeter"),
            audioCodecs = (audio?.get("codecs") as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                ?: emptyList(),
            scopeEnabled = (s["scope"] as? JsonObject)?.bool("enabled") ?: false,
            appVersion = s.str("appVersion"),
            clients = s.int("clients") ?: 0,
            activeAppModes = activeModes(s),
            hamNoise = s.bool("hamNoiseEnabled") ?: false,
            squelchEnabled = (s["voiceSquelch"] as? JsonObject)?.bool("enabled") ?: false,
            squelchActive = (s["voiceSquelch"] as? JsonObject)?.bool("active") ?: false,
        )
        return (s["mode"] as? JsonObject)?.let { base.withMode(it) } ?: base
    }

    private fun RadioState.withMode(m: JsonObject): RadioState {
        val prim = m["mode"] as? JsonPrimitive
        return copy(mode = prim?.content, filter = m.int("filter"))
    }

    private fun RadioState.appendText(text: String): RadioState =
        copy(decodedText = (decodedText + text).takeLast(DECODED_TEXT_MAX))

    private fun lanClient(o: JsonObject?): String? =
        if (o?.bool("active") == true) o.str("client") ?: "another program" else null

    private fun activeModes(o: JsonObject): Set<String> =
        o.entries.filter { (k, v) -> k.endsWith("Active") && (v as? JsonPrimitive)?.booleanOrNull == true }
            .map { it.key }
            .toSet()

    private fun sttText(data: JsonObject?): String? {
        if (data == null) return null
        if (data.bool("replace") == true) {
            val overs = data["overs"] as? JsonArray ?: return null
            return (overs.lastOrNull() as? JsonObject)?.str("text")
        }
        return data.str("text")
    }

    private fun JsonObject?.prim(key: String): JsonPrimitive? = this?.get(key) as? JsonPrimitive
    private fun JsonObject?.long(key: String): Long? = prim(key)?.longOrNull
    private fun JsonObject?.int(key: String): Int? = prim(key)?.intOrNull
    private fun JsonObject?.bool(key: String): Boolean? = prim(key)?.booleanOrNull
    private fun JsonObject?.str(key: String): String? = prim(key)?.takeIf { it.isString }?.content
}

/** The `value` of a `{value: ...}` result, as a whole number, or null. */
fun JsonElement.valueAsLong(): Long? = ((this as? JsonObject)?.get("value") as? JsonPrimitive)?.longOrNull

/** A whole-number field of a result object, such as `watts`, or null. */
fun JsonElement.longField(key: String): Long? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.longOrNull

/** A boolean field of a result object, such as `on`, or null. */
fun JsonElement.boolField(key: String): Boolean? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.booleanOrNull
