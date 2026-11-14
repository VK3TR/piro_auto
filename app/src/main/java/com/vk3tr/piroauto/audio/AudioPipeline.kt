package com.vk3tr.piroauto.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.vk3tr.piroauto.log.ControlLog
import com.vk3tr.piroauto.protocol.BinaryTag
import com.vk3tr.piroauto.protocol.ImaAdpcm
import com.vk3tr.piroauto.protocol.binaryTag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/** Receive-audio figures for the phone screen and the latency test (spike S3). */
data class AudioStats(
    val codec: String = "none",
    val queuedMs: Int = 0,
    val sampleRate: Int = 0,
    val packets: Long = 0,
    val dropped: Long = 0,
    val gaps: Long = 0,
)

/**
 * Receive audio: PiRO's Opus (0x07) or ADPCM (0x08) frames in, speaker out.
 *
 * Frames wait in a jitter buffer: playback starts once about [PREBUFFER]
 * frames (200 ms) are queued, and the oldest frames are dropped beyond
 * [MAX_QUEUED] (500 ms), so delay can't keep growing on a bursty mobile
 * link. AudioTrack's blocking write paces the audio thread at real time.
 *
 * Audio focus is requested while playing; focus changes are logged, since
 * the car taking focus is one of the things spike S2 records.
 */
class AudioPipeline(
    context: Context,
    private val log: ControlLog,
    private val onFocusChange: (FocusEvent) -> Unit,
) {
    enum class FocusEvent { GAINED, LOST, LOST_TRANSIENT, DUCK }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener(::focusChanged)
        .build()

    private val queue = LinkedBlockingDeque<ByteArray>()
    private val _stats = MutableStateFlow(AudioStats())
    val stats: StateFlow<AudioStats> = _stats.asStateFlow()

    @Volatile private var running = false
    @Volatile private var userMuted = false
    @Volatile private var focusMuted = false
    @Volatile private var pttMuted = false
    @Volatile private var ducked = false
    private var thread: Thread? = null

    // Audio-thread state
    private var track: AudioTrack? = null
    private var opus: OpusDecoder? = null
    private var packets = 0L
    @Volatile private var dropped = 0L
    private var gaps = 0L
    private var codec = "none"

    @Synchronized
    fun start() {
        if (running) return
        running = true
        // Counters are per connection, so the phone shows the current link's quality.
        packets = 0
        dropped = 0
        gaps = 0
        codec = "none"
        val granted = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        log.add("audio", "Started; audio focus ${if (granted) "granted" else "not granted"}")
        focusMuted = !granted
        thread = Thread(::run, "piro-audio").apply { start() }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        thread?.interrupt()
        thread = null
        queue.clear()
        audioManager.abandonAudioFocusRequest(focusRequest)
        log.add("audio", "Stopped after $packets packets, $dropped dropped, $gaps gaps")
    }

    /** Mute while this app transmits. */
    fun setPttMuted(muted: Boolean) {
        pttMuted = muted
    }

    /** Mute from the player (pause in the car). Frames keep arriving and are discarded. */
    fun setUserMuted(muted: Boolean) {
        userMuted = muted
    }

    /** Called from the network thread with each binary frame; non-audio frames are ignored. */
    fun offer(frame: ByteArray) {
        if (!running) return
        val tag = binaryTag(frame)
        if (tag != BinaryTag.AUDIO_OPUS && tag != BinaryTag.AUDIO_ADPCM) return
        queue.offerLast(frame)
        while (queue.size > MAX_QUEUED) {
            queue.pollFirst()
            dropped++
        }
    }

    private fun run() {
        var buffering = true
        var lastStats = 0L
        try {
            while (running) {
                if (buffering) {
                    if (queue.size < PREBUFFER) {
                        Thread.sleep(5)
                        continue
                    }
                    buffering = false
                }
                val frame = queue.pollFirst(100, TimeUnit.MILLISECONDS)
                if (frame == null) {
                    gaps++
                    buffering = true
                    continue
                }
                packets++
                play(frame)
                val now = System.currentTimeMillis()
                if (now - lastStats > 500) {
                    lastStats = now
                    _stats.value = AudioStats(codec, queue.size * FRAME_MS, track?.sampleRate ?: 0, packets, dropped, gaps)
                }
            }
        } catch (_: InterruptedException) {
            // stopping
        } catch (e: Exception) {
            log.add("audio", "Audio thread failed: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            opus?.release()
            opus = null
            track?.run { runCatching { stop() }; release() }
            track = null
            _stats.value = AudioStats()
        }
    }

    private fun play(frame: ByteArray) {
        val payload = frame.copyOfRange(1, frame.size)
        if (binaryTag(frame) == BinaryTag.AUDIO_OPUS) {
            codec = "opus"
            val decoder = opus ?: OpusDecoder().also { opus = it }
            decoder.decode(payload) { pcm, rate -> write(rate) { it.write(pcm, 0, pcm.size) } }
        } else {
            codec = "adpcm"
            val pcm = ImaAdpcm.decodeBlock(payload, minOf(ImaAdpcm.BLOCK_SAMPLES, 1 + 2 * (payload.size - 4)))
            write(ImaAdpcm.SAMPLE_RATE) { it.write(pcm, 0, pcm.size) }
        }
    }

    private inline fun write(sampleRate: Int, block: (AudioTrack) -> Unit) {
        val t = trackFor(sampleRate)
        t.setVolume(if (userMuted || focusMuted || pttMuted) 0f else if (ducked) DUCK_VOLUME else 1f)
        block(t)
    }

    private fun trackFor(sampleRate: Int): AudioTrack {
        track?.let { if (it.sampleRate == sampleRate) return it }
        track?.run { runCatching { stop() }; release() }
        val minBytes = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBytes, sampleRate / 10 * 2)) // about 100 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        track = t
        log.add("audio", "Playing $codec at $sampleRate Hz")
        return t
    }

    private fun focusChanged(change: Int) {
        val event = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> FocusEvent.GAINED
            AudioManager.AUDIOFOCUS_LOSS -> FocusEvent.LOST
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> FocusEvent.LOST_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> FocusEvent.DUCK
            else -> return
        }
        focusMuted = event == FocusEvent.LOST || event == FocusEvent.LOST_TRANSIENT
        ducked = event == FocusEvent.DUCK
        log.add("focus", "Audio focus: $event")
        onFocusChange(event)
    }

    private companion object {
        const val FRAME_MS = 20
        const val PREBUFFER = 10 // 200 ms
        const val MAX_QUEUED = 25 // 500 ms
        const val DUCK_VOLUME = 0.3f
    }
}
