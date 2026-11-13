package com.vk3tr.piroauto.audio

import android.media.MediaCodec
import android.media.MediaFormat
import com.vk3tr.piroauto.protocol.OpusHead
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes PiRO's bare Opus packets (tag 0x07: mono, 20 ms, 16 kHz audio)
 * with Android's built-in MediaCodec decoder. MediaCodec wants an OpusHead
 * and the pre-skip and seek pre-roll as codec-specific data
 * (docs/protocol-spec.md, "Audio formats").
 *
 * Not thread-safe: used only from the audio thread.
 */
class OpusDecoder {
    private val codec: MediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var ptsUs = 0L

    /** Sample rate of the decoded PCM; MediaCodec's Opus decoder normally outputs 48 kHz. */
    var outputSampleRate: Int = 48_000
        private set

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(OpusHead.build(channels = 1, inputSampleRate = 16_000)))
            setByteBuffer("csd-1", nanosLe(0)) // pre-skip
            setByteBuffer("csd-2", nanosLe(80_000_000)) // seek pre-roll, 80 ms
        }
        codec.configure(format, null, null, 0)
        codec.start()
    }

    /** Decodes one packet; [onPcm] receives zero or more chunks of 16-bit little-endian PCM. */
    fun decode(packet: ByteArray, onPcm: (pcm: ByteArray, sampleRate: Int) -> Unit) {
        val inIndex = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (inIndex >= 0) {
            val buf = codec.getInputBuffer(inIndex)!!
            buf.clear()
            buf.put(packet)
            codec.queueInputBuffer(inIndex, 0, packet.size, ptsUs, 0)
            ptsUs += PACKET_US
        }
        drain(onPcm)
    }

    private fun drain(onPcm: (ByteArray, Int) -> Unit) {
        while (true) {
            val outIndex = codec.dequeueOutputBuffer(info, 0)
            when {
                outIndex >= 0 -> {
                    if (info.size > 0) {
                        val out = codec.getOutputBuffer(outIndex)!!
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        val pcm = ByteArray(info.size)
                        out.get(pcm)
                        onPcm(pcm, outputSampleRate)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                    outputSampleRate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                else -> return // INFO_TRY_AGAIN_LATER
            }
        }
    }

    fun release() {
        runCatching { codec.stop() }
        codec.release()
    }

    private fun nanosLe(value: Long): ByteBuffer =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).apply { flip() }

    private companion object {
        const val INPUT_TIMEOUT_US = 10_000L
        const val PACKET_US = 20_000L
    }
}
