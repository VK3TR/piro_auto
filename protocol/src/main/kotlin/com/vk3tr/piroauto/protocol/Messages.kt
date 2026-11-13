package com.vk3tr.piroauto.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A JSON message from the server. See docs/protocol-spec.md, "Message envelope".
 */
sealed interface ServerMessage {
    /** Successful reply to the request with this [id]. */
    data class Result(val id: String, val data: JsonElement) : ServerMessage

    /** Failed reply. [id] is null when the server couldn't read the request at all. */
    data class Error(val id: String?, val message: String) : ServerMessage

    /** Unsolicited broadcast, such as `connected` or `frequency`. */
    data class Event(val type: String, val data: JsonElement) : ServerMessage
}

object Messages {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses one text frame from the server. Returns null for anything that
     * isn't a JSON object with a `type`; a client ignores those.
     */
    fun parse(text: String): ServerMessage? {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val type = obj.string("type") ?: return null
        val id = obj["id"]?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
        return when (type) {
            "result" -> if (id == null) null else ServerMessage.Result(id, obj["data"] ?: JsonNull)
            "error" -> ServerMessage.Error(id, obj.string("error") ?: "Unknown error")
            else -> ServerMessage.Event(type, obj["data"] ?: JsonNull)
        }
    }

    /**
     * Builds a request. Parameters sit beside `id` and `type`, not nested,
     * e.g. `request("7", "setFrequency", mapOf("value" to JsonPrimitive(7150000)))`.
     */
    fun request(id: String, type: String, params: Map<String, JsonElement> = emptyMap()): String {
        require(id.isNotEmpty() && type.isNotEmpty())
        require("id" !in params && "type" !in params) { "id and type are reserved" }
        return buildJsonObject {
            put("id", JsonPrimitive(id))
            put("type", JsonPrimitive(type))
            params.forEach { (k, v) -> put(k, v) }
        }.toString()
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
