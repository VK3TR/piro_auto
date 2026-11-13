package com.vk3tr.piroauto.net

import com.vk3tr.piroauto.protocol.Messages
import com.vk3tr.piroauto.protocol.ServerMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A request the server answered with an error; [message] is meant for the operator. */
class PiroRequestException(message: String) : Exception(message)

/**
 * One WebSocket to a PiRO server (docs/protocol-spec.md, "Transport" and
 * "Message envelope").
 *
 * OkHttp sends no Origin header, which is what PiRO's origin check expects
 * from a native client, and answers the server's pings by itself.
 * Listener callbacks arrive on OkHttp's thread.
 */
class PiroLink(
    private val client: OkHttpClient,
    private val listener: Listener,
) {
    interface Listener {
        fun onOpen()
        fun onEvent(event: ServerMessage.Event)
        fun onBinary(frame: ByteArray)
        fun onClosed(reason: String)
    }

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()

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

    /**
     * Sends a request and waits for its result's `data`. Throws
     * [PiroRequestException] on an error reply, and a timeout or
     * cancellation exception if no reply comes within [timeoutMs].
     */
    suspend fun call(type: String, params: Map<String, JsonElement> = emptyMap(), timeoutMs: Long = 5_000): JsonElement {
        val id = nextId.getAndIncrement().toString()
        val reply = CompletableDeferred<JsonElement>()
        pending[id] = reply
        try {
            val sent = socket?.send(Messages.request(id, type, params)) ?: false
            if (!sent) throw PiroRequestException("Not connected")
            return withTimeout(timeoutMs) { reply.await() }
        } finally {
            pending.remove(id)
        }
    }

    /** Sends a tagged binary frame. */
    fun sendBinary(frame: ByteArray): Boolean = socket?.send(frame.toByteString()) ?: false

    fun close() {
        socket?.close(NORMAL_CLOSURE, null)
        socket = null
        failPending("Disconnected")
    }

    private fun failPending(reason: String) {
        pending.values.forEach { it.completeExceptionally(PiroRequestException(reason)) }
        pending.clear()
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = listener.onOpen()

        override fun onMessage(webSocket: WebSocket, text: String) {
            when (val msg = Messages.parse(text)) {
                is ServerMessage.Result -> pending[msg.id]?.complete(msg.data)
                is ServerMessage.Error -> msg.id?.let { pending[it] }?.completeExceptionally(PiroRequestException(msg.message))
                is ServerMessage.Event -> listener.onEvent(msg)
                null -> Unit
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = listener.onBinary(bytes.toByteArray())

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            failPending("Connection closed")
            if (socket === webSocket) listener.onClosed(reason.ifEmpty { "closed ($code)" })
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failPending("Connection failed")
            if (socket === webSocket) listener.onClosed(t.message ?: t.javaClass.simpleName)
        }
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
    }
}
