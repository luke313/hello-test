package com.example.moodplayer.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.example.moodplayer.voice.echo.PlaybackReference
import android.content.Context
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.moodplayer.MoodPlayerApp
import com.example.moodplayer.diag.AppLog
import com.example.moodplayer.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground media playback service (type mediaPlayback). Media3 builds the notification /
 * lock-screen controls (previous, play-pause, next) from the session automatically.
 */
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob())

    @OptIn(UnstableApi::class) // setMaxSeekToPreviousPositionMs
    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this, MusicTapRenderersFactory(this))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true, // pause on calls, duck on transient interruptions
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // "Previous": restart the track if more than 3 s in, otherwise go to the previous one.
            .setMaxSeekToPreviousPositionMs(3_000)
            .build()
        player.addListener(PersistingListener())

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .build()
        AppLog.i(TAG, "Playback service created")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        AppLog.i(TAG, "Playback service destroyed")
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    /** Saves shuffle / repeat / current track, and logs playback errors. */
    private inner class PersistingListener : Player.Listener {
        private val settings get() = (application as MoodPlayerApp).graph.settings

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val id = mediaItem?.mediaId ?: return
            scope.launch { settings.setLastMediaId(id) }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            scope.launch { settings.setShuffle(shuffleModeEnabled) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            scope.launch { settings.setRepeatMode(repeatMode) }
        }

        override fun onPlayerError(error: PlaybackException) {
            AppLog.e(TAG, "Playback error ${error.errorCodeName}", error)
        }
    }

    companion object {
        private const val TAG = "Playback"
    }
}

/** Adds a tee to the audio pipeline that copies the decoded music to the echo-canceller reference. */
@OptIn(UnstableApi::class)
private class MusicTapRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf(TeeAudioProcessor(PlaybackReference)))
        .build()
}
