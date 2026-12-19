package com.example.moodplayer.voice

import com.example.moodplayer.diag.AppLog
import org.vosk.Model
import org.vosk.Recognizer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Second-pass check for the wake word. Partial results of the main recognizer flicker: during
 * loud music the wake word appears in them for a fraction of a second although nobody said it.
 * When it appears, the last [WINDOW_SAMPLES] of audio are decoded again, as a final result, with a
 * grammar of the wake word against ordinary decoy words only. Only a confident wake word there
 * counts as "heard" (used to duck the music early).
 *
 * [feed] and [onPartial] are called from the recording thread; decoding runs on its own thread so
 * the microphone is never starved.
 */
internal class WakeVerifier(
    model: Model,
    private val wakeWord: String,
    private val listener: RecognitionListener,
    private val isRunning: () -> Boolean,
) {
    private val wakeToken = PersianNormalizer.normalize(wakeWord)
    private val history = ShortArray(HISTORY_SAMPLES)
    private var head = 0
    private var filled = 0
    private var wakeInPartial = false
    @Volatile private var busy = false
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "wake-verify") }

    // Created here, used and closed only on the executor thread.
    private val recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), CommandVocabulary.wakeVerifyGrammarJson())
        .apply { setWords(true) }

    fun feed(audio: ShortArray, count: Int) {
        for (i in 0 until count) {
            history[head] = audio[i]
            head = (head + 1) % history.size
        }
        filled = minOf(history.size, filled + count)
    }

    fun onPartial(text: String) {
        val has = PersianNormalizer.tokens(text).contains(wakeToken)
        if (has && !wakeInPartial && !busy) submit(text)
        wakeInPartial = has
    }

    /** End of an utterance (final result): the next appearance is a new candidate. */
    fun onUtteranceEnd() {
        wakeInPartial = false
    }

    private fun submit(partial: String) {
        val len = minOf(filled, WINDOW_SAMPLES)
        val segment = ShortArray(len)
        val start = (head - len + history.size) % history.size
        for (i in 0 until len) segment[i] = history[(start + i) % history.size]
        busy = true
        executor.execute {
            try {
                val began = System.nanoTime()
                recognizer.acceptWaveForm(segment, segment.size)
                val result = VoskVoiceEngine.parseResult(recognizer.finalResult)
                recognizer.reset()
                val conf = result?.confidenceOf(wakeWord) ?: 0f
                val accepted = conf >= MIN_CONFIDENCE
                val ms = (System.nanoTime() - began) / 1_000_000
                AppLog.i(
                    TAG,
                    "Wake check: partial '$partial' -> '${result?.text.orEmpty()}' wake conf=${"%.2f".format(java.util.Locale.US, conf)} " +
                        "(${ms} ms) -> ${if (accepted) "ACCEPT" else "reject"}",
                )
                if (isRunning()) listener.onWakeCheck(accepted, conf)
            } catch (e: Throwable) {
                AppLog.e(TAG, "Wake check failed", e)
            } finally {
                busy = false
            }
        }
    }

    fun close() {
        executor.execute { runCatching { recognizer.close() } }
        executor.shutdown()
    }

    companion object {
        private const val TAG = "Voice"
        private const val SAMPLE_RATE = 16_000
        private const val HISTORY_SAMPLES = SAMPLE_RATE * 2
        private const val WINDOW_SAMPLES = SAMPLE_RATE * 3 / 2
        const val MIN_CONFIDENCE = 0.7f
    }
}
