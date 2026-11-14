package com.vk3tr.piroauto.ptt

import android.media.AudioManager
import android.media.ToneGenerator

/**
 * Short tones through the media stream, so they play in the car: the
 * driver hears PTT keying and unkeying without looking at a screen.
 */
class Tones {
    private val generator: ToneGenerator? = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, VOLUME) }.getOrNull()

    fun keyUp() = play(ToneGenerator.TONE_PROP_BEEP, 120)
    fun unkey() = play(ToneGenerator.TONE_PROP_ACK, 200)
    fun warning() = play(ToneGenerator.TONE_PROP_BEEP2, 300)
    fun refused() = play(ToneGenerator.TONE_PROP_NACK, 300)
    fun accepted() = play(ToneGenerator.TONE_PROP_PROMPT, 150)
    fun alarm() = play(ToneGenerator.TONE_SUP_ERROR, 1_500)

    private fun play(tone: Int, ms: Int) {
        runCatching { generator?.startTone(tone, ms) }
    }

    private companion object {
        const val VOLUME = 80
    }
}
