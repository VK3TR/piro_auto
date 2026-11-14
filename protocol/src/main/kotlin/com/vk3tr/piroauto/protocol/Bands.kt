package com.vk3tr.piroauto.protocol

/**
 * The amateur bands the band buttons offer: 160 m to 6 m, which every
 * supported Icom covers. Edges are Australian (Region 3) allocations; a
 * band's default is a voice frequency used the first time it is chosen,
 * after which the app remembers the last frequency and mode used there.
 */
data class Band(
    val name: String,
    val lowHz: Long,
    val highHz: Long,
    val defaultHz: Long,
    val defaultMode: String,
) {
    operator fun contains(hz: Long): Boolean = hz in lowHz..highHz
}

object Bands {
    val ALL: List<Band> = listOf(
        Band("160 m", 1_800_000, 1_875_000, 1_843_000, "LSB"),
        Band("80 m", 3_500_000, 3_800_000, 3_650_000, "LSB"),
        Band("60 m", 5_351_500, 5_366_500, 5_360_000, "USB"),
        Band("40 m", 7_000_000, 7_300_000, 7_150_000, "LSB"),
        Band("30 m", 10_100_000, 10_150_000, 10_136_000, "USB"),
        Band("20 m", 14_000_000, 14_350_000, 14_200_000, "USB"),
        Band("17 m", 18_068_000, 18_168_000, 18_130_000, "USB"),
        Band("15 m", 21_000_000, 21_450_000, 21_300_000, "USB"),
        Band("12 m", 24_890_000, 24_990_000, 24_950_000, "USB"),
        Band("10 m", 28_000_000, 29_700_000, 28_500_000, "USB"),
        Band("6 m", 50_000_000, 54_000_000, 50_150_000, "USB"),
    )

    /** The band [hz] is in, or null. */
    fun of(hz: Long?): Band? = hz?.let { f -> ALL.firstOrNull { f in it } }
}

/** Microphone gain applied by the app before sending (PiRO has no request for the radio's mic gain). */
object MicGain {
    const val MIN_DB = -12
    const val MAX_DB = 12

    /**
     * Applies [db] of gain in place and returns how many samples hit full
     * scale (clipped), for the log.
     */
    fun apply(samples: ShortArray, db: Int): Int {
        if (db == 0) return samples.count { it == Short.MAX_VALUE || it == Short.MIN_VALUE }
        val factor = Math.pow(10.0, db.coerceIn(MIN_DB, MAX_DB) / 20.0)
        var clipped = 0
        for (i in samples.indices) {
            val v = Math.round(samples[i] * factor)
            val c = v.coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())
            if (c != v || c == Short.MAX_VALUE.toLong() || c == Short.MIN_VALUE.toLong()) clipped++
            samples[i] = c.toShort()
        }
        return clipped
    }
}
