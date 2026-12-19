package com.example.moodplayer.voice.echo

import com.example.moodplayer.diag.AppLog
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records a short diagnostic dump of the echo canceller (16 kHz, 16-bit little-endian mono) into
 * its own folder files/aec-dump/<time>/ (the newest [KEEP] are kept):
 *  - mic.raw: raw microphone, out.raw: cleaned, ref.raw: reference as the canceller aligned it
 *  - refw.raw: the reference stream exactly as the player wrote it (independent of alignment)
 *  - times.csv: timestamps (System.nanoTime) of mic blocks and of reference writes
 * Files stay in the app's private storage, readable only over adb (`run-as`). Nothing leaves the phone.
 */
class EchoDumpRecorder(
    root: File,
    seconds: Int,
    private val reference: ReferenceBuffer,
) : EchoCanceller.DebugSink {
    val dir: File = File(root, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()))
    private val maxBlocks = seconds * 16_000 / 256
    private val mic = pcm(maxBlocks * 256)
    private val ref = pcm(maxBlocks * 256)
    private val out = pcm(maxBlocks * 256)
    private val micTimes = LongArray(maxBlocks)
    private var blocks = 0

    private val lock = Any()
    private val refw = pcm(maxBlocks * 256 + 16_000 * 2)
    private val refwTimes = StringBuilder()
    private var refwSamples = 0L

    @Volatile var finished = false
        private set

    init {
        prune(root)
        reference.tap = { samples, n, nanos ->
            synchronized(lock) {
                if (!finished) {
                    refwTimes.append("w,").append(refwSamples).append(',').append(nanos).append('\n')
                    for (i in 0 until n) if (refw.remaining() >= 2) put1(refw, samples[i])
                    refwSamples += n
                }
            }
        }
    }

    override fun onBlock(mic: FloatArray, refAligned: FloatArray, out: FloatArray) {
        if (finished) return
        micTimes[blocks] = System.nanoTime()
        put(this.mic, mic)
        put(ref, refAligned)
        put(this.out, out)
        if (++blocks >= maxBlocks) finish()
    }

    private fun pcm(samples: Int) = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
    private fun put(buf: ByteBuffer, v: FloatArray) { for (x in v) put1(buf, x) }
    private fun put1(buf: ByteBuffer, x: Float) {
        buf.putShort((x * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
    }

    /** Writes what was recorded so far (also called when listening stops early). */
    fun finish() {
        synchronized(lock) {
            if (finished) return
            finished = true
        }
        reference.tap = null
        val message = try {
            dir.mkdirs()
            File(dir, "mic.raw").writeBytes(mic.array().copyOf(mic.position()))
            File(dir, "ref.raw").writeBytes(ref.array().copyOf(ref.position()))
            File(dir, "out.raw").writeBytes(out.array().copyOf(out.position()))
            File(dir, "refw.raw").writeBytes(refw.array().copyOf(refw.position()))
            val times = StringBuilder("kind,index,nanos\n")
            for (i in 0 until blocks) times.append("m,").append(i * 256).append(',').append(micTimes[i]).append('\n')
            times.append(refwTimes)
            File(dir, "times.csv").writeText(times.toString())
            "Echo dump saved: ${blocks * 256 / 16} ms in ${dir.absolutePath}"
        } catch (e: Exception) {
            AppLog.e("Voice", "Echo dump failed", e)
            "Echo dump failed: ${e.message}"
        }
        AppLog.i("Voice", message)
    }

    companion object {
        private const val KEEP = 5

        /** Keeps the newest KEEP - 1 dump folders, so with the new one there are at most KEEP. */
        private fun prune(root: File) {
            val old = root.listFiles { f -> f.isDirectory }?.sortedByDescending { it.name } ?: return
            old.drop(KEEP - 1).forEach { it.deleteRecursively() }
            // Files of the old single-dump layout.
            listOf("mic.raw", "ref.raw", "out.raw").forEach { File(root, it).delete() }
        }
    }
}
