package com.vk3tr.piroauto.protocol

import kotlin.math.roundToLong

/** A spoken command for the radio. Voice never keys the transmitter. */
sealed interface VoiceCommand {
    /** "QSY to 7145": tune to a frequency. */
    data class TuneTo(val hz: Long) : VoiceCommand

    /** "QSY up 5": tune by an offset (kHz unless another unit is said). */
    data class TuneBy(val deltaHz: Long) : VoiceCommand

    /** "Change to 40 meters": go to a band, as its band button does. */
    data class ChangeBand(val band: Band) : VoiceCommand

    /** "Change to LSB": LSB, USB, AM, FM or FreeDV, as the mode buttons do. */
    data class ChangeMode(val mode: String) : VoiceCommand
}

/**
 * Turns what Google Assistant passes on ("play QSY to 7145 on PiRO Auto")
 * into a [VoiceCommand].
 *
 * Speech recognition writes the same words many ways, so the text is first
 * normalised: "Q S Y" and "Q.S.Y." become "qsy"; number words become digits
 * ("seven one four five" and "seven thousand one hundred forty five" are both
 * 7145); "7,145" and "7 145" are 7145; "metres" is "m"; the "play" and
 * "on PiRO Auto" wrapper is dropped.
 *
 * Frequencies without a unit: 1000 or more is kHz (7145 is 7.145 MHz),
 * less is MHz (14.2 is 14.2 MHz, 145.5 is 145.5 MHz). Offsets without a
 * unit are kHz ("QSY up 5" is 5 kHz).
 */
object VoiceCommands {
    fun parse(query: String): VoiceCommand? {
        val t = normalise(query)
        MODE.matchEntire(t)?.let { m -> return modeOf(m.groupValues[1])?.let(VoiceCommand::ChangeMode) }
        BAND.matchEntire(t)?.let { m ->
            val band = Bands.ALL.firstOrNull { it.name == "${m.groupValues[1]} m" } ?: return null
            return VoiceCommand.ChangeBand(band)
        }
        OFFSET.matchEntire(t)?.let { m ->
            val sign = if (m.groupValues[1] == "down") -1 else 1
            val hz = toHz(m.groupValues[2].toDouble(), m.groupValues[3].ifEmpty { "khz" }) ?: return null
            return if (hz in 1..MAX_OFFSET_HZ) VoiceCommand.TuneBy(sign * hz) else null
        }
        ABSOLUTE.matchEntire(t)?.let { m ->
            val value = m.groupValues[1].toDouble()
            val unit = m.groupValues[2].ifEmpty { if (value >= 1_000) "khz" else "mhz" }
            val hz = toHz(value, unit) ?: return null
            return if (hz in MIN_HZ..MAX_HZ) VoiceCommand.TuneTo(hz) else null
        }
        return null
    }

    /** The text after normalising, for the log and the tests. */
    fun normalise(query: String): String {
        var t = " " + query.lowercase().replace(Regex("[\"!?]"), " ").replace('-', ' ') + " "
        t = t.replace(Regex("(\\d),(\\d{3})"), "$1$2")
        t = t.replace(Regex("(?<=\\s)q\\.?\\s*s\\.?\\s*y\\.?(?=\\s)"), "qsy")
        t = t.replace(Regex("\\s(qs why|cue s y|queue s y|q s why)\\s"), " qsy ")
        t = t.replace(Regex("\\s(metres|meters|metre|meter)\\s"), " m ")
        t = t.replace(Regex("\\s(kilohertz|kilo hertz|kc|k)\\s"), " khz ")
        t = t.replace(Regex("\\s(megahertz|mega hertz|meg)\\s"), " mhz ")
        t = t.replace(Regex("\\s(hertz)\\s"), " hz ")
        t = t.replace(Regex("\\s(l s b|lower side band|lower sideband)\\s"), " lsb ")
        t = t.replace(Regex("\\s(u s b|upper side band|upper sideband)\\s"), " usb ")
        t = t.replace(Regex("\\s(a m)\\s"), " am ")
        t = t.replace(Regex("\\s(f m)\\s"), " fm ")
        t = t.replace(Regex("\\s(free d v|free dv)\\s"), " freedv ")
        t = wordsToDigits(t.trim().split(Regex("\\s+")))
        // "7 145" -> 7145 (thousands spoken or grouped apart)
        t = t.replace(Regex("\\b(\\d{1,3}) (\\d{3})\\b"), "$1$2")
        t = t.replace(Regex("^(ok |okay |hey )?(google )?"), "")
        t = t.replace(Regex("^play "), "")
        t = t.replace(Regex(" (on|in|with|using) (the )?(piro|pyro|pi ro|pie ro|pirro|peer o|pero)( auto| radio)?$"), "")
        t = t.replace(Regex("\\s+"), " ").trim()
        return t
    }

    private val MODE = Regex("^(?:(?:change|switch|go|set|qsy) (?:mode )?(?:to )?)?(?:mode )?(lsb|usb|am|fm|freedv)(?: mode)?$")
    private val BAND = Regex("^(?:(?:change|switch|go|qsy|move|band) (?:band )?(?:to )?)?(?:the )?(\\d+) ?m(?: band)?$")
    private val OFFSET = Regex("^(?:qsy|tune|go|move)? ?(up|down) (?:by )?(\\d+(?:\\.\\d+)?) ?(khz|mhz|hz)?$")
    private val ABSOLUTE = Regex("^(?:(?:qsy|tune|go|change|frequency|freq|set frequency) )?(?:to )?(\\d+(?:\\.\\d+)?) ?(khz|mhz|hz)?$")

    private fun modeOf(word: String): String? = when (word) {
        "lsb" -> "LSB"
        "usb" -> "USB"
        "am" -> "AM"
        "fm" -> "FM"
        "freedv" -> "FreeDV"
        else -> null
    }

    private fun toHz(value: Double, unit: String): Long? = when (unit) {
        "hz" -> value.roundToLong()
        "khz" -> (value * 1_000).roundToLong()
        "mhz" -> (value * 1_000_000).roundToLong()
        else -> null
    }

    private const val MIN_HZ = 30_000L
    private const val MAX_HZ = 1_500_000_000L
    private const val MAX_OFFSET_HZ = 10_000_000L

    private val SMALL = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    ).withIndex().associate { it.value to it.index }
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
    )

    private fun isNumberWord(w: String) = w in SMALL || w in TENS || w == "hundred" || w == "thousand"

    /** Replaces runs of number words (and "point") with digits. */
    private fun wordsToDigits(words: List<String>): String {
        val out = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            if (!isNumberWord(words[i])) {
                out += words[i]
                i++
                continue
            }
            val integer = ArrayList<String>()
            while (i < words.size && (isNumberWord(words[i]) || (words[i] == "and" && i + 1 < words.size && isNumberWord(words[i + 1])))) {
                if (words[i] != "and") integer += words[i]
                i++
            }
            var text = integerValue(integer)
            if (i + 1 < words.size && (words[i] == "point" || words[i] == "dot") && words[i + 1] in SMALL) {
                i++
                val fraction = StringBuilder()
                while (i < words.size && (SMALL[words[i]] ?: 10) < 10) {
                    fraction.append(SMALL[words[i]])
                    i++
                }
                text += ".$fraction"
            }
            out += text
        }
        return out.joinToString(" ")
    }

    /** "seven one four five" -> 7145 (digit by digit); "seven thousand one hundred forty five" -> 7145. */
    private fun integerValue(words: List<String>): String {
        val digitByDigit = words.size > 1 && words.all { (SMALL[it] ?: 10) < 10 }
        if (digitByDigit) return words.joinToString("") { SMALL[it].toString() }
        var total = 0L
        var current = 0L
        for (w in words) {
            when {
                w in SMALL -> current += SMALL.getValue(w)
                w in TENS -> current += TENS.getValue(w)
                w == "hundred" -> current = (if (current == 0L) 1 else current) * 100
                w == "thousand" -> {
                    total += (if (current == 0L) 1 else current) * 1_000
                    current = 0
                }
            }
        }
        return (total + current).toString()
    }
}
