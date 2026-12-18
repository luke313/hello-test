package com.example.moodplayer.voice

import com.example.moodplayer.data.MicSource
import kotlinx.coroutines.flow.StateFlow

sealed interface ModelStatus {
    data object NotLoaded : ModelStatus
    data object Loading : ModelStatus
    data class Ready(val loadMs: Long) : ModelStatus
    data class Failed(val reason: String) : ModelStatus
}

/** One final recognizer result. [confidence] is the mean word confidence (0..1). */
data class Recognition(val text: String, val confidence: Float)

data class AudioConfig(
    val source: MicSource,
    /** Platform AcousticEchoCanceler / NoiseSuppressor (built for calls; weak against music). */
    val useEffects: Boolean,
    /** Our own echo canceller fed with the exact music being played (see voice/echo). */
    val softwareAec: Boolean = true,
)

interface RecognitionListener {
    fun onPartial(text: String)
    fun onResult(result: Recognition)
    fun onError(message: String)
}

/**
 * Offline speech engine abstraction (Vosk today; could be swapped later).
 * Only one listening session at a time.
 */
interface VoiceEngine {
    /** Live echo-canceller diagnostics while listening (null when off / not listening). */
    val echoStats: StateFlow<com.example.moodplayer.voice.echo.EchoCanceller.Stats?>

    val modelStatus: StateFlow<ModelStatus>
    val isListening: Boolean
    val echoCancelerAvailable: Boolean
    val noiseSuppressorAvailable: Boolean

    /** Loads the model if needed (off the main thread). Returns true when ready. */
    suspend fun ensureModel(): Boolean

    /** Starts listening with a closed grammar (JSON array). Returns false if it could not start. */
    fun start(grammarJson: String, audio: AudioConfig, listener: RecognitionListener): Boolean

    fun stop()

    /**
     * Records the next [seconds] of echo-canceller audio to private storage for diagnosis.
     * Returns false when not listening with the software echo canceller.
     */
    fun recordEchoDump(seconds: Int): Boolean
}
