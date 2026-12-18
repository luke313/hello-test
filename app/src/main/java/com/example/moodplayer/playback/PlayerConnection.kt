package com.example.moodplayer.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.moodplayer.data.Track
import com.example.moodplayer.diag.AppLog
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

data class PlayerUiState(
    val connected: Boolean = false,
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val trackUri: Uri? = null,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queueSize: Int = 0,
)

/**
 * App-wide wrapper around a [MediaController] connected to [PlaybackService].
 * All methods must be called on the main thread.
 */
class PlayerConnection(private val context: Context) {

    private var future: ListenableFuture<MediaController>? = null
    private val controllerFlow = MutableStateFlow<MediaController?>(null)
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    val controller: MediaController? get() = controllerFlow.value

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish(player)
    }

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
        future = f
        f.addListener({
            try {
                val c = f.get()
                c.addListener(listener)
                controllerFlow.value = c
                publish(c)
                AppLog.i(TAG, "Controller connected (queue=${c.mediaItemCount})")
            } catch (e: Exception) {
                AppLog.e(TAG, "Controller connection failed", e)
                future = null
            }
        }, ContextCompat.getMainExecutor(context))
    }

    suspend fun awaitController(): MediaController {
        connect()
        return controllerFlow.filterNotNull().first()
    }

    private fun publish(p: Player) {
        val item = p.currentMediaItem
        val md = item?.mediaMetadata
        _state.value = PlayerUiState(
            connected = true,
            mediaId = item?.mediaId,
            title = md?.title?.toString(),
            artist = md?.artist?.toString(),
            trackUri = item?.localConfiguration?.uri ?: item?.requestMetadata?.mediaUri,
            isPlaying = p.isPlaying,
            durationMs = p.duration.coerceAtLeast(0),
            shuffle = p.shuffleModeEnabled,
            repeatMode = p.repeatMode,
            queueSize = p.mediaItemCount,
        )
    }

    fun positionMs(): Long = controller?.currentPosition ?: 0L

    fun setQueue(tracks: List<Track>, startIndex: Int, startPositionMs: Long = 0, play: Boolean) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        c.setMediaItems(tracks.map { it.toMediaItem() }, startIndex.coerceIn(0, tracks.lastIndex), startPositionMs)
        c.prepare()
        if (play) c.play()
    }

    fun playPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
            c.play()
        }
    }

    fun play() {
        val c = controller ?: return
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun pause() { controller?.pause() }
    fun next() { controller?.seekToNext() }

    /** Restarts the track when >3 s in, otherwise previous (see PlaybackService). */
    fun previous() { controller?.seekToPrevious() }

    /** Always the previous song (wraps with repeat-all; restarts the first song otherwise). */
    fun previousTrack() {
        val c = controller ?: return
        if (c.hasPreviousMediaItem()) c.seekToPreviousMediaItem() else c.seekTo(0)
    }

    fun seekTo(ms: Long) { controller?.seekTo(ms) }
    fun setShuffle(on: Boolean) { controller?.shuffleModeEnabled = on }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }

    /** off -> all -> one -> off */
    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun setRepeatMode(mode: Int) { controller?.repeatMode = mode }

    /** Player-level volume (0..1), used for ducking during wake-word commands. */
    fun setPlayerVolume(v: Float) { controller?.volume = v }

    companion object {
        private const val TAG = "Player"

        fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setArtworkUri(Uri.parse("content://media/external/audio/albumart/$albumId"))
                    .build()
            )
            .build()
    }
}
