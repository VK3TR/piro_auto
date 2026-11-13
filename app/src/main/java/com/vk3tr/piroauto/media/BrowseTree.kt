package com.vk3tr.piroauto.media

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.vk3tr.piroauto.R

/**
 * The browse list Android Auto shows: two levels, short lists
 * (docs/phase1-plan.md, "In-car UX"). The folders are empty in the skeleton.
 */
object BrowseTree {
    const val ROOT = "root"
    const val BANDS = "bands"
    const val SAVED = "saved"
    const val RECENT = "recent"
    const val TUNE = "tune"

    fun root(): MediaItem = folder(ROOT, "PiRO")

    fun children(context: Context, parentId: String): List<MediaItem> = when (parentId) {
        ROOT -> listOf(
            folder(BANDS, context.getString(R.string.browse_bands)),
            folder(SAVED, context.getString(R.string.browse_saved)),
            folder(RECENT, context.getString(R.string.browse_recent)),
            folder(TUNE, context.getString(R.string.browse_tune)),
        )
        else -> emptyList()
    }

    private fun folder(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            )
            .build()
}
