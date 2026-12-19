package com.example.moodplayer.voice.echo

import kotlin.math.abs

/** Source of the far-end ("what the phone is playing") signal for the echo canceller. */
interface EchoReference {
    /** Sample rate of the reference stream (equals the microphone rate, 16 kHz). */
    val sampleRate: Int

    /**
     * Smoothed write position of the reference stream (in samples) at monotonic time [nanos],
     * or NaN when unknown. Its offset to the real loudspeaker output is constant while playing;
     * the echo canceller estimates the remaining delay itself.
     */
    fun headAt(nanos: Long): Double

    /** Copies reference samples [start, start+len) into [out]; missing samples read as 0. */
    fun read(start: Long, out: FloatArray, len: Int)

    /** True when the player wrote audio recently (music is playing). */
    fun isActive(nanos: Long): Boolean

    /** Gain applied after the tap (player volume, e.g. 0.3 while ducking), as of now. */
    val outputGain: Float get() = 1f
}

/** Thread-safe ring buffer + smoothed clock for the reference stream. */
class ReferenceBuffer(
    override val sampleRate: Int = 16_000,
    seconds: Int = 8,
) : EchoReference {
    private val ring = FloatArray(sampleRate * seconds)
    private var written = 0L
    private var anchored = false
    private var anchorNanos = 0L
    private var anchorPos = 0.0
    @Volatile private var lastWriteNanos = Long.MIN_VALUE

    /** Player volume; applies to audio at the moment it is played, so it is read, not written. */
    @Volatile override var outputGain = 1f

    /** Diagnostics: receives every write (samples, count, time). */
    @Volatile var tap: ((FloatArray, Int, Long) -> Unit)? = null

    /** Number of clock re-anchors (discontinuities: start, seek, pause/resume). For diagnostics. */
    @Volatile var reanchors = 0
        private set

    @Synchronized
    fun write(samples: FloatArray, n: Int, nanos: Long) {
        for (i in 0 until n) ring[((written + i) % ring.size).toInt()] = samples[i]
        written += n
        lastWriteNanos = nanos
        tap?.invoke(samples, n, nanos)
        val predicted = predict(nanos)
        val error = written - predicted
        if (!anchored || abs(error) > sampleRate * REANCHOR_SECONDS) {
            anchored = true
            anchorNanos = nanos
            anchorPos = written.toDouble()
            reanchors++
        } else {
            // Slowly pull the smoothed clock towards the bursty write position.
            anchorPos = predicted + error * CLOCK_GAIN
            anchorNanos = nanos
        }
    }

    /** Marks a discontinuity (seek, new format): the next write re-anchors the clock. */
    @Synchronized
    fun discontinuity() {
        anchored = false
    }

    private fun predict(nanos: Long): Double = anchorPos + (nanos - anchorNanos) * sampleRate / 1e9

    @Synchronized
    override fun headAt(nanos: Long): Double = if (anchored) predict(nanos) else Double.NaN

    @Synchronized
    override fun read(start: Long, out: FloatArray, len: Int) {
        val oldest = written - ring.size
        for (i in 0 until len) {
            val idx = start + i
            out[i] = if (idx < 0 || idx < oldest || idx >= written) 0f else ring[(idx % ring.size).toInt()]
        }
    }

    override fun isActive(nanos: Long): Boolean = nanos - lastWriteNanos < ACTIVE_NANOS

    companion object {
        private const val REANCHOR_SECONDS = 0.15
        private const val CLOCK_GAIN = 0.02
        private const val ACTIVE_NANOS = 400_000_000L
    }
}
