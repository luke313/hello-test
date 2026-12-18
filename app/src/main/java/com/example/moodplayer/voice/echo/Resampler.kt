package com.example.moodplayer.voice.echo

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Streaming windowed-sinc resampler (mono float), used to bring the player's PCM
 * (usually 44.1 or 48 kHz) to the recognizer's 16 kHz. Quality only needs to be good enough
 * for echo cancellation, so 24 taps with a precomputed polyphase table.
 */
class Resampler(private val inRate: Int, private val outRate: Int) {
    private val ratio = inRate.toDouble() / outRate // input samples per output sample
    private val passthrough = inRate == outRate
    private val taps = 2 * HALF_TAPS
    private val table: Array<FloatArray>
    private val history = FloatArray(taps + 8192)
    private var historyLen = 0
    /** Position of the next output sample, in input samples relative to history[0]. */
    private var position = (HALF_TAPS - 1).toDouble()

    init {
        // Cutoff a bit below the lower Nyquist frequency, normalized to the input rate.
        val cutoff = 0.45 * minOf(inRate, outRate) / inRate
        table = Array(PHASES + 1) { p ->
            val frac = p.toDouble() / PHASES
            val h = FloatArray(taps)
            var sum = 0.0
            for (k in 0 until taps) {
                val t = (k - (HALF_TAPS - 1)) - frac // distance from the output position
                val x = 2 * cutoff * t
                val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
                val w = 0.5 + 0.5 * cos(PI * t / HALF_TAPS)
                val v = 2 * cutoff * sinc * w
                h[k] = v.toFloat()
                sum += v
            }
            for (k in 0 until taps) h[k] = (h[k] / sum).toFloat() // unity DC gain
            h
        }
    }

    /** Resamples [n] input samples; calls [emit] with each output chunk. */
    fun process(input: FloatArray, n: Int, emit: (FloatArray, Int) -> Unit) {
        if (passthrough) {
            emit(input, n)
            return
        }
        var offset = 0
        val out = FloatArray(((n / ratio) + 4).toInt())
        var outCount = 0
        while (offset < n) {
            val chunk = minOf(n - offset, history.size - historyLen)
            System.arraycopy(input, offset, history, historyLen, chunk)
            historyLen += chunk
            offset += chunk
            // Produce every output whose filter window is fully inside the history.
            while (position + HALF_TAPS + 1 < historyLen) {
                val base = floor(position).toInt()
                val frac = position - base
                val coeffs = table[(frac * PHASES).toInt()]
                var acc = 0f
                val start = base - (HALF_TAPS - 1)
                for (k in 0 until taps) acc += history[start + k] * coeffs[k]
                if (outCount == out.size) {
                    emit(out, outCount); outCount = 0
                }
                out[outCount++] = acc
                position += ratio
            }
            // Drop consumed history, keeping the samples the next window needs.
            val keepFrom = (floor(position).toInt() - (HALF_TAPS - 1)).coerceAtLeast(0)
            if (keepFrom > 0) {
                System.arraycopy(history, keepFrom, history, 0, historyLen - keepFrom)
                historyLen -= keepFrom
                position -= keepFrom
            }
        }
        if (outCount > 0) emit(out, outCount)
    }

    companion object {
        private const val HALF_TAPS = 12
        private const val PHASES = 256
    }
}
