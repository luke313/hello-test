package com.example.moodplayer.voice.echo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Simulated "phone plays music and hears it": the canceller must find the delay, remove most of
 * the echo, and keep the near-end voice.
 */
class EchoCancellerTest {
    private val rate = 16_000
    private val nanosPerSample = 62_500L // 1e9 / 16000

    /** Reference provider whose write head runs [lead] samples ahead of the microphone. */
    private class FakeReference(
        private val signal: FloatArray,
        private val lead: Int,
        private val jitterMs: Double = 0.0,
    ) : EchoReference {
        private val rnd = Random(5)
        private var wobble = 0.0
        override val sampleRate = 16_000
        override fun headAt(nanos: Long): Double {
            // Real devices: the write-side clock wobbles by milliseconds (bursty AudioTrack writes).
            wobble = 0.7 * wobble + 0.3 * rnd.nextGaussian() * jitterMs * 16
            return nanos / 62_500.0 + lead + wobble
        }
        override fun read(start: Long, out: FloatArray, len: Int) {
            for (i in 0 until len) {
                val idx = start + i
                out[i] = if (idx < 0 || idx >= signal.size) 0f else signal[idx.toInt()]
            }
        }
        override fun isActive(nanos: Long) = true
    }

    private fun music(seconds: Int, rnd: Random): FloatArray {
        val n = seconds * rate
        val x = FloatArray(n)
        var freqs = DoubleArray(3) { 200.0 + rnd.nextDouble() * 1800 }
        var bass = 60.0 + rnd.nextDouble() * 60
        for (t in 0 until n) {
            if (t % (rate * 4 / 10) == 0) {
                freqs = DoubleArray(3) { 200.0 + rnd.nextDouble() * 1800 }
                bass = 60.0 + rnd.nextDouble() * 60
            }
            val time = t.toDouble() / rate
            var v = 0.0
            for (f in freqs) v += 0.08 * sin(2 * PI * f * time)
            v += 0.12 * sin(2 * PI * bass * time)
            val beat = (t % (rate / 2)).toDouble() / rate // drum every 0.5 s
            v += 0.3 * exp(-beat / 0.06) * rnd.nextGaussian() * 0.5
            v += 0.01 * rnd.nextGaussian()
            x[t] = v.toFloat()
        }
        return x
    }

    private fun speech(n: Int, from: Int, to: Int): FloatArray {
        val s = FloatArray(n)
        for (t in from until to) {
            val time = (t - from).toDouble() / rate
            val syllable = 0.5 - 0.5 * kotlin.math.cos(2 * PI * 4 * time) // 4 syllables/s
            var v = 0.0
            for (h in 1..25) {
                val f = 140.0 * h
                // crude formants around 500, 1500, 2500 Hz
                val w = exp(-((f - 500) / 200).let { it * it }) + 0.6 * exp(-((f - 1500) / 250).let { it * it }) +
                    0.3 * exp(-((f - 2500) / 300).let { it * it })
                v += w * sin(2 * PI * f * time)
            }
            s[t] = (0.12 * syllable * v).toFloat()
        }
        return s
    }

    private class Result(val out: FloatArray, val mic: FloatArray, val echo: FloatArray, val speech: FloatArray, val canceller: EchoCanceller)

    private fun simulate(
        config: EchoCanceller.Config,
        seconds: Int = 14,
        lead: Int = 3200,
        acoustic: Int = 2400,
        jitterMs: Double = 0.0,
    ): Result {
        val rnd = Random(42)
        val ref = music(seconds, rnd)
        val n = ref.size
        // Speaker -> mic path: direct sound + 25 ms of decaying reflections, plus mild non-linearity.
        val rir = FloatArray(400) { k -> if (k == 0) 0.6f else (0.25 * exp(-k / 60.0) * rnd.nextGaussian()).toFloat() }
        val echo = FloatArray(n)
        for (t in 0 until n) {
            var v = 0.0
            for (k in rir.indices) {
                val i = t - acoustic - k
                if (i >= 0) v += rir[k] * ref[i]
            }
            echo[t] = (v - 0.05 * v * v * v).toFloat()
        }
        val sp = speech(n, 10 * rate, 12 * rate)
        val mic = FloatArray(n) { echo[it] + sp[it] + 0.002f * rnd.nextGaussian().toFloat() }

        val canceller = EchoCanceller(FakeReference(ref, lead, jitterMs), config)
        val out = FloatArray(n)
        var outPos = 0
        val chunk = 1600
        val inBuf = ShortArray(chunk)
        val outBuf = ShortArray(chunk + 1024)
        var pos = 0
        while (pos < n) {
            val c = minOf(chunk, n - pos)
            for (i in 0 until c) inBuf[i] = (mic[pos + i] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort()
            pos += c
            val w = canceller.process(inBuf, c, pos * nanosPerSample, outBuf)
            for (i in 0 until w) if (outPos < n) out[outPos++] = outBuf[i] / 32768f
        }
        return Result(out, mic, echo, sp, canceller)
    }

    /** Output sample i corresponds to input sample i - LATENCY (one WOLA block). */
    private val latency = 256

    private fun energy(x: FloatArray, from: Int, to: Int, shift: Int = 0): Double {
        var s = 0.0
        for (t in from until to) { val v = x[t + shift].toDouble(); s += v * v }
        return s
    }

    @Test fun findsDelayAndCancelsEcho() {
        val r = simulate(EchoCanceller.Config())
        val delay = r.canceller.stats.delayMs
        println("Estimated delay: $delay ms (true 350 ms)")
        assertTrue("delay not found", delay != null)
        assertEquals(350.0, delay!!.toDouble(), 5.0)

        val from = 6 * rate; val to = 10 * rate
        val erle = 10 * log10(energy(r.mic, from, to) / energy(r.out, from, to, latency))
        println("ERLE (linear + residual suppression), music only: %.1f dB".format(erle))
        assertTrue("ERLE too low: $erle dB", erle > 25)

        // Rhythmic music must not fool the delay estimator: cancellation already works early.
        val early = 10 * log10(energy(r.mic, 2 * rate, 4 * rate) / energy(r.out, 2 * rate, 4 * rate, latency))
        println("ERLE seconds 2-4: %.1f dB".format(early))
        assertTrue("slow start: $early dB", early > 15)
    }

    @Test fun toleratesReferenceClockJitter() {
        val r = simulate(EchoCanceller.Config(), jitterMs = 10.0)
        val from = 6 * rate; val to = 10 * rate
        val erle = 10 * log10(energy(r.mic, from, to) / energy(r.out, from, to, latency))
        println("ERLE with ±10 ms reference clock jitter: %.1f dB".format(erle))
        assertTrue("jitter breaks cancellation: $erle dB", erle > 25)
    }

    @Test fun linearFilterAloneReducesEcho() {
        val r = simulate(EchoCanceller.Config(residualSuppression = false))
        val from = 6 * rate; val to = 10 * rate
        val erle = 10 * log10(energy(r.mic, from, to) / energy(r.out, from, to, latency))
        println("ERLE (linear only), music only: %.1f dB".format(erle))
        assertTrue("linear ERLE too low: $erle dB", erle > 15)
    }

    @Test fun keepsNearEndSpeech() {
        val r = simulate(EchoCanceller.Config())
        val from = (10.2 * rate).toInt(); val to = (11.8 * rate).toInt()
        // Speech-to-interference ratio before (echo) and after (everything that is not speech).
        val before = 10 * log10(energy(r.speech, from, to) / energy(r.echo, from, to))
        var resid = 0.0
        var sp = 0.0
        var outE = 0.0
        for (t in from until to) {
            val o = r.out[t + latency].toDouble()
            val s = r.speech[t].toDouble()
            resid += (o - s) * (o - s); sp += s * s; outE += o * o
        }
        val after = 10 * log10(sp / resid)
        val kept = 10 * log10(outE / sp)
        println("Speech/echo before: %.1f dB, speech/residual after: %.1f dB, output/speech energy: %.1f dB".format(before, after, kept))
        assertTrue("voice should become clearer (before $before, after $after)", after > before + 6)
        assertTrue("voice should not be suppressed away ($kept dB)", kept > -6)
    }

    @Test fun passesThroughWhenNoMusic() {
        val silentRef = object : EchoReference {
            override val sampleRate = 16_000
            override fun headAt(nanos: Long) = Double.NaN
            override fun read(start: Long, out: FloatArray, len: Int) = out.fill(0f, 0, len)
            override fun isActive(nanos: Long) = false
        }
        val c = EchoCanceller(silentRef)
        val input = ShortArray(1600) { (10000 * sin(2 * PI * 440 * it / rate)).toInt().toShort() }
        val out = ShortArray(1600 + 1024)
        var total = 0
        val collected = ArrayList<Short>()
        repeat(5) { val w = c.process(input, input.size, 0L, out); total += w; for (i in 0 until w) collected += out[i] }
        // After the WOLA latency, output equals input (gain 1 reconstruction).
        var maxErr = 0
        for (i in 2000 until 7000) maxErr = maxOf(maxErr, abs(collected[i] - input[(i - latency) % 1600]))
        assertTrue("passthrough distorted (max error $maxErr)", maxErr <= 3)
    }
}

class FftAndResamplerTest {
    @Test fun fftRoundTrip() {
        val fft = Fft(512)
        val rnd = Random(1)
        val re = FloatArray(512) { rnd.nextFloat() - 0.5f }
        val im = FloatArray(512)
        val orig = re.copyOf()
        fft.transform(re, im, inverse = false)
        fft.transform(re, im, inverse = true)
        for (i in 0 until 512) assertEquals(orig[i], re[i], 1e-4f)
    }

    @Test fun fftFindsSineBin() {
        val fft = Fft(256)
        val re = FloatArray(256) { sin(2 * PI * 10 * it / 256).toFloat() }
        val im = FloatArray(256)
        fft.transform(re, im, inverse = false)
        val mag = FloatArray(129) { sqrt(re[it] * re[it] + im[it] * im[it]) }
        assertEquals(10, mag.indices.maxByOrNull { mag[it] })
    }

    @Test fun resampler44kTo16kKeepsToneAndLength() {
        val r = Resampler(44_100, 16_000)
        val input = FloatArray(44_100) { (0.5 * sin(2 * PI * 1000 * it / 44_100)).toFloat() }
        val out = ArrayList<Float>()
        // Feed in uneven chunks like the player does.
        var pos = 0
        val sizes = intArrayOf(1024, 4096, 777, 2048)
        var s = 0
        while (pos < input.size) {
            val c = minOf(sizes[s++ % sizes.size], input.size - pos)
            r.process(input.copyOfRange(pos, pos + c), c) { o, n -> for (i in 0 until n) out += o[i] }
            pos += c
        }
        assertEquals(16_000.0, out.size.toDouble(), 30.0)
        // Amplitude preserved and frequency correct (zero crossings ≈ 2 per period).
        val mid = out.subList(2000, 14000)
        val peak = mid.maxOrNull()!!
        assertEquals(0.5, peak.toDouble(), 0.03)
        var crossings = 0
        for (i in 1 until mid.size) if ((mid[i - 1] < 0) != (mid[i] < 0)) crossings++
        assertEquals(1500.0, crossings.toDouble(), 10.0) // 12000 samples = 0.75 s of 1 kHz
    }
}
