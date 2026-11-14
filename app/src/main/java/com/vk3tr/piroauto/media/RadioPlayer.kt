package com.vk3tr.piroauto.media

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The player Android Auto sees: the radio's receive audio presented as one
 * "track" (docs/phase1-plan.md, "In-car UX" and "Console and steering-wheel
 * controls").
 *
 * - The track has a fixed length, so Android Auto shows a progress bar. A
 *   seek is a knob turn ([Actions.onSeek]); the reported position comes from
 *   [positionMs], which follows the seeks (see ProgressBarKnob) and never
 *   advances by itself.
 * - Repeat-all on a one-item playlist makes next and previous available, so
 *   the steering-wheel skip keys reach the app as seeks to the next or
 *   previous item.
 * - Play and pause are reported to [Actions.onPlayWhenReady], which says
 *   whether to take the new state: with PTT off they mute and unmute; with
 *   PTT on, the player stays "playing" so every press arrives as a pause,
 *   and the PTT rules decide what it does.
 *
 * The audio itself is played by the app's AudioPipeline, not by this class.
 */
@OptIn(UnstableApi::class)
class RadioPlayer(
    looper: Looper,
    private val durationMs: Long,
    private val positionMs: () -> Long,
    private val actions: Actions,
) : SimpleBasePlayer(looper) {

    interface Actions {
        /** Returns true if the player should take the new play/pause state. */
        fun onPlayWhenReady(playWhenReady: Boolean): Boolean
        fun onSkip(steps: Int, command: String)
        fun onSeek(positionMs: Long, command: String)
    }

    private var title = "Not connected"
    private var subtitle: String? = null
    private var artwork: ByteArray? = null
    private var playWhenReady = true

    override fun getState(): State {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setSubtitle(subtitle)
            .setArtist(subtitle)
            .apply { artwork?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build()
        val item = MediaItem.Builder().setMediaId(MEDIA_ID).setMediaMetadata(metadata).build()
        val itemData = MediaItemData.Builder(MEDIA_ID)
            .setMediaItem(item)
            .setMediaMetadata(metadata)
            .setDurationUs(durationMs * 1000)
            .setIsSeekable(true)
            .setIsDynamic(false)
            .build()
        return State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder()
                    .addAll(
                        COMMAND_PLAY_PAUSE,
                        COMMAND_GET_CURRENT_MEDIA_ITEM,
                        COMMAND_GET_METADATA,
                        COMMAND_GET_TIMELINE,
                        COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                        COMMAND_SEEK_TO_NEXT,
                        COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                        COMMAND_SEEK_TO_PREVIOUS,
                        COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                        COMMAND_SEEK_BACK,
                        COMMAND_SEEK_FORWARD,
                        // Needed for Assistant's "play ... on PiRO Auto"; the request is
                        // a voice command (see PiroMediaService), not a new playlist.
                        COMMAND_SET_MEDIA_ITEM,
                        COMMAND_PREPARE,
                    )
                    .build(),
            )
            .setPlaylist(listOf(itemData))
            .setRepeatMode(REPEAT_MODE_ALL)
            .setContentPositionMs { positionMs() } // follows the knob; never advances by itself
            .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(STATE_READY)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (actions.onPlayWhenReady(playWhenReady)) this.playWhenReady = playWhenReady
        return Futures.immediateVoidFuture() // getState() then reports the state we kept
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val name = commandName(seekCommand)
        when (seekCommand) {
            COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> actions.onSkip(+1, name)
            COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> actions.onSkip(-1, name)
            COMMAND_SEEK_FORWARD -> actions.onSkip(+10, name)
            COMMAND_SEEK_BACK -> actions.onSkip(-10, name)
            else -> actions.onSeek(positionMs, name)
        }
        return Futures.immediateVoidFuture() // getState() then reports the knob's new position
    }

    // A voice request arrives as "set these media items"; the radio stays the one item.
    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> =
        Futures.immediateVoidFuture()

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    /** Updates the now-playing lines shown in the car and on the phone. */
    fun setNowPlaying(title: String, subtitle: String?) {
        if (title == this.title && subtitle == this.subtitle) return
        this.title = title
        this.subtitle = subtitle
        invalidateState()
    }

    /** Replaces the now-playing artwork (a spectrum snapshot), or clears it with null. */
    fun setArtwork(jpeg: ByteArray?) {
        if (jpeg == null && artwork == null) return
        artwork = jpeg
        invalidateState()
    }

    companion object {
        const val MEDIA_ID = "radio"

        fun commandName(command: Int): String = when (command) {
            COMMAND_PLAY_PAUSE -> "PLAY_PAUSE"
            COMMAND_PREPARE -> "PREPARE"
            COMMAND_STOP -> "STOP"
            COMMAND_SEEK_TO_DEFAULT_POSITION -> "SEEK_TO_DEFAULT_POSITION"
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> "SEEK_IN_CURRENT_MEDIA_ITEM"
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> "SEEK_TO_PREVIOUS_MEDIA_ITEM"
            COMMAND_SEEK_TO_PREVIOUS -> "SEEK_TO_PREVIOUS"
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> "SEEK_TO_NEXT_MEDIA_ITEM"
            COMMAND_SEEK_TO_NEXT -> "SEEK_TO_NEXT"
            COMMAND_SEEK_TO_MEDIA_ITEM -> "SEEK_TO_MEDIA_ITEM"
            COMMAND_SEEK_BACK -> "SEEK_BACK"
            COMMAND_SEEK_FORWARD -> "SEEK_FORWARD"
            COMMAND_SET_SPEED_AND_PITCH -> "SET_SPEED_AND_PITCH"
            COMMAND_SET_REPEAT_MODE -> "SET_REPEAT_MODE"
            COMMAND_SET_SHUFFLE_MODE -> "SET_SHUFFLE_MODE"
            COMMAND_SET_MEDIA_ITEM -> "SET_MEDIA_ITEM"
            COMMAND_CHANGE_MEDIA_ITEMS -> "CHANGE_MEDIA_ITEMS"
            else -> "command $command"
        }
    }
}
