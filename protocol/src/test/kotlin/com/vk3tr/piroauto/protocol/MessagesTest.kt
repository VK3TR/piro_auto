package com.vk3tr.piroauto.protocol

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesTest {
    @Test
    fun `request puts parameters beside id and type`() {
        val text = Messages.request("7", "setFrequency", mapOf("value" to JsonPrimitive(7_150_000)))
        assertEquals("""{"id":"7","type":"setFrequency","value":7150000}""", text)
    }

    @Test
    fun `result is matched by id`() {
        val msg = Messages.parse("""{"id":"7","type":"result","ok":true,"data":{"value":7150000}}""")
        msg as ServerMessage.Result
        assertEquals("7", msg.id)
        assertEquals(7_150_000, msg.data.jsonObject["value"]!!.jsonPrimitive.int)
    }

    @Test
    fun `error may have a null id`() {
        val msg = Messages.parse("""{"id":null,"type":"error","ok":false,"error":"Malformed JSON"}""")
        assertEquals(ServerMessage.Error(null, "Malformed JSON"), msg)
    }

    @Test
    fun `events carry their type and data`() {
        val msg = Messages.parse("""{"type":"frequency","data":{"value":14195000}}""")
        msg as ServerMessage.Event
        assertEquals("frequency", msg.type)
    }

    @Test
    fun `unknown fields are ignored and junk is rejected`() {
        assertTrue(Messages.parse("""{"type":"ptt","data":{"value":true},"extra":1}""") is ServerMessage.Event)
        assertNull(Messages.parse("not json"))
        assertNull(Messages.parse("""{"data":{}}"""))
        assertNull(Messages.parse("[1,2]"))
    }
}
