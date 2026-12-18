package com.example.moodplayer.voice.echo

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Taps the decoded music right before it goes to the AudioTrack (via Media3's TeeAudioProcessor),
 * downmixes to mono, resamples to 16 kHz and stores it as the echo-canceller reference.
 * Runs on the playback thread; work per buffer is small.
 */
@OptIn(UnstableApi::class)
object PlaybackReference : TeeAudioProcessor.AudioBufferSink {
    const val SAMPLE_RATE = 16_000

    val buffer = ReferenceBuffer(SAMPLE_RATE)

    /** Player volume (1.0 normally, lower while ducking) so the reference matches what is heard. */
    var playerVolume: Float
        get() = buffer.outputGain
        set(v) { buffer.outputGain = v }

    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var resampler: Resampler? = null
    private var mono = FloatArray(4096)

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        channels = channelCount
        this.encoding = encoding
        resampler = if (sampleRateHz > 0) Resampler(sampleRateHz, SAMPLE_RATE) else null
        buffer.discontinuity()
    }

    override fun handleBuffer(input: ByteBuffer) {
        val r = resampler ?: return
        val ch = channels.takeIf { it > 0 } ?: return
        val bb = input.duplicate().order(ByteOrder.nativeOrder())
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_FLOAT -> 4
            else -> return // other encodings are not used for local files with default settings
        }
        val frames = bb.remaining() / (bytesPerSample * ch)
        if (frames <= 0) return
        if (mono.size < frames) mono = FloatArray(frames)
        val gain = 1f / ch
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until ch) {
                sum += if (bytesPerSample == 2) bb.short / 32768f else bb.float
            }
            mono[f] = sum * gain
        }
        val now = System.nanoTime()
        r.process(mono, frames) { out, n -> buffer.write(out, n, now) }
    }
}
