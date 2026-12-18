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
 *  2. Delay estimation: cross-correlates log-energy envelopes of mic and reference (16 ms
 *     resolution, up to [Config.maxDelayMs]); the adaptive filter then only has to model the
 *     short speaker->mic path around that delay.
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
        val stepSize: Float = 0.5f,
        val residualSuppression: Boolean = true,
        /** Echo estimate over-subtraction factor for the residual suppressor. */
        val suppressionStrength: Float = 1.5f,
        /** Gain floor of the residual suppressor (0.15 ≈ -16 dB): keeps speech natural for ASR. */
        val suppressionFloor: Float = 0.15f,
        val maxDelayMs: Int = 1_500,
        /** The filter starts this many blocks before the estimated delay (covers estimation error). */
        val delayMarginBlocks: Int = 4,
    )

    data class Stats(
        /** Music is playing and the canceller is aligned and running. */
        val cancelling: Boolean,
        val musicActive: Boolean,
        val delayMs: Int?,
        /** Echo return loss enhancement of the whole chain (mic energy / output energy), dB. */
        val erleDb: Float,
    )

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

    // ---- delay estimation (log-energy envelopes, one value per block)
    private val envSize = 250
    private val micEnv = FloatArray(envSize)
    private val refEnv = FloatArray(envSize)
    private var envTotal = 0L
    private var blocksSinceEstimate = 0
    private val maxLag = config.maxDelayMs * rate / 1000 / n
    private var delayBlocks = -1
    private var candidate = -1
    private var candidateHits = 0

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
        if (offset.isNaN() || abs(raw - offset) > rate * 0.1) {
            // Discontinuity (start, seek, pause/resume): re-learn the alignment.
            offset = raw
            resetDelay()
        } else {
            offset += 0.05 * (raw - offset)
        }
    }

    private fun processBlock(endIndex: Long) {
        if (!musicActive) {
            emit(inBlock, null)
            publishStats(cancelling = false)
            return
        }
        val refEnd = (endIndex + offset).roundToLong()

        // Envelope history for delay estimation (reference taken at zero extra delay).
        reference.read(refEnd - n, tmp, n)
        pushEnvelope(energy(inBlock), energy(tmp))
        if (++blocksSinceEstimate >= ESTIMATE_EVERY_BLOCKS) {
            blocksSinceEstimate = 0
            estimateDelay()
        }
        if (delayBlocks < 0) {
            emit(inBlock, null)
            publishStats(cancelling = false)
            return
        }

        val lead = (delayBlocks - config.delayMarginBlocks).coerceAtLeast(0).toLong() * n
        reference.read(refEnd - lead - n, xNew, n)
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

    // ------------------------------------------------------------------ delay estimation

    private fun pushEnvelope(micEnergy: Float, refEnergy: Float) {
        val i = (envTotal % envSize).toInt()
        micEnv[i] = 10f * log10(micEnergy + 1e-10f)
        refEnv[i] = 10f * log10(refEnergy + 1e-10f)
        envTotal++
    }

    private fun estimateDelay() {
        val avail = minOf(envTotal, envSize.toLong()).toInt()
        if (avail < MIN_ENVELOPE_BLOCKS) return
        val lags = minOf(maxLag, avail - MIN_OVERLAP_BLOCKS)
        if (lags <= 0) return
        val first = envTotal - avail // chronological index of the oldest stored value
        var best = -1
        var bestCorr = -2.0
        val corr = DoubleArray(lags + 1)
        for (lag in 0..lags) {
            // corr(mic[t], ref[t - lag]) for t in [first + lag, envTotal)
            var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0
            var cnt = 0
            var t = first + lag
            while (t < envTotal) {
                val a = micEnv[(t % envSize).toInt()].toDouble()
                val b = refEnv[((t - lag) % envSize).toInt()].toDouble()
                sa += a; sb += b; saa += a * a; sbb += b * b; sab += a * b
                cnt++; t++
            }
            val cov = sab - sa * sb / cnt
            val va = saa - sa * sa / cnt
            val vb = sbb - sb * sb / cnt
            val c = if (va <= 1e-6 || vb <= 1e-6) 0.0 else cov / sqrt(va * vb)
            corr[lag] = c
            if (c > bestCorr) { bestCorr = c; best = lag }
        }
        var second = -2.0
        for (lag in 0..lags) if (abs(lag - best) > 2 && corr[lag] > second) second = corr[lag]
        if (best < 0 || bestCorr < 0.35 || bestCorr - second < 0.05) return

        if (candidate >= 0 && abs(best - candidate) <= 1) candidateHits++ else { candidate = best; candidateHits = 1 }
        if (candidateHits >= 2 && (delayBlocks < 0 || abs(best - delayBlocks) > 2)) {
            delayBlocks = best
            resetFilters()
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun resetDelay() {
        delayBlocks = -1
        candidate = -1
        candidateHits = 0
        envTotal = 0
        blocksSinceEstimate = 0
        resetFilters()
    }

    private fun resetFilters() {
        clear(bgRe, bgIm)
        clear(fgRe, fgIm)
        for (j in 0 until p) { xRe[j].fill(0f); xIm[j].fill(0f) }
        xTime.fill(0f)
        sEd = 0.0; sEb = 0.0; sEf = 0.0
    }

    private fun publishStats(cancelling: Boolean) {
        val erle = if (cancelling) (10 * log10(sIn / sOut)).toFloat() else 0f
        stats = Stats(
            cancelling = cancelling,
            musicActive = musicActive,
            delayMs = if (delayBlocks >= 0) delayBlocks * n * 1000 / rate else null,
            erleDb = erle,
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
        private const val ESTIMATE_EVERY_BLOCKS = 31
        private const val MIN_ENVELOPE_BLOCKS = 120
        private const val MIN_OVERLAP_BLOCKS = 60
    }
}
