package com.vk3tr.piroauto.protocol

import com.vk3tr.piroauto.protocol.VoiceCommand.ChangeBand
import com.vk3tr.piroauto.protocol.VoiceCommand.ChangeMode
import com.vk3tr.piroauto.protocol.VoiceCommand.TuneBy
import com.vk3tr.piroauto.protocol.VoiceCommand.TuneTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandsTest {
    private fun band(name: String) = ChangeBand(Bands.ALL.first { it.name == name })

    private fun check(expected: VoiceCommand?, vararg phrases: String) {
        for (p in phrases) assertEquals("\"$p\" -> \"${VoiceCommands.normalise(p)}\"", expected, VoiceCommands.parse(p))
    }

    @Test
    fun `QSY to a frequency`() = check(
        TuneTo(7_145_000),
        "QSY to 7145",
        "qsy to 7145",
        "Q S Y to 7145",
        "Q.S.Y. to 7,145",
        "QSY to seven one four five",
        "QSY to seven thousand one hundred forty five",
        "QSY to seven thousand one hundred and forty five",
        "QSY to 7 145",
        "QSY to 7145 kilohertz",
        "QSY to 7.145 megahertz",
        "QSY to seven point one four five",
        "QSY 7145",
        "tune to 7145",
        "7145",
        "play QSY to 7145 on PiRO Auto",
        "play QSY to 7145 on pyro auto",
        "Hey Google play qsy to 7145 on piro",
    )

    @Test
    fun `units and sizes`() {
        check(TuneTo(14_200_000), "QSY to 14200", "QSY to 14.2", "QSY to fourteen point two", "QSY to 14.2 MHz")
        check(TuneTo(145_500_000), "QSY to 145.5")
        check(TuneTo(7_145_500), "QSY to 7145.5")
        check(TuneTo(28_500_000), "QSY to 28500")
    }

    @Test
    fun `QSY up and down`() {
        check(TuneBy(5_000), "QSY up 5", "qsy up five", "QSY up 5 kilohertz", "QSY up 5 k", "up 5", "play QSY up 5 on PiRO Auto")
        check(TuneBy(-5_000), "QSY down 5", "QSY down five kHz")
        check(TuneBy(500), "QSY up 500 hertz", "QSY up 0.5")
        check(TuneBy(-1_000_000), "QSY down 1 MHz")
    }

    @Test
    fun `change band`() {
        check(band("40 m"), "Change to 40 meters", "change to forty metres", "40 metres", "40 m band", "go to the 40 meter band", "play change to 40 meters on PiRO Auto")
        check(band("160 m"), "change to 160 meters", "change to one hundred and sixty metres")
        check(band("6 m"), "change to six meters")
        check(null, "change to 60 meters") // not an amateur band in Australia
    }

    @Test
    fun `change mode`() {
        check(ChangeMode("LSB"), "Change to LSB", "change to L S B", "LSB", "change mode to lower sideband", "switch to LSB mode")
        check(ChangeMode("USB"), "Change to USB", "upper side band")
        check(ChangeMode("AM"), "change to AM", "change to A M")
        check(ChangeMode("FM"), "change to FM")
        check(ChangeMode("FreeDV"), "change to FreeDV", "change to free DV", "change to free D V")
    }

    @Test
    fun `nonsense is not a command`() {
        check(null, "play some music", "QSY", "change to", "QSY to banana", "QSY up", "")
    }
}
