package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RadioStateTest {
    private fun event(json: String) = Messages.parse(json) as ServerMessage.Event
    private fun RadioState.on(json: String) = RadioStateReducer.apply(this, event(json))

    private val snapshot = """
        {"type":"connected","data":{
          "frequency":7150000,"mode":{"mode":"LSB","filter":2},"dataMode":false,
          "ptt":false,"transmitting":false,"lanControl":{"active":false,"client":null},
          "smeter":57,"audio":{"enabled":true,"sampleRate":48000,"channels":1,"codecs":["pcm","opus","adpcm"],"opusBitrate":24000},
          "scope":null,"appVersion":"145","clients":2,
          "ft8Active":false,"jttyActive":true,"screenTitle":"PiRO","somethingNew":{"x":1}}}
    """.trimIndent()

    @Test
    fun `snapshot fills the state`() {
        val s = RadioState().on(snapshot)
        assertEquals(7_150_000L, s.frequencyHz)
        assertEquals("LSB", s.mode)
        assertEquals(2, s.filter)
        assertEquals(57, s.smeterRaw)
        assertEquals(listOf("pcm", "opus", "adpcm"), s.audioCodecs)
        assertEquals(false, s.scopeEnabled)
        assertEquals("145", s.appVersion)
        assertEquals(2, s.clients)
        assertEquals(setOf("jttyActive"), s.activeAppModes)
        assertNull(s.lanControlClient)
    }

    @Test
    fun `events update the state`() {
        val s = RadioState().on(snapshot)
            .on("""{"type":"frequency","data":{"value":14195000}}""")
            .on("""{"type":"mode","data":{"value":{"mode":"USB","filter":1}}}""")
            .on("""{"type":"transmitting","data":{"active":true}}""")
            .on("""{"type":"lan-control","data":{"active":true,"client":"wfview"}}""")
            .on("""{"type":"app-modes","data":{"ft8Active":false,"jttyActive":false}}""")
        assertEquals(14_195_000L, s.frequencyHz)
        assertEquals("USB", s.mode)
        assertEquals(true, s.transmitting)
        assertEquals("wfview", s.lanControlClient)
        assertEquals(emptySet<String>(), s.activeAppModes)
    }

    @Test
    fun `decoded text accumulates and is capped`() {
        var s = RadioState()
        repeat(50) { s = s.on("""{"type":"cw-text","data":{"text":"CQ "}}""") }
        assertEquals(120, s.decodedText.length)
        s = s.on("""{"type":"stt-text","data":{"replace":true,"overs":[{"text":"old"},{"text":"VK3ABC here"}]}}""")
        assertEquals("VK3ABC here", s.decodedText)
    }

    @Test
    fun `unknown events and odd shapes change nothing`() {
        val s = RadioState().on(snapshot)
        assertEquals(s, s.on("""{"type":"ft8-decodes","data":{"decodes":[]}}"""))
        assertEquals(s, s.on("""{"type":"frequency","data":{"value":"not a number"}}"""))
    }

    @Test
    fun `HamNoise, squelch and FreeDV are tracked`() {
        var s = RadioState().on("""{"type":"connected","data":{"hamNoiseEnabled":true,"voiceSquelch":{"enabled":true,"active":false},"freeDvActive":true,"ft8Active":false}}""")
        assertEquals(true, s.hamNoise)
        assertEquals(true, s.squelchEnabled)
        assertEquals(false, s.squelchActive)
        assertEquals(true, s.freeDv)
        assertEquals(emptySet<String>(), s.otherAppModes)
        s = s.on("""{"type":"hamnoise-enabled","data":{"enabled":false}}""")
            .on("""{"type":"voice-squelch","data":{"enabled":true,"active":true}}""")
            .on("""{"type":"app-modes","data":{"freeDvActive":false,"sstvActive":true}}""")
        assertEquals(false, s.hamNoise)
        assertEquals(true, s.squelchActive)
        assertEquals(false, s.freeDv)
        assertEquals(setOf("sstvActive"), s.otherAppModes)
    }
}
