package com.example.moodplayer.voice.echo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Software acoustic echo canceller for "the phone hears the music it plays".
 *
 * The far-end reference is the exact PCM the player renders ([EchoReference]). Pipeline per
 * 16 ms block (16 kHz):
 *  1. Clock alignment: maps microphone sample indices to reference indices.
 *  2. Delay estimation: GCC-PHAT ([DelayEstimator]) up to [Config.maxDelayMs]; the adaptive
 *     filter then only has to model the short speaker->mic path around that delay.
 *  3. Linear AEC: partitioned-block frequency-domain NLMS (MDF) with a background filter that
 *     always adapts and a foreground filter that is used for output and only updated when the
 *     background is clearly better (robust against the user's voice, i.e. double talk).
 *  4. Residual echo suppression: per-frequency Wiener-like gain from the echo estimate, for the
 *     non-linear part (small phone speakers distort) the linear filter cannot model.
 *
 * Pure Kotlin, no allocations per block. Not thread-safe: use from the recording thread.
 */
class EchoCanceller(
    private val reference: EchoReference,
    private val config: Config = Config(),
) {
    data class Config(
        val blockSize: Int = 256,
        /** Filter length = partitions * blockSize (16 * 16 ms = 256 ms around the delay). */
        val partitions: Int = 16,
        val stepSize: Float = 0.7f,
        val residualSuppression: Boolean = true,
        /** Echo estimate over-subtraction factor for the residual suppressor. */
        val suppressionStrength: Float = 1.5f,
        /** Gain floor of the residual suppressor (0.15 ≈ -16 dB): keeps speech natural for ASR. */
        val suppressionFloor: Float = 0.15f,
        val maxDelayMs: Int = 1_500,
        /** The filter starts this many samples before the estimated delay (32 ms). */
        val delayMarginSamples: Int = 512,
    )

    data class Stats(
        /** Music is playing and the canceller is aligned and running. */
        val cancelling: Boolean,
        val musicActive: Boolean,
        val delayMs: Int?,
        /** Echo return loss enhancement of the whole chain (mic energy / output energy), dB. */
        val erleDb: Float,
        /** Largest deviation of the reference clock from the frozen alignment, ms (diagnostics). */
        val clockJitterMs: Float = 0f,
        /** Strength of the last delay-estimate peak (peak / RMS of the correlation). */
        val delayPeak: Float = 0f,
        val realigns: Int = 0,
    )

    /** Receives every processed block: raw mic, reference at zero extra delay, cleaned output. */
    fun interface DebugSink {
        fun onBlock(mic: FloatArray, refAligned: FloatArray, out: FloatArray)
    }

    @Volatile var debugSink: DebugSink? = null

    private val n = config.blockSize
    private val m = 2 * n
    private val p = config.partitions
    private val rate = reference.sampleRate
    private val fft = Fft(m)

    // ---- stream bookkeeping
    private var micIndex = 0L
    private var offset = Double.NaN
    private val inBlock = FloatArray(n)
    private var inFill = 0
    private val outRing = FloatArray(n * 128)
    private var outRead = 0
    private var outCount = 0

    // ---- delay estimation (GCC-PHAT on the last ~2 s, every 0.5 s)
    private val maxDelaySamples = config.maxDelayMs * rate / 1000
    private val estimator = DelayEstimator(maxDelaySamples)
    private val micHistory = FloatArray(HISTORY)
    private var micHistoryLen = 0
    private var samplesSinceEstimate = 0
    private val refSegment = FloatArray(HISTORY + maxDelaySamples)
    private var delaySamples = -1
    private var deviationReads = 0
    private var maxDeviation = 0.0
    private var realigns = 0
    private val refAligned = FloatArray(n)
    private val zeros = FloatArray(n)

    // ---- adaptive filters (frequency domain, full complex spectra of size m)
    private val xTime = FloatArray(m)
    private val xRe = Array(p) { FloatArray(m) }
    private val xIm = Array(p) { FloatArray(m) }
    private var xHead = 0
    private val bgRe = Array(p) { FloatArray(m) }
    private val bgIm = Array(p) { FloatArray(m) }
    private val fgRe = Array(p) { FloatArray(m) }
    private val fgIm = Array(p) { FloatArray(m) }
    private val sx = FloatArray(m)
    private var adaptCounter = 0
    private var sEd = 0.0
    private var sEb = 0.0
    private var sEf = 0.0

    // ---- residual suppressor (WOLA, sqrt-Hann, hop n)
    private val window = FloatArray(m) { sqrt(0.5 - 0.5 * cos(2 * PI * it / m)).toFloat() }
    private val ePrev = FloatArray(n)
    private val yPrev = FloatArray(n)
    private val ola = FloatArray(n)
    private val see = FloatArray(m / 2 + 1)
    private val syy = FloatArray(m / 2 + 1)
    private val gain = FloatArray(m / 2 + 1) { 1f }

    // ---- scratch
    private val tmp = FloatArray(n)
    private val xNew = FloatArray(n)
    private val yb = FloatArray(n)
    private val yf = FloatArray(n)
    private val eb = FloatArray(n)
    private val ef = FloatArray(n)
    private val outBlock = FloatArray(n)
    private val aRe = FloatArray(m)
    private val aIm = FloatArray(m)
    private val bRe = FloatArray(m)
    private val bIm = FloatArray(m)

    // ---- stats
    private var sIn = 1e-9
    private var sOut = 1e-9
    private var musicActive = false
    @Volatile var stats = Stats(cancelling = false, musicActive = false, delayMs = null, erleDb = 0f)
        private set

    /**
     * Processes [count] microphone samples whose last sample was captured at about [endNanos]
     * (System.nanoTime clock, same as the reference). Writes cleaned samples to [out] and returns
     * how many were written (output lags input by up to two blocks). [out] must hold count + 2 blocks.
     */
    fun process(input: ShortArray, count: Int, endNanos: Long, out: ShortArray): Int {
        updateAlignment(endNanos, micIndex + count)
        musicActive = reference.isActive(endNanos) && !offset.isNaN()
        for (i in 0 until count) {
            inBlock[inFill++] = input[i] / 32768f
            micIndex++
            if (inFill == n) {
                processBlock(micIndex)
                inFill = 0
            }
        }
        var written = 0
        while (outCount > 0 && written < out.size) {
            val v = (outRing[outRead] * 32768f).coerceIn(-32768f, 32767f)
            out[written++] = v.toInt().toShort()
            outRead = (outRead + 1) % outRing.size
            outCount--
        }
        return written
    }

    private fun updateAlignment(endNanos: Long, micEnd: Long) {
        val head = reference.headAt(endNanos)
        if (head.isNaN()) return
        val raw = head - micEnd
        if (offset.isNaN()) {
            offset = raw
            resetDelay()
            return
        }
        // The alignment stays frozen: even a few samples of wobble prevent the adaptive filter from
        // converging. Real drift is tracked by the delay estimator; only a clear jump (seek,
        // pause/resume), confirmed over 3 reads, re-learns it.
        val dev = abs(raw - offset)
        if (dev > maxDeviation) maxDeviation = dev
        if (dev > rate * 0.08) {
            if (++deviationReads >= 3) {
                offset = raw
                deviationReads = 0
                realigns++
                resetDelay()
            }
        } else {
            deviationReads = 0
        }
    }

    private var emitDebugAfter = false

    private fun processBlock(endIndex: Long) {
        emitDebugAfter = false
        processBlockInner(endIndex)
        if (emitDebugAfter) debugSink?.onBlock(inBlock, refAligned, outBlock)
    }

    private fun processBlockInner(endIndex: Long) {
        if (!musicActive) {
            emit(inBlock, null)
            debugSink?.onBlock(inBlock, zeros, outBlock)
            publishStats(cancelling = false)
            return
        }
        val refEnd = (endIndex + offset).roundToLong()
        debugSink?.let {
            reference.read(refEnd - n, refAligned, n)
            emitDebugAfter = true
        }

        System.arraycopy(micHistory, n, micHistory, 0, HISTORY - n)
        System.arraycopy(inBlock, 0, micHistory, HISTORY - n, n)
        micHistoryLen = minOf(HISTORY, micHistoryLen + n)
        samplesSinceEstimate += n
        if (micHistoryLen >= FIRST_ESTIMATE && samplesSinceEstimate >= ESTIMATE_EVERY) {
            samplesSinceEstimate = 0
            val micLen = micHistoryLen - micHistoryLen % 4
            val refLen = micLen + maxDelaySamples
            reference.read(refEnd - refLen, refSegment, refLen)
            val d = estimator.estimate(micHistory, HISTORY - micLen, micLen, refSegment, refLen)
            if (d >= 0 && (delaySamples < 0 || abs(d - delaySamples) > 64)) {
                delaySamples = d
                resetFilters()
            }
        }
        if (delaySamples < 0) {
            emit(inBlock, null)
            publishStats(cancelling = false)
            return
        }

        val lead = (delaySamples - config.delayMarginSamples).coerceAtLeast(0).toLong()
        reference.read(refEnd - lead - n, xNew, n)
        val g = reference.outputGain
        if (g != 1f) for (i in 0 until n) xNew[i] *= g
        cancelLinear(inBlock, xNew)
        emit(ef, yf)
        publishStats(cancelling = true)
    }

    // ------------------------------------------------------------------ linear AEC (MDF)

    private fun cancelLinear(d: FloatArray, x: FloatArray) {
        // New reference frame [previous block | current block] -> spectrum in partition slot.
        System.arraycopy(xTime, n, xTime, 0, n)
        System.arraycopy(x, 0, xTime, n, n)
        xHead = (xHead + 1) % p
        val newRe = xRe[xHead]
        val newIm = xIm[xHead]
        System.arraycopy(xTime, 0, newRe, 0, m)
        newIm.fill(0f)
        fft.transform(newRe, newIm, inverse = false)

        var sxMean = 0f
        for (k in 0 until m) {
            var s = 0f
            for (j in 0 until p) {
                val r = xRe[j][k]
                val i = xIm[j][k]
                s += r * r + i * i
            }
            sx[k] = s
            sxMean += s
        }
        sxMean /= m

        filterOutput(bgRe, bgIm, yb)
        filterOutput(fgRe, fgIm, yf)
        var ed = 0.0
        var ebE = 0.0
        var efE = 0.0
        for (i in 0 until n) {
            eb[i] = d[i] - yb[i]
            ef[i] = d[i] - yf[i]
            ed += d[i] * d[i]
            ebE += eb[i] * eb[i]
            efE += ef[i] * ef[i]
        }

        // Adapt the background filter (NLMS, normalized per frequency bin).
        if (energy(x) > SILENCE) {
            aRe.fill(0f, 0, n)
            System.arraycopy(eb, 0, aRe, n, n)
            aIm.fill(0f)
            fft.transform(aRe, aIm, inverse = false)
            val delta = 0.05f * sxMean + 1e-9f
            for (k in 0 until m) {
                val g = config.stepSize / (sx[k] + delta)
                aRe[k] *= g
                aIm[k] *= g
            }
            for (j in 0 until p) {
                val slot = Math.floorMod(xHead - j, p)
                val xr = xRe[slot]
                val xi = xIm[slot]
                val wr = bgRe[j]
                val wi = bgIm[j]
                for (k in 0 until m) {
                    // conj(X) * E
                    wr[k] += xr[k] * aRe[k] + xi[k] * aIm[k]
                    wi[k] += xr[k] * aIm[k] - xi[k] * aRe[k]
                }
            }
            // Gradient constraint, one partition per block (round robin) to save CPU.
            val c = adaptCounter++ % p
            constrain(bgRe[c], bgIm[c])
        }

        // Foreground / background selection.
        val a = 0.7
        sEd = a * sEd + (1 - a) * ed
        sEb = a * sEb + (1 - a) * ebE
        sEf = a * sEf + (1 - a) * efE
        if (sEb < 0.8 * sEf && sEb < sEd) {
            copy(bgRe, bgIm, fgRe, fgIm)
            sEf = sEb
            for (i in 0 until n) { ef[i] = eb[i]; yf[i] = yb[i] }
        } else if (sEf > 1.5 * sEd) {
            // Foreground makes things worse (echo path changed): fall back to no cancellation.
            clear(fgRe, fgIm)
            sEf = sEd
            for (i in 0 until n) { ef[i] = d[i]; yf[i] = 0f }
        }
        if (sEb > 4 * sEd) {
            // Background diverged (usually adapting on the user's voice): restart from foreground.
            copy(fgRe, fgIm, bgRe, bgIm)
            sEb = sEf
        }
    }

    /** y = last n samples of IFFT(sum_j W_j * X_(head-j)). */
    private fun filterOutput(wRe: Array<FloatArray>, wIm: Array<FloatArray>, y: FloatArray) {
        bRe.fill(0f)
        bIm.fill(0f)
        for (j in 0 until p) {
            val slot = Math.floorMod(xHead - j, p)
            val xr = xRe[slot]
            val xi = xIm[slot]
            val wr = wRe[j]
            val wi = wIm[j]
            for (k in 0 until m) {
                bRe[k] += wr[k] * xr[k] - wi[k] * xi[k]
                bIm[k] += wr[k] * xi[k] + wi[k] * xr[k]
            }
        }
        fft.transform(bRe, bIm, inverse = true)
        System.arraycopy(bRe, n, y, 0, n)
    }

    /** Keeps the first n time-domain taps of a partition (overlap-save constraint). */
    private fun constrain(wr: FloatArray, wi: FloatArray) {
        fft.transform(wr, wi, inverse = true)
        for (k in n until m) wr[k] = 0f
        wi.fill(0f)
        fft.transform(wr, wi, inverse = false)
    }

    // ------------------------------------------------------------------ residual suppression

    /** WOLA stage; always run (gain 1 when [echo] is null) so latency is constant. */
    private fun emit(e: FloatArray, echo: FloatArray?) {
        for (i in 0 until n) {
            aRe[i] = ePrev[i] * window[i]
            aRe[i + n] = e[i] * window[i + n]
        }
        aIm.fill(0f)
        fft.transform(aRe, aIm, inverse = false)

        val suppress = echo != null && config.residualSuppression
        if (suppress) {
            for (i in 0 until n) {
                bRe[i] = yPrev[i] * window[i]
                bRe[i + n] = echo!![i] * window[i + n]
            }
            bIm.fill(0f)
            fft.transform(bRe, bIm, inverse = false)
        }
        for (k in 0..m / 2) {
            var g = 1f
            if (suppress) {
                val pe = aRe[k] * aRe[k] + aIm[k] * aIm[k]
                val py = bRe[k] * bRe[k] + bIm[k] * bIm[k]
                see[k] = 0.5f * see[k] + 0.5f * pe
                syy[k] = 0.5f * syy[k] + 0.5f * py
                val target = (1f - config.suppressionStrength * syy[k] / (see[k] + 1e-10f))
                    .coerceIn(config.suppressionFloor, 1f)
                // Fast attack, slower release.
                g = if (target < gain[k]) target else 0.6f * gain[k] + 0.4f * target
            }
            gain[k] = g
            aRe[k] *= g; aIm[k] *= g
            if (k != 0 && k != m / 2) {
                aRe[m - k] *= g; aIm[m - k] *= g
            }
        }
        fft.transform(aRe, aIm, inverse = true)
        for (i in 0 until n) outBlock[i] = ola[i] + aRe[i] * window[i]
        for (i in 0 until n) ola[i] = aRe[i + n] * window[i + n]

        System.arraycopy(e, 0, ePrev, 0, n)
        if (echo != null) System.arraycopy(echo, 0, yPrev, 0, n) else yPrev.fill(0f)

        var inE = 0.0
        var outE = 0.0
        for (i in 0 until n) {
            inE += inBlock[i] * inBlock[i]
            outE += outBlock[i] * outBlock[i]
            val idx = (outRead + outCount) % outRing.size
            if (outCount < outRing.size) {
                outRing[idx] = outBlock[i]
                outCount++
            }
        }
        if (echo != null) {
            sIn = 0.98 * sIn + 0.02 * inE
            sOut = 0.98 * sOut + 0.02 * outE
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun resetDelay() {
        estimator.reset()
        delaySamples = -1
        micHistoryLen = 0
        samplesSinceEstimate = 0
        resetFilters()
    }

    private fun resetFilters() {
        clear(bgRe, bgIm)
        clear(fgRe, fgIm)
        for (j in 0 until p) { xRe[j].fill(0f); xIm[j].fill(0f) }
        xTime.fill(0f)
        sEd = 0.0; sEb = 0.0; sEf = 0.0
    }

    /** Resets the max clock deviation shown in [stats] (called after each diagnostics log line). */
    fun resetJitterStat() { maxDeviation = 0.0 }

    private fun publishStats(cancelling: Boolean) {
        val erle = if (cancelling) (10 * log10(sIn / sOut)).toFloat() else 0f
        stats = Stats(
            cancelling = cancelling,
            musicActive = musicActive,
            delayMs = if (delaySamples >= 0) delaySamples * 1000 / rate else null,
            erleDb = erle,
            clockJitterMs = (maxDeviation * 1000 / rate).toFloat(),
            delayPeak = estimator.lastPeakToRms,
            realigns = realigns,
        )
    }

    private fun energy(v: FloatArray): Float {
        var s = 0f
        for (x in v) s += x * x
        return s
    }

    private fun clear(re: Array<FloatArray>, im: Array<FloatArray>) {
        for (j in 0 until p) { re[j].fill(0f); im[j].fill(0f) }
    }

    private fun copy(sRe: Array<FloatArray>, sIm: Array<FloatArray>, dRe: Array<FloatArray>, dIm: Array<FloatArray>) {
        for (j in 0 until p) {
            System.arraycopy(sRe[j], 0, dRe[j], 0, m)
            System.arraycopy(sIm[j], 0, dIm[j], 0, m)
        }
    }

    companion object {
        private const val SILENCE = 1e-7f
        private const val HISTORY = 32_768
        private const val FIRST_ESTIMATE = 16_000
        private const val ESTIMATE_EVERY = 8_000
    }
}
