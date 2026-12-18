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

    private var scanned: List<Track> = emptyList()
    @Volatile private var sort = LibrarySort.TITLE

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
        scanned = result
        _tracks.value = sorted(result)
        _tracks.value
    }

    /** Changes the order of [tracks] (and therefore of new playback queues). */
    fun setSort(value: LibrarySort) {
        if (value == sort) return
        sort = value
        _tracks.value = sorted(scanned)
    }

    private fun sorted(list: List<Track>): List<Track> {
        val collator = Collator.getInstance(Locale("fa"))
        val byTitle = Comparator<Track> { a, b -> collator.compare(a.title, b.title) }
        return when (sort) {
            LibrarySort.TITLE -> list.sortedWith(byTitle)
            LibrarySort.DATE_ADDED -> list.sortedWith(compareByDescending<Track> { it.dateAddedSec }.then(byTitle))
        }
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
            MediaStore.Audio.Media.DATE_ADDED,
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
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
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
                    dateAddedSec = c.getLong(dateCol),
                )
            }
        }
        return list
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
