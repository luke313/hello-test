package com.example.moodplayer.voice.echo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds how far the microphone lags the reference (speaker -> room -> mic, plus output buffering)
 * with GCC-PHAT on 4 kHz decimated signals, smoothed over consecutive estimates.
 *
 * Unlike energy-envelope correlation, the phase transform looks at fine waveform structure, so
 * the periodic beat of music does not produce false peaks one bar later.
 */
class DelayEstimator(maxDelaySamples: Int) {
    private val decim = 4
    private val size = 16_384
    private val maxLag = maxDelaySamples / decim
    private val maxWindow = 8_192
    private val fft = Fft(size)
    private val taps = FloatArray(31)
    private val gRe = DoubleArray(size)
    private val gIm = DoubleArray(size)
    private val aRe = FloatArray(size)
    private val aIm = FloatArray(size)
    private val bRe = FloatArray(size)
    private val bIm = FloatArray(size)
    private val lo = ceil(80.0 / 4000 * size).toInt()
    private val hi = floor(1800.0 / 4000 * size).toInt()

    /** Current delay in 16 kHz samples, or -1 when not known yet. */
    var delay = -1
        private set
    private var candidate = -1
    private var hits = 0

    /** Last peak-to-RMS ratio, for diagnostics. */
    var lastPeakToRms = 0f
        private set

    init {
        require(maxWindow + maxLag <= size) { "max delay too long" }
        val fc = 1700.0 / 16_000
        var sum = 0.0
        val t0 = (taps.size - 1) / 2.0
        for (k in taps.indices) {
            val t = k - t0
            val x = 2 * fc * t
            val sinc = if (t == 0.0) 1.0 else sin(PI * x) / (PI * x)
            val w = 0.54 - 0.46 * cos(2 * PI * k / (taps.size - 1))
            taps[k] = (2 * fc * sinc * w).toFloat()
            sum += taps[k]
        }
        for (k in taps.indices) taps[k] = (taps[k] / sum).toFloat()
    }

    fun reset() {
        gRe.fill(0.0)
        gIm.fill(0.0)
        delay = -1
        candidate = -1
        hits = 0
    }

    /** Low-pass + take every 4th sample, aligned so the last output is at src[srcLen-1]. */
    private fun decimate(src: FloatArray, srcOffset: Int, srcLen: Int, dst: FloatArray, count: Int) {
        val half = (taps.size - 1) / 2
        val start = srcLen - count * decim
        for (i in 0 until count) {
            val c = start + i * decim + decim - 1
            var acc = 0f
            for (k in taps.indices) {
                val j = c + k - half
                if (j in 0 until srcLen) acc += src[srcOffset + j] * taps[k]
            }
            dst[i] = acc
        }
    }

    /**
     * [mic] holds the newest [micLen] microphone samples starting at [micOffset]; [ref] holds
     * [micLen] + maxDelay reference samples whose last one is simultaneous with the last mic sample
     * (zero extra delay). Returns the current delay estimate (16 kHz samples) or -1.
     */
    fun estimate(mic: FloatArray, micOffset: Int, micLen: Int, ref: FloatArray, refLen: Int): Int {
        val w = minOf(maxWindow, micLen / decim)
        aRe.fill(0f); aIm.fill(0f); bRe.fill(0f); bIm.fill(0f)
        decimate(ref, 0, refLen, aRe, minOf(w + maxLag, refLen / decim))
        decimate(mic, micOffset, micLen, bRe, w)
        fft.transform(aRe, aIm, inverse = false)
        fft.transform(bRe, bIm, inverse = false)

        // Cross spectrum conj(B)·A, normalized so each estimate has equal weight, then smoothed.
        var total = 0.0
        for (k in lo..hi) {
            val cr = bRe[k].toDouble() * aRe[k] + bIm[k].toDouble() * aIm[k]
            val ci = bRe[k].toDouble() * aIm[k] - bIm[k].toDouble() * aRe[k]
            total += hypot(cr, ci)
        }
        if (total <= 1e-12) return delay
        for (k in lo..hi) {
            val cr = bRe[k].toDouble() * aRe[k] + bIm[k].toDouble() * aIm[k]
            val ci = bRe[k].toDouble() * aIm[k] - bIm[k].toDouble() * aRe[k]
            gRe[k] = 0.6 * gRe[k] + 0.4 * cr / total
            gIm[k] = 0.6 * gIm[k] + 0.4 * ci / total
        }
        aRe.fill(0f); aIm.fill(0f)
        for (k in lo..hi) {
            val mag = hypot(gRe[k], gIm[k]) + 1e-30
            aRe[k] = (gRe[k] / mag).toFloat()
            aIm[k] = (gIm[k] / mag).toFloat()
            aRe[size - k] = aRe[k]
            aIm[size - k] = -aIm[k]
        }
        fft.transform(aRe, aIm, inverse = true) // r[k] = sum_j b[j]·a[j+k]; delay = maxLag - k

        var best = -1
        var bestValue = -Float.MAX_VALUE
        for (k in 0..maxLag) if (aRe[k] > bestValue) { bestValue = aRe[k]; best = k }
        var second = -Float.MAX_VALUE
        var sq = 0.0
        for (k in 0..maxLag) {
            sq += aRe[k].toDouble() * aRe[k]
            // Peaks within 50 ms belong to the same echo path (reflections).
            if (abs(k - best) > 200 && aRe[k] > second) second = aRe[k]
        }
        val rms = sqrt(sq / (maxLag + 1)).toFloat()
        lastPeakToRms = if (rms > 0) bestValue / rms else 0f
        if (bestValue < 5 * rms || bestValue < 1.3f * second) return delay

        // Earliest strong peak within 100 ms before the best one (direct sound before reflections).
        var earliest = best
        for (k in best + 1..minOf(maxLag, best + 400)) if (aRe[k] >= 0.5f * bestValue) earliest = k
        val d = (maxLag - earliest) * decim

        if (candidate >= 0 && abs(d - candidate) <= 4 * decim) hits++ else { candidate = d; hits = 1 }
        val strong = bestValue > 8 * rms && bestValue > 1.6f * second
        if ((hits >= 2 || (delay < 0 && strong)) && (delay < 0 || abs(d - delay) > 64)) delay = d
        return delay
    }
}
