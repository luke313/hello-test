package com.example.moodplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.moodplayer.MoodPlayerApp
import com.example.moodplayer.data.LibrarySort
import com.example.moodplayer.data.MicSource
import com.example.moodplayer.data.QueueRequest
import com.example.moodplayer.data.Settings
import com.example.moodplayer.data.Track
import com.example.moodplayer.data.VoiceMode
import com.example.moodplayer.diag.AppLog
import com.example.moodplayer.diag.CrashHandler
import com.example.moodplayer.voice.PersianNormalizer
import com.example.moodplayer.voice.WakeWordService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as MoodPlayerApp).graph

    val tracks: StateFlow<List<Track>> = graph.tracks.tracks
    val query = MutableStateFlow("")
    val filtered: StateFlow<List<Track>> = combine(tracks, query) { list, q ->
        val nq = PersianNormalizer.normalize(q)
        if (nq.isEmpty()) list
        else list.filter {
            PersianNormalizer.normalize(it.title).contains(nq) ||
                PersianNormalizer.normalize(it.artist.orEmpty()).contains(nq)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val player = graph.player.state
    val voice = graph.voice.state
    val voiceFeedback = graph.voice.feedback
    val modelStatus = graph.voiceEngine.modelStatus
    val echoCancelerAvailable get() = graph.voiceEngine.echoCancelerAvailable
    val noiseSuppressorAvailable get() = graph.voiceEngine.noiseSuppressorAvailable
    val unprocessedSupported get() = graph.voiceEngine.unprocessedSupported
    val settings: StateFlow<Settings> = graph.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val wakeServiceRunning = WakeWordService.running

    private val _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()
    private val _scannedOnce = MutableStateFlow(false)
    val scannedOnce: StateFlow<Boolean> = _scannedOnce.asStateFlow()

    private val _crashReport = MutableStateFlow(CrashHandler.read(app))
    val crashReport: StateFlow<String?> = _crashReport.asStateFlow()

    init {
        graph.player.connect()
        viewModelScope.launch {
            while (true) {
                _position.value = graph.player.positionMs()
                delay(500)
            }
        }
        viewModelScope.launch { settings.collect { graph.tracks.setSort(it.librarySort) } }
        // Load the speech model in the background so the first mic press is fast.
        viewModelScope.launch { graph.voiceEngine.ensureModel() }
    }

    /** Called when the audio permission is (already) granted; scans once per process. */
    fun onAudioPermissionGranted() {
        if (!_scannedOnce.value && !_scanning.value) refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _scanning.value = true
            val list = graph.tracks.refresh()
            _scanning.value = false
            _scannedOnce.value = true
            restoreQueueIfEmpty(list)
        }
    }

    private suspend fun restoreQueueIfEmpty(list: List<Track>) {
        val c = graph.player.awaitController()
        if (c.mediaItemCount > 0 || list.isEmpty()) return
        val s = graph.settings.current()
        val queue = graph.queueSource.buildQueue(QueueRequest.AllSongs)
        val index = queue.indexOfFirst { it.mediaId == s.lastMediaId }.coerceAtLeast(0)
        graph.player.setQueue(queue, index, play = false)
        graph.player.setShuffle(s.shuffle)
        graph.player.setRepeatMode(s.repeatMode)
        AppLog.i("Library", "Queue restored: ${queue.size} tracks, start=$index, shuffle=${s.shuffle}, repeat=${s.repeatMode}")
    }

    fun play(track: Track) {
        viewModelScope.launch {
            graph.player.awaitController()
            val queue = graph.queueSource.buildQueue(QueueRequest.AllSongs)
            val index = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            graph.player.setQueue(queue, index, play = true)
        }
    }

    fun trackFor(mediaId: String?): Track? = mediaId?.let { id -> tracks.value.firstOrNull { it.mediaId == id } }

    fun playPause() = graph.player.playPause()
    fun next() = graph.player.next()
    fun previous() = graph.player.previous()
    fun seekTo(ms: Long) {
        graph.player.seekTo(ms)
        _position.value = ms
    }
    fun toggleShuffle() = graph.player.toggleShuffle()
    fun cycleRepeat() = graph.player.cycleRepeat()

    fun onMicPressed() {
        viewModelScope.launch { graph.voice.startPushToTalk() }
    }

    fun startWakeService() = WakeWordService.start(getApplication())
    fun stopWakeService() = WakeWordService.stop(getApplication())

    /** Turns wake-word mode on (remembered) and starts listening. Call only while the UI is visible. */
    fun enableWakeWord() {
        viewModelScope.launch { graph.settings.setVoiceMode(VoiceMode.WAKE_WORD) }
        if (!WakeWordService.running.value) startWakeService()
    }

    /** Back to push-to-talk; stops background listening. */
    fun disableWakeWord() = setVoiceMode(VoiceMode.PUSH_TO_TALK)

    /**
     * Called while the UI is visible: restarts wake-word listening if the mode is on and it is not
     * running (e.g. after MIUI killed it or after a reboot). Android forbids starting a microphone
     * foreground service from the background, so this is the only safe place to auto-start it.
     */
    fun autoStartWakeWordIfEnabled(micGranted: Boolean) {
        if (micGranted && settings.value.voiceMode == VoiceMode.WAKE_WORD && !WakeWordService.running.value) {
            AppLog.i("WakeService", "Auto-starting wake-word listening (mode is on)")
            startWakeService()
        }
    }

    fun setVoiceMode(mode: VoiceMode) {
        viewModelScope.launch { graph.settings.setVoiceMode(mode) }
        if (mode == VoiceMode.PUSH_TO_TALK) stopWakeService()
    }
    fun setMinConfidence(v: Float) { viewModelScope.launch { graph.settings.setMinConfidence(v) } }
    fun setMicSource(v: MicSource) { viewModelScope.launch { graph.settings.setMicSource(v) } }
    fun setEchoCanceler(v: Boolean) { viewModelScope.launch { graph.settings.setEchoCanceler(v) } }
    fun setLibrarySort(v: LibrarySort) { viewModelScope.launch { graph.settings.setLibrarySort(v) } }
    fun recordEchoDump() = graph.voiceEngine.recordEchoDump(DUMP_SECONDS)
    fun setMusicEchoCanceller(v: Boolean) { viewModelScope.launch { graph.settings.setMusicEchoCanceller(v) } }
    val echoStats = graph.voiceEngine.echoStats

    fun clearCrash() {
        CrashHandler.clear(getApplication())
        _crashReport.value = null
    }

    companion object {
        const val DUMP_SECONDS = 20
    }
}
