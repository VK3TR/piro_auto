package com.vk3tr.piroauto.protocol

import com.vk3tr.piroauto.protocol.PttRules.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PttRulesTest {
    private val own = "com.vk3tr.piroauto"
    private fun decide(pause: Boolean, from: String?, enabled: Boolean = true, keyed: Boolean = false, since: Long = 10_000) =
        PttRules.onPlayPause(pause, from, own, enabled, keyed, since).action

    @Test
    fun `a pause from Android Auto or this app keys`() {
        assertEquals(Action.KEY, decide(pause = true, from = PttRules.ANDROID_AUTO))
        assertEquals(Action.KEY, decide(pause = true, from = own))
    }

    @Test
    fun `play never keys`() {
        assertEquals(Action.IGNORE, decide(pause = false, from = PttRules.ANDROID_AUTO))
    }

    @Test
    fun `pauses from other apps can't key`() {
        assertEquals(Action.IGNORE, decide(pause = true, from = "com.google.android.googlequicksearchbox"))
        assertEquals(Action.IGNORE, decide(pause = true, from = "com.android.systemui"))
        assertEquals(Action.IGNORE, decide(pause = true, from = null))
    }

    @Test
    fun `anything from anyone unkeys while transmitting`() {
        assertEquals(Action.UNKEY, decide(pause = false, from = "com.android.systemui", keyed = true))
        assertEquals(Action.UNKEY, decide(pause = true, from = null, keyed = true))
        assertEquals(Action.UNKEY, decide(pause = true, from = PttRules.ANDROID_AUTO, keyed = true, since = 5_000))
    }

    @Test
    fun `a bounce of the keying press doesn't unkey, but a system pause still does`() {
        assertEquals(Action.IGNORE, decide(pause = true, from = PttRules.ANDROID_AUTO, keyed = true, since = 50))
        assertEquals(Action.UNKEY, decide(pause = true, from = "com.android.systemui", keyed = true, since = 50))
    }

    @Test
    fun `key bounce is ignored`() {
        assertEquals(Action.IGNORE, decide(pause = true, from = PttRules.ANDROID_AUTO, since = 100))
    }

    @Test
    fun `with PTT off, play and pause mute`() {
        assertEquals(Action.MUTE, decide(pause = true, from = PttRules.ANDROID_AUTO, enabled = false))
        assertEquals(Action.UNMUTE, decide(pause = false, from = PttRules.ANDROID_AUTO, enabled = false))
    }

    private val ready = RadioState(audioCodecs = listOf("pcm", "opus", "adpcm"))
    private fun refusal(state: RadioState = ready, connected: Boolean = true, enabled: Boolean = true, call: String = "VK3TR", ack: Boolean = true, mic: Boolean = true) =
        PttRules.refusal(state, connected, enabled, call, ack, mic)

    @Test
    fun `PTT is allowed only when everything is in place`() {
        assertNull(refusal())
        assertTrue(refusal(enabled = false)!!.contains("turned off"))
        assertTrue(refusal(call = " ")!!.contains("callsign"))
        assertTrue(refusal(ack = false)!!.contains("acknowledgement"))
        assertTrue(refusal(connected = false)!!.contains("not connected"))
        assertTrue(refusal(mic = false)!!.contains("permission"))
        assertTrue(refusal(ready.copy(transmitting = true))!!.contains("already transmitting"))
        assertTrue(refusal(ready.copy(lanControlClient = "wfview"))!!.contains("wfview"))
        assertTrue(refusal(ready.copy(activeAppModes = setOf("ft8Active")))!!.contains("digital mode"))
        assertNull(refusal(ready.copy(activeAppModes = setOf("freeDvActive")))) // FreeDV is a voice mode
        assertTrue(refusal(ready.copy(audioCodecs = listOf("pcm")))!!.contains("microphone audio"))
    }

    @Test
    fun `over limit counts down`() {
        assertEquals(30, PttRules.secondsLeft(0))
        assertEquals(10, PttRules.secondsLeft(20))
        assertEquals(0, PttRules.secondsLeft(45))
    }
}
