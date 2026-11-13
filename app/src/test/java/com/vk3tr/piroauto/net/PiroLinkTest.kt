package com.vk3tr.piroauto.net

import com.vk3tr.piroauto.protocol.ServerMessage
import com.vk3tr.piroauto.protocol.valueAsLong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * PiroLink against a fake PiRO server that answers as docs/protocol-spec.md
 * describes: a `connected` snapshot first, results matched by id, errors
 * with operator text, binary frames passed through.
 */
class PiroLinkTest {
    private val server = MockWebServer()
    private val events = LinkedBlockingQueue<ServerMessage.Event>()
    private val binaries = LinkedBlockingQueue<ByteArray>()
    private val opened = CountDownLatch(1)
    private lateinit var link: PiroLink

    @Before
    fun setUp() {
        server.enqueue(MockResponse().withWebSocketUpgrade(FakePiro()))
        server.start()
        link = PiroLink(OkHttpClient(), object : PiroLink.Listener {
            override fun onOpen() = opened.countDown()
            override fun onEvent(event: ServerMessage.Event) { events.add(event) }
            override fun onBinary(frame: ByteArray) { binaries.add(frame) }
            override fun onClosed(reason: String) = Unit
        })
        link.connect(server.url("/").toString().replace("http", "ws"))
        assertTrue("connects", opened.await(5, TimeUnit.SECONDS))
    }

    @After
    fun tearDown() {
        link.close()
        server.shutdown()
    }

    @Test
    fun `sends no Origin header`() {
        val upgrade = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertNull(upgrade.getHeader("Origin"))
    }

    @Test
    fun `snapshot arrives as the first event`() {
        val first = events.poll(5, TimeUnit.SECONDS)!!
        assertEquals("connected", first.type)
    }

    @Test
    fun `results are matched to their requests`() = runBlocking {
        val result = link.call("setFrequency", mapOf("value" to JsonPrimitive(7_150_000)))
        assertEquals(7_150_000L, result.valueAsLong())
    }

    @Test
    fun `error replies throw with the server's text`() = runBlocking {
        try {
            link.call("setPtt", mapOf("value" to JsonPrimitive(true)))
            fail("expected an error")
        } catch (e: PiroRequestException) {
            assertEquals("Not in this fake", e.message)
        }
    }

    @Test
    fun `binary frames are passed through`() {
        val frame = binaries.poll(5, TimeUnit.SECONDS)!!
        assertArrayEquals(byteArrayOf(0x07, 1, 2, 3), frame)
    }

    /** Server side of the fake. */
    private class FakePiro : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type":"connected","data":{"frequency":7100000,"mode":{"mode":"LSB","filter":1}}}""")
            webSocket.send(byteArrayOf(0x07, 1, 2, 3).toByteString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val req = Json.parseToJsonElement(text).jsonObject
            val id = req["id"]!!.jsonPrimitive.content
            when (req["type"]!!.jsonPrimitive.content) {
                "setFrequency" -> {
                    val value = req["value"]!!.jsonPrimitive.content
                    webSocket.send("""{"id":"$id","type":"result","ok":true,"data":{"value":$value}}""")
                }
                else -> webSocket.send("""{"id":"$id","type":"error","ok":false,"error":"Not in this fake"}""")
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }
    }
}
