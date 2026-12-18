package com.example.moodplayer

import android.app.Application
import android.content.Context
import android.os.Build
import com.example.moodplayer.data.AllSongsQueueSource
import com.example.moodplayer.data.QueueSource
import com.example.moodplayer.data.SettingsRepository
import com.example.moodplayer.data.TrackRepository
import com.example.moodplayer.diag.AppLog
import com.example.moodplayer.diag.CrashHandler
import com.example.moodplayer.playback.PlayerCommandExecutor
import com.example.moodplayer.playback.PlayerConnection
import com.example.moodplayer.voice.VoiceController
import com.example.moodplayer.voice.VoiceEngine
import com.example.moodplayer.voice.VoskVoiceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual dependency wiring; small enough that a DI framework would only add weight. */
class AppGraph(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsRepository(context)
    val tracks = TrackRepository(context)
    /** Phase 2: replace with an AI-backed QueueSource. */
    val queueSource: QueueSource = AllSongsQueueSource(tracks)
    val player = PlayerConnection(context)
    val voiceEngine: VoiceEngine = VoskVoiceEngine(context)
    val voice = VoiceController(voiceEngine, settings, PlayerCommandExecutor(context, player), appScope)
}

class MoodPlayerApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        CrashHandler.install(this)
        graph = AppGraph(this)
        AppLog.i(
            "App",
            "Start ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA}) on Android ${Build.VERSION.RELEASE} " +
                "SDK ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL}",
        )
    }
}
