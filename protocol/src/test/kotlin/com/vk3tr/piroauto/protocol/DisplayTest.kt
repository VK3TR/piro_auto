package com.vk3tr.piroauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayTest {
    @Test
    fun frequency() {
        assertEquals("7.150.000", Display.frequency(7_150_000))
        assertEquals("14.195.250", Display.frequency(14_195_250))
        assertEquals("144.200.000", Display.frequency(144_200_000))
        assertEquals("0.475.000", Display.frequency(475_000))
    }

    @Test
    fun title() {
        assertEquals("Waiting for the radio", Display.title(RadioState()))
        assertEquals("7.074.000 USB-D", Display.title(RadioState(frequencyHz = 7_074_000, mode = "USB", dataMode = true)))
        assertEquals("7.030.000 CW-R", Display.title(RadioState(frequencyHz = 7_030_000, mode = "CW_R")))
    }

    @Test
    fun smeter() {
        assertEquals("S0", Display.smeter(0))
        assertEquals("S9", Display.smeter(120))
        assertEquals("S5", Display.smeter(67))
        assertEquals("S9+20", Display.smeter(160))
        assertEquals("S9+60", Display.smeter(255))
    }

    @Test
    fun steps() {
        assertEquals(100L, Display.wheelStepHz(RadioState(mode = "CW")))
        assertEquals(100L, Display.wheelStepHz(RadioState(mode = "USB", dataMode = true)))
        assertEquals(5_000L, Display.wheelStepHz(RadioState(mode = "FM")))
        assertEquals(1_000L, Display.wheelStepHz(RadioState(mode = "LSB")))
        assertEquals(7_151_000L, Display.roundToStep(7_150_600, 1_000))
    }

    @Test
    fun `knob steps by mode and rate`() {
        val usb = RadioState(mode = "USB")
        assertEquals(100L, Display.knobStepHz(usb, Display.TuneRate.NORMAL))
        assertEquals(10L, Display.knobStepHz(usb, Display.TuneRate.FINE))
        assertEquals(1_000L, Display.knobStepHz(usb, Display.TuneRate.FAST))
        assertEquals(1L, Display.knobStepHz(RadioState(mode = "CW"), Display.TuneRate.FINE))
        assertEquals(5_000L, Display.knobStepHz(RadioState(mode = "FM"), Display.TuneRate.NORMAL))
        assertEquals(Display.TuneRate.FINE, Display.TuneRate.FAST.next())
    }
}
