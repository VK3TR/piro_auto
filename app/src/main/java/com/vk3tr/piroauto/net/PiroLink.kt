package com.vk3tr.piroauto.net

import com.vk3tr.piroauto.protocol.Messages
import com.vk3tr.piroauto.protocol.ServerMessage
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.atomic.AtomicLong

/**
 * The WebSocket to a PiRO server (docs/protocol-spec.md, "Transport").
 *
 * OkHttp sends no Origin header, which is what PiRO's origin check expects
 * from a native client. Phase 1 adds reconnect with backoff, request
 * timeouts, the token, and compatibility mode for servers without the
 * proposed extensions.
 */
class PiroLink(
    private val client: OkHttpClient,
    private val listener: Listener,
) {
    interface Listener {
        fun onOpen()
        fun onMessage(message: ServerMessage)
        fun onBinary(frame: ByteArray)
        fun onClosed(reason: String)
    }

    private val nextId = AtomicLong(1)

    @Volatile
    private var socket: WebSocket? = null

    /** Opens `ws://host:port/` or `wss://host:port/`. [token] is for the proposed access-token extension. */
    fun connect(url: String, token: String? = null) {
        val request = Request.Builder()
            .url(url)
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        socket = client.newWebSocket(request, SocketListener())
    }

    /** Sends a request and returns its id, to match the result against. */
    fun request(type: String, params: Map<String, JsonElement> = emptyMap()): String {
        val id = nextId.getAndIncrement().toString()
        socket?.send(Messages.request(id, type, params))
        return id
    }

    /** Sends a tagged binary frame, such as a 0x07 Opus mic packet. */
    fun sendBinary(frame: ByteArray): Boolean = socket?.send(frame.toByteString()) ?: false

    fun close() {
        socket?.close(NORMAL_CLOSURE, null)
        socket = null
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = listener.onOpen()

        override fun onMessage(webSocket: WebSocket, text: String) {
            Messages.parse(text)?.let(listener::onMessage)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = listener.onBinary(bytes.toByteArray())

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = listener.onClosed(reason)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            listener.onClosed(t.message ?: t.javaClass.simpleName)
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
    }
}
