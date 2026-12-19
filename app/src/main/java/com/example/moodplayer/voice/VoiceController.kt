package com.example.moodplayer.voice

import android.media.AudioManager
import android.media.ToneGenerator
import com.example.moodplayer.data.SettingsRepository
import com.example.moodplayer.diag.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Executes recognized commands on the player. Always called on the main thread. */
interface CommandExecutor {
    fun execute(command: VoiceCommand)
    /** Lower music volume while waiting for a command after the wake phrase. */
    fun duck()
    fun unduck()
}

enum class ListenMode { PUSH_TO_TALK, WAKE_WORD }

data class VoiceUiState(
    val mode: ListenMode? = null,
    val awaitingCommand: Boolean = false,
    val partial: String = "",
    val lastHeard: String? = null,
    val lastConfidence: Float? = null,
    /** Persian feedback line shown on screen. */
    val message: String? = null,
) {
    val listening: Boolean get() = mode != null
}

/**
 * Orchestrates listening sessions on top of a [VoiceEngine]:
 * push-to-talk (one command then stop) and wake word (continuous, wake phrase then command).
 * [scope] must use the main dispatcher.
 */
class VoiceController(
    private val engine: VoiceEngine,
    private val settings: SettingsRepository,
    private val executor: CommandExecutor,
    private val scope: CoroutineScope,
    private val parser: CommandParser = CommandParser(),
) {
    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    /** true = command executed, false = rejected/not understood. UI turns this into haptics. */
    private val _feedback = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    val feedback: SharedFlow<Boolean> = _feedback.asSharedFlow()

    private var earlyDucked = false
    private var lastFinalNanos = 0L
    private var earlyDuckJob: Job? = null
    private var timeoutJob: Job? = null
    private var tone: ToneGenerator? = null

    // ---------------------------------------------------------------- push-to-talk

    suspend fun startPushToTalk() {
        if (_state.value.mode == ListenMode.WAKE_WORD) {
            _state.update { it.copy(message = "حالت کلمهٔ بیدارباش فعال است؛ بگویید «${CommandVocabulary.WAKE_PHRASE}»") }
            return
        }
        if (_state.value.mode != null) {
            stop()
            return
        }
        if (!prepare()) return
        val s = settings.current()
        _state.update { it.copy(mode = ListenMode.PUSH_TO_TALK, partial = "", message = MSG_LISTENING) }
        val ok = engine.start(
            CommandVocabulary.grammarJson(includeWake = false),
            AudioConfig(s.micSource, s.echoCanceler, s.musicEchoCanceller),
            object : RecognitionListener {
                override fun onPartial(text: String) = post { _state.update { it.copy(partial = text) } }
                override fun onResult(result: Recognition) = post { onPushToTalkResult(result, s.minConfidence) }
                override fun onError(message: String) = post { fail("خطای میکروفون: $message") }
            },
        )
        if (!ok) {
            fail("شروع شنیدن ممکن نشد")
            return
        }
        AppLog.i(TAG, "Push-to-talk started")
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(PTT_TIMEOUT_MS)
            AppLog.i(TAG, "Push-to-talk timeout")
            endSession("چیزی شنیده نشد")
        }
    }

    private fun onPushToTalkResult(r: Recognition, minConfidence: Float) {
        if (_state.value.mode != ListenMode.PUSH_TO_TALK) return
        engine.stop()
        timeoutJob?.cancel()
        val command = parser.parse(r.text)
        logResult(r, command, minConfidence)
        val message = handleCommand(r, command, minConfidence)
        _state.update { it.copy(mode = null, partial = "", lastHeard = r.text, lastConfidence = r.confidence, message = message) }
    }

    // ---------------------------------------------------------------- wake word

    /** Starts continuous listening. Call only while the app (or its mic service) is in the foreground. */
    suspend fun startWakeWord(): Boolean {
        if (_state.value.mode == ListenMode.WAKE_WORD) return true
        if (_state.value.mode != null) stop()
        if (!prepare()) return false
        val s = settings.current()
        val ok = engine.start(
            CommandVocabulary.grammarJson(includeWake = true),
            AudioConfig(s.micSource, s.echoCanceler, s.musicEchoCanceller),
            object : RecognitionListener {
                override fun onPartial(text: String) = post { _state.update { it.copy(partial = text) } }
                override fun onResult(result: Recognition) = post { onWakeResult(result, s.minConfidence) }
                override fun onError(message: String) = post { fail("خطای میکروفون: $message") }
                override fun onWakeCheck(accepted: Boolean, confidence: Float) = post { onWakeVerified(accepted) }
            },
            wakeWord = CommandVocabulary.WAKE_PHRASE,
        )
        if (!ok) {
            fail("شروع شنیدن ممکن نشد")
            return false
        }
        AppLog.i(TAG, "Wake-word listening started (phrase='${CommandVocabulary.WAKE_PHRASE}')")
        _state.update {
            it.copy(mode = ListenMode.WAKE_WORD, awaitingCommand = false, partial = "",
                message = "منتظر «${CommandVocabulary.WAKE_PHRASE}»…")
        }
        return true
    }

    /**
     * Ducks the music as soon as the wake word is confirmed by the second-pass check (it appeared
     * in a partial result and a separate decode of the last 1.5 s agrees), so the command that
     * follows is spoken over quiet music. Unconfirmed flickers in partial results are ignored.
     */
    private fun onWakeVerified(accepted: Boolean) {
        if (!accepted) return
        if (_state.value.mode != ListenMode.WAKE_WORD || earlyDucked || _state.value.awaitingCommand) return
        // The utterance already ended (short "سیمرغ بعدی"): its final result was handled.
        if (System.nanoTime() - lastFinalNanos < 700_000_000L) return
        earlyDucked = true
        executor.duck()
        AppLog.i(TAG, "Wake word confirmed, music ducked")
        earlyDuckJob?.cancel()
        earlyDuckJob = scope.launch {
            delay(EARLY_DUCK_MAX_MS) // safety net if no final result arrives
            releaseEarlyDuck()
        }
    }

    private fun releaseEarlyDuck() {
        earlyDuckJob?.cancel()
        if (!earlyDucked) return
        earlyDucked = false
        if (!_state.value.awaitingCommand) executor.unduck()
    }

    private fun onWakeResult(r: Recognition, minConfidence: Float) {
        if (_state.value.mode != ListenMode.WAKE_WORD) return
        lastFinalNanos = System.nanoTime()
        try {
            handleWakeResult(r, minConfidence)
        } finally {
            releaseEarlyDuck()
        }
    }

    private fun handleWakeResult(r: Recognition, minConfidence: Float) {
        _state.update { it.copy(partial = "", lastHeard = r.text, lastConfidence = r.confidence) }

        if (_state.value.awaitingCommand) {
            val wake = parser.parseWake(r.text)
            val command = if (wake.wakeHeard) wake.command else parser.parse(r.text)
            logResult(r, command, minConfidence)
            if (command == null) return // keep waiting until the timeout
            timeoutJob?.cancel()
            executor.unduck()
            val message = handleCommand(r, command, minConfidence)
            _state.update { it.copy(awaitingCommand = false, message = message) }
            return
        }

        val wake = parser.parseWake(r.text)
        logResult(r, wake.command, minConfidence, wake = wake.wakeHeard)
        if (!wake.wakeHeard) return
        // Confidence of the wake word itself (the utterance mean is diluted by other words).
        val wakeConf = r.confidenceOf(CommandVocabulary.WAKE_PHRASE)
        if (wakeConf < minConfidence) {
            AppLog.i(TAG, "Wake word ignored: its confidence ${fmt(wakeConf)} < ${fmt(minConfidence)}")
            return
        }
        if (wake.command != null) {
            val message = handleCommand(r, wake.command, minConfidence)
            _state.update { it.copy(message = message) }
            return
        }
        // Wake phrase alone: duck music and wait briefly for the command.
        executor.duck()
        beep(true)
        _state.update { it.copy(awaitingCommand = true, message = "بفرمایید…") }
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(WAKE_COMMAND_WINDOW_MS)
            executor.unduck()
            AppLog.i(TAG, "No command after wake phrase")
            _state.update { it.copy(awaitingCommand = false, message = "دستوری شنیده نشد") }
        }
    }

    // ---------------------------------------------------------------- shared

    fun stop() {
        timeoutJob?.cancel()
        earlyDuckJob?.cancel()
        if (earlyDucked) { earlyDucked = false; executor.unduck() }
        engine.stop()
        if (_state.value.awaitingCommand) executor.unduck()
        if (_state.value.mode != null) AppLog.i(TAG, "Listening stopped")
        _state.update { it.copy(mode = null, awaitingCommand = false, partial = "") }
    }

    private suspend fun prepare(): Boolean {
        if (engine.modelStatus.value !is ModelStatus.Ready) {
            _state.update { it.copy(message = "در حال بارگذاری مدل صوتی…") }
        }
        if (!engine.ensureModel()) {
            fail("مدل صوتی بارگذاری نشد")
            return false
        }
        return true
    }

    /** Applies confidence threshold, executes, returns the Persian feedback line. */
    /** Mean confidence of the words that matter (decoys and [unk] excluded). */
    private fun commandConfidence(r: Recognition): Float {
        val relevant = r.words.filter {
            val w = PersianNormalizer.normalize(it.word)
            w != PersianNormalizer.UNK && w !in decoys
        }
        return if (relevant.isEmpty()) r.confidence else relevant.map { it.confidence }.average().toFloat()
    }

    private val decoys = CommandVocabulary.DECOY_WORDS.map { PersianNormalizer.normalize(it) }.toSet()

    private fun handleCommand(r: Recognition, command: VoiceCommand?, minConfidence: Float): String {
        val confidence = commandConfidence(r)
        return when {
            command == null -> {
                feedback(false)
                "متوجه نشدم: «${r.text}»"
            }
            confidence < minConfidence -> {
                feedback(false)
                "مطمئن نیستم (${percent(confidence)}): «${r.text}»"
            }
            else -> {
                executor.execute(command)
                feedback(true)
                "✓ ${command.label}"
            }
        }
    }

    private fun endSession(message: String) {
        engine.stop()
        if (_state.value.awaitingCommand) executor.unduck()
        _state.update { it.copy(mode = null, awaitingCommand = false, partial = "", message = message) }
        feedback(false)
    }

    private fun fail(message: String) {
        AppLog.w(TAG, message)
        timeoutJob?.cancel()
        engine.stop()
        if (_state.value.awaitingCommand) executor.unduck()
        _state.update { it.copy(mode = null, awaitingCommand = false, partial = "", message = message) }
        feedback(false)
    }

    private fun feedback(success: Boolean) {
        beep(success)
        _feedback.tryEmit(success)
    }

    private fun beep(success: Boolean) {
        try {
            val t = tone ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 40).also { tone = it }
            t.startTone(if (success) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 150)
        } catch (e: Exception) {
            AppLog.w(TAG, "Tone failed: ${e.message}")
        }
    }

    private fun logResult(r: Recognition, command: VoiceCommand?, min: Float, wake: Boolean = false) {
        AppLog.i(
            TAG,
            "Heard '${r.text}' conf=${fmt(r.confidence)} (min ${fmt(min)}) words=" +
                r.words.joinToString(" ") { it.word + ":" + fmt(it.confidence) } +
                (if (wake) " wake=yes" else "") + " -> ${command ?: "no command"}",
        )
    }

    private fun post(block: () -> Unit) {
        scope.launch { block() }
    }

    companion object {
        private const val TAG = "Voice"
        private const val MSG_LISTENING = "در حال شنیدن…"
        const val PTT_TIMEOUT_MS = 7_000L
        const val WAKE_COMMAND_WINDOW_MS = 3_500L
        const val EARLY_DUCK_MAX_MS = 6_000L

        private fun fmt(f: Float) = String.format(java.util.Locale.US, "%.2f", f)
        private fun percent(f: Float) = "${(f * 100).toInt()}٪"
    }
}
