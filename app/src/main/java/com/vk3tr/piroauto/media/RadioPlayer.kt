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
 * "track". In phase 1 it will
 *  - play decoded Opus receive audio through AudioTrack,
 *  - show frequency and mode as the title, S-meter and decoded text as the subtitle,
 *  - turn next/previous into tuning steps and pause into PTT (docs/phase1-plan.md,
 *    "Console and steering-wheel controls"),
 *  - report a fixed-length track at speed zero so the progress bar tunes.
 *
 * This skeleton only reports a ready, not-connected state.
 */
@OptIn(UnstableApi::class)
class RadioPlayer(looper: Looper) : SimpleBasePlayer(looper) {

    private var title: String = "Not connected"
    private var subtitle: String? = null
    private var playWhenReady = true

    override fun getState(): State {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build()
        val item = MediaItem.Builder().setMediaId(MEDIA_ID).setMediaMetadata(metadata).build()
        return State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder()
                    .addAll(
                        COMMAND_PLAY_PAUSE,
                        COMMAND_GET_CURRENT_MEDIA_ITEM,
                        COMMAND_GET_METADATA,
                        COMMAND_GET_TIMELINE,
                        COMMAND_SEEK_TO_NEXT,
                        COMMAND_SEEK_TO_PREVIOUS,
                    )
                    .build(),
            )
            .setPlaylist(listOf(MediaItemData.Builder(MEDIA_ID).setMediaItem(item).build()))
            .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(STATE_READY)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        // Phase 1: a pause from a car key toggles PTT, subject to the checks in
        // the plan's "PTT on a media key"; nothing may key the radio from here yet.
        this.playWhenReady = playWhenReady
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        // Phase 1: next/previous tune one step; progress-bar seeks tune by the
        // distance from the middle of the track.
        return Futures.immediateVoidFuture()
    }

    /** Updates the now-playing lines shown in the car and on the phone. */
    fun setNowPlaying(title: String, subtitle: String?) {
        this.title = title
        this.subtitle = subtitle
        invalidateState()
    }

    companion object {
        const val MEDIA_ID = "radio"
    }
}
