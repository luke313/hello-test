package com.example.moodplayer.playback

import android.content.Context
import android.media.AudioManager
import com.example.moodplayer.voice.CommandExecutor
import com.example.moodplayer.voice.VoiceCommand

/** Maps voice commands onto the player and the system music volume. */
class PlayerCommandExecutor(
    context: Context,
    private val player: PlayerConnection,
) : CommandExecutor {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override fun execute(command: VoiceCommand) {
        when (command) {
            VoiceCommand.NEXT -> player.next()
            // Saying "previous" means the previous song, never "restart this one".
            VoiceCommand.PREVIOUS -> player.previousTrack()
            VoiceCommand.PAUSE -> player.pause()
            VoiceCommand.PLAY -> player.play()
            VoiceCommand.SHUFFLE_ON -> player.setShuffle(true)
            VoiceCommand.SHUFFLE_OFF -> player.setShuffle(false)
            VoiceCommand.REPEAT_TOGGLE -> player.cycleRepeat()
            VoiceCommand.VOLUME_UP -> adjust(AudioManager.ADJUST_RAISE)
            VoiceCommand.VOLUME_DOWN -> adjust(AudioManager.ADJUST_LOWER)
        }
    }

    private fun adjust(direction: Int) {
        // Two steps per command so a single phrase is noticeable.
        repeat(2) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, if (it == 1) AudioManager.FLAG_SHOW_UI else 0) }
    }

    override fun duck() = setVolume(DUCK_VOLUME)
    override fun unduck() = setVolume(1f)

    private fun setVolume(v: Float) {
        player.setPlayerVolume(v)
        // Keep the echo-canceller reference at the level the speaker actually plays.
        com.example.moodplayer.voice.echo.PlaybackReference.playerVolume = v
    }

    companion object {
        const val DUCK_VOLUME = 0.3f
    }
}
