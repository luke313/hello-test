package com.example.moodplayer.data

import android.net.Uri

/** One audio file from the device library. */
data class Track(
    val id: Long,
    val uri: Uri,
    val title: String,
    /** Null when the file has no artist tag. */
    val artist: String?,
    val durationMs: Long,
    val albumId: Long,
) {
    val mediaId: String get() = id.toString()
}
