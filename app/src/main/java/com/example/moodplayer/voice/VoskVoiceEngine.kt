package com.example.moodplayer.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import com.example.moodplayer.data.MicSource
import com.example.moodplayer.diag.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.example.moodplayer.voice.echo.EchoCanceller
import com.example.moodplayer.voice.echo.EchoDumpRecorder
import com.example.moodplayer.voice.echo.PlaybackReference
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import kotlin.coroutines.resume

/**
 * Vosk-based engine. Reads the microphone itself (instead of Vosk's SpeechService) so we can
 * choose the audio source and attach AcousticEchoCanceler / NoiseSuppressor.
 */
class VoskVoiceEngine(private val context: Context) : VoiceEngine {

    private val _modelStatus = MutableStateFlow<ModelStatus>(ModelStatus.NotLoaded)
    override val modelStatus: StateFlow<ModelStatus> = _modelStatus.asStateFlow()

    override val echoCancelerAvailable: Boolean by lazy { safe { AcousticEchoCanceler.isAvailable() } }
    /** Whether the device declares support for the UNPROCESSED microphone source. */
    override val unprocessedSupported: Boolean by lazy {
        val am = context.getSystemService(android.media.AudioManager::class.java)
        am?.getProperty(android.media.AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }

    override val noiseSuppressorAvailable: Boolean by lazy { safe { NoiseSuppressor.isAvailable() } }

    private val _echoStats = MutableStateFlow<EchoCanceller.Stats?>(null)
    override val echoStats: StateFlow<EchoCanceller.Stats?> = _echoStats.asStateFlow()

    @Volatile private var pendingDump: EchoDumpRecorder? = null
    @Volatile private var softwareAecActive = false

    override fun recordEchoDump(seconds: Int): Boolean {
        if (!softwareAecActive) return false
        pendingDump = EchoDumpRecorder(java.io.File(context.filesDir, "aec-dump"), seconds, PlaybackReference.buffer)
        AppLog.i(TAG, "Echo dump requested: $seconds s")
        return true
    }

    @Volatile private var model: Model? = null
    private val loadMutex = Mutex()

    @Volatile private var worker: Thread? = null
    /** Incremented per listening session; a loop runs only while its id is current. */
    private val session = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var activeId = -1
    override val isListening: Boolean get() = activeId == session.get() && worker?.isAlive == true

    override suspend fun ensureModel(): Boolean = loadMutex.withLock {
        if (model != null) return@withLock true
        _modelStatus.value = ModelStatus.Loading
        val started = System.currentTimeMillis()
        AppLog.i(TAG, "Loading Vosk model…")
        val result = withContext(Dispatchers.IO) {
            suspendCancellableCoroutine<Result<Model>> { cont ->
                try {
                    // Copies assets/model-fa -> filesDir/model once (re-copied when assets/model-fa/uuid changes).
                    StorageService.unpack(
                        context, ASSET_DIR, TARGET_DIR,
                        { m -> if (cont.isActive) cont.resume(Result.success(m)) },
                        { e -> if (cont.isActive) cont.resume(Result.failure(e)) },
                    )
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resume(Result.failure(e))
                }
            }
        }
        val elapsed = System.currentTimeMillis() - started
        result.fold(
            onSuccess = {
                model = it
                _modelStatus.value = ModelStatus.Ready(elapsed)
                AppLog.i(TAG, "Model loaded in $elapsed ms")
                true
            },
            onFailure = {
                _modelStatus.value = ModelStatus.Failed(it.message ?: it.javaClass.simpleName)
                AppLog.e(TAG, "Model load failed after $elapsed ms", it)
                false
            },
        )
    }

    @SuppressLint("MissingPermission") // checked right below
    override fun start(grammarJson: String, audio: AudioConfig, listener: RecognitionListener, wakeWord: String?): Boolean {
        val m = model
        if (m == null) {
            listener.onError("model not loaded")
            return false
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.onError("RECORD_AUDIO not granted")
            return false
        }
        stop()

        val source = when (audio.source) {
            MicSource.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            MicSource.VOICE_COMMUNICATION -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            MicSource.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
            MicSource.MIC -> MediaRecorder.AudioSource.MIC
        }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, SAMPLE_RATE / 5 * 2) // >= 200 ms
        val record = try {
            AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize * 2)
        } catch (e: Exception) {
            AppLog.e(TAG, "AudioRecord creation failed", e)
            listener.onError("microphone unavailable")
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            AppLog.e(TAG, "AudioRecord not initialized (source=${audio.source})")
            listener.onError("microphone unavailable")
            return false
        }

        val effects = mutableListOf<AudioEffect>()
        // The platform noise suppressor / echo canceller are non-linear and time-varying; in front of
        // our linear echo canceller they make the echo path unlearnable, so they are skipped then.
        if (audio.useEffects && !audio.softwareAec) {
            if (echoCancelerAvailable) safeCreate { AcousticEchoCanceler.create(record.audioSessionId) }?.let { effects += it }
            if (noiseSuppressorAvailable) safeCreate { NoiseSuppressor.create(record.audioSessionId) }?.let { effects += it }
            effects.forEach { runCatching { it.enabled = true } }
        }

        val recognizer = try {
            Recognizer(m, SAMPLE_RATE.toFloat(), grammarJson).apply { setWords(true) }
        } catch (e: Exception) {
            AppLog.e(TAG, "Recognizer creation failed", e)
            effects.forEach { it.release() }
            record.release()
            listener.onError("recognizer error")
            return false
        }

        AppLog.i(
            TAG,
            "Listening: source=${audio.source}, AEC=${effects.any { it is AcousticEchoCanceler }}, " +
                "NS=${effects.any { it is NoiseSuppressor }}, softwareAEC=${audio.softwareAec}",
        )
        val canceller = if (audio.softwareAec) EchoCanceller(PlaybackReference.buffer) else null
        val id = session.incrementAndGet()
        activeId = id
        val verifier = wakeWord?.let { w ->
            runCatching { WakeVerifier(m, w, listener) { session.get() == id } }
                .onFailure { AppLog.e(TAG, "Wake verifier unavailable", it) }
                .getOrNull()
        }
        val t = Thread({ loop(id, record, recognizer, effects, canceller, verifier, listener) }, "vosk-listener")
        worker = t
        t.start()
        return true
    }

    private fun loop(
        id: Int,
        record: AudioRecord,
        recognizer: Recognizer,
        effects: List<AudioEffect>,
        canceller: EchoCanceller?,
        verifier: WakeVerifier?,
        listener: RecognitionListener,
    ) {
        val buffer = ShortArray(SAMPLE_RATE / 10) // 100 ms
        val cleaned = ShortArray(buffer.size + 1024)
        var lastStatsLog = 0L
        var silentReads = 0
        var dump: EchoDumpRecorder? = null
        softwareAecActive = canceller != null
        var lastPartial = ""
        fun running() = session.get() == id
        try {
            record.startRecording()
            while (running()) {
                val n = record.read(buffer, 0, buffer.size)
                if (n < 0) {
                    AppLog.e(TAG, "AudioRecord.read error $n")
                    listener.onError("microphone read error")
                    break
                }
                if (n == 0) continue
                val now = System.nanoTime()
                // Another app (e.g. a voice assistant) can take the microphone; Android then hands
                // us pure silence. Real rooms are never below about -80 dBFS.
                var energy = 0.0
                for (i in 0 until n) energy += buffer[i].toDouble() * buffer[i]
                val dbfs = 10 * kotlin.math.log10(energy / n / (32768.0 * 32768.0) + 1e-12)
                if (dbfs < -85) {
                    if (++silentReads == 10) AppLog.w(TAG, "Microphone delivers silence (another app may be using it)")
                } else {
                    if (silentReads >= 10) AppLog.i(TAG, "Microphone sound is back after ${silentReads * 100} ms of silence")
                    silentReads = 0
                }
                var audio = buffer
                var count = n
                if (canceller != null) {
                    pendingDump?.let { d ->
                        pendingDump = null
                        dump?.finish()
                        dump = d
                        canceller.debugSink = d
                    }
                    if (dump?.finished == true) { canceller.debugSink = null; dump = null }
                    count = canceller.process(buffer, n, now, cleaned)
                    audio = cleaned
                    val st = canceller.stats
                    _echoStats.value = st
                    if (now - lastStatsLog > 5_000_000_000L) {
                        lastStatsLog = now
                        canceller.resetJitterStat()
                        AppLog.i(
                            TAG,
                            "Echo canceller: music=${st.musicActive} cancelling=${st.cancelling} " +
                                "delay=${st.delayMs ?: "?"}ms ERLE=${"%.1f".format(java.util.Locale.US, st.erleDb)}dB " +
                                "clockDev=${"%.1f".format(java.util.Locale.US, st.clockJitterMs)}ms peak=${"%.1f".format(java.util.Locale.US, st.delayPeak)} " +
                                "realigns=${st.realigns}",
                        )
                    }
                    if (count == 0) continue
                }
                verifier?.feed(audio, count)
                if (recognizer.acceptWaveForm(audio, count)) {
                    lastPartial = ""
                    verifier?.onUtteranceEnd()
                    parseResult(recognizer.result)?.let { if (running()) listener.onResult(it) }
                } else {
                    val partial = runCatching { JSONObject(recognizer.partialResult).optString("partial") }.getOrDefault("")
                    if (partial != lastPartial) {
                        lastPartial = partial
                        if (running()) listener.onPartial(partial)
                        verifier?.onPartial(partial)
                    }
                }
            }
        } catch (e: Throwable) {
            AppLog.e(TAG, "Recognition loop crashed", e)
            if (running()) listener.onError("recognition error")
        } finally {
            runCatching { record.stop() }
            record.release()
            effects.forEach { runCatching { it.release() } }
            recognizer.close()
            verifier?.close()
            _echoStats.value = null
            softwareAecActive = false
            dump?.finish()
        }
    }

    override fun stop() {
        session.incrementAndGet() // invalidates the running loop
        val t = worker
        worker = null
        if (t != null && t != Thread.currentThread()) {
            runCatching { t.join(1_000) }
        }
    }

    companion object {
        private const val TAG = "Voice"
        private const val SAMPLE_RATE = 16_000
        const val ASSET_DIR = "model-fa"
        private const val TARGET_DIR = "model"

        /** Parses a Vosk final result JSON; returns null for empty results. */
        fun parseResult(json: String): Recognition? {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val text = o.optString("text").trim()
            if (text.isEmpty()) return null
            val words = o.optJSONArray("result")
            var sum = 0.0
            var count = 0
            val list = ArrayList<RecognizedWord>()
            if (words != null) {
                for (i in 0 until words.length()) {
                    val w = words.optJSONObject(i) ?: continue
                    val word = w.optString("word")
                    val c = w.optDouble("conf", 0.0)
                    list += RecognizedWord(word, c.toFloat())
                    if (word == PersianNormalizer.UNK) continue
                    sum += c
                    count++
                }
            }
            val conf = if (count == 0) 0f else (sum / count).toFloat()
            return Recognition(text, conf, list)
        }

        private inline fun safe(block: () -> Boolean): Boolean = try { block() } catch (_: Throwable) { false }
        private inline fun <T> safeCreate(block: () -> T?): T? = try { block() } catch (_: Throwable) { null }
    }
}
