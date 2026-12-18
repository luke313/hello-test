package com.example.moodplayer.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.example.moodplayer.diag.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

/** Reads the on-device music library from MediaStore. */
class TrackRepository(private val context: Context) {

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    /** Re-scans MediaStore. Requires the audio read permission; returns empty on failure. */
    suspend fun refresh(): List<Track> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val result = try {
            query()
        } catch (e: SecurityException) {
            AppLog.w(TAG, "No permission to read audio: ${e.message}")
            emptyList()
        } catch (e: Exception) {
            AppLog.e(TAG, "MediaStore query failed", e)
            emptyList()
        }
        AppLog.i(TAG, "Library scan: ${result.size} tracks in ${System.currentTimeMillis() - started} ms")
        _tracks.value = result
        result
    }

    private fun query(): List<Track> {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val list = ArrayList<Track>()
        context.contentResolver.query(collection, projection, selection, null, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val fileName = c.getString(nameCol).orEmpty()
                list += Track(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    title = cleanTitle(c.getString(titleCol), fileName),
                    artist = cleanArtist(c.getString(artistCol)),
                    durationMs = c.getLong(durCol),
                    albumId = c.getLong(albumCol),
                )
            }
        }
        val collator = Collator.getInstance(Locale("fa"))
        return list.sortedWith { a, b -> collator.compare(a.title, b.title) }
    }

    companion object {
        private const val TAG = "Library"

        fun cleanTitle(title: String?, fileName: String): String {
            val t = title?.trim().orEmpty()
            if (t.isNotEmpty()) return t
            val base = fileName.substringBeforeLast('.', fileName).trim()
            return base.ifEmpty { fileName }
        }

        fun cleanArtist(artist: String?): String? {
            val a = artist?.trim().orEmpty()
            return if (a.isEmpty() || a == MediaStore.UNKNOWN_STRING) null else a
        }
    }
}
