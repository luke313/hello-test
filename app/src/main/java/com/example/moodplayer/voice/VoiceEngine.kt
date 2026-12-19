package com.example.moodplayer.voice

import com.example.moodplayer.data.MicSource
import kotlinx.coroutines.flow.StateFlow

sealed interface ModelStatus {
    data object NotLoaded : ModelStatus
    data object Loading : ModelStatus
    data class Ready(val loadMs: Long) : ModelStatus
    data class Failed(val reason: String) : ModelStatus
}

data class RecognizedWord(val word: String, val confidence: Float)

/** One final recognizer result. [confidence] is the mean word confidence (0..1). */
data class Recognition(
    val text: String,
    val confidence: Float,
    val words: List<RecognizedWord> = emptyList(),
) {
    /** Highest confidence of [word] in this result (0 when absent), compared after normalization. */
    fun confidenceOf(word: String): Float {
        val target = PersianNormalizer.normalize(word)
        return words.filter { PersianNormalizer.normalize(it.word) == target }.maxOfOrNull { it.confidence } ?: 0f
    }
}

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

    /** Result of the second-pass wake-word check (only when started with a wake word). */
    fun onWakeCheck(accepted: Boolean, confidence: Float) {}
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
    val unprocessedSupported: Boolean

    /** Loads the model if needed (off the main thread). Returns true when ready. */
    suspend fun ensureModel(): Boolean

    /** Starts listening with a closed grammar (JSON array). Returns false if it could not start. */
    fun start(grammarJson: String, audio: AudioConfig, listener: RecognitionListener, wakeWord: String? = null): Boolean

    fun stop()

    /**
     * Records the next [seconds] of echo-canceller audio to private storage for diagnosis.
     * Returns false when not listening with the software echo canceller.
     */
    fun recordEchoDump(seconds: Int): Boolean
}
