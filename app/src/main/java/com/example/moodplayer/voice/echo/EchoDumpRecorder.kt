package com.example.moodplayer.voice.echo

import com.example.moodplayer.diag.AppLog
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Records a short diagnostic dump of the echo canceller (16 kHz, 16-bit little-endian mono):
 * mic.raw (raw microphone), ref.raw (reference at zero extra delay), out.raw (cleaned).
 * Files stay in the app's private storage (files/aec-dump); they are only readable over adb
 * (`run-as`) and are overwritten by the next recording. Nothing leaves the phone.
 */
class EchoDumpRecorder(private val dir: File, seconds: Int) : EchoCanceller.DebugSink {
    private val maxBlocks = seconds * 16_000 / 256
    private val mic = ByteBuffer.allocate(maxBlocks * 256 * 2).order(ByteOrder.LITTLE_ENDIAN)
    private val ref = ByteBuffer.allocate(maxBlocks * 256 * 2).order(ByteOrder.LITTLE_ENDIAN)
    private val out = ByteBuffer.allocate(maxBlocks * 256 * 2).order(ByteOrder.LITTLE_ENDIAN)
    private var blocks = 0

    @Volatile var finished = false
        private set

    var onFinished: ((String) -> Unit)? = null

    override fun onBlock(mic: FloatArray, refAligned: FloatArray, out: FloatArray) {
        if (finished) return
        put(this.mic, mic)
        put(ref, refAligned)
        put(this.out, out)
        if (++blocks >= maxBlocks) finish()
    }

    private fun put(buf: ByteBuffer, v: FloatArray) {
        for (x in v) buf.putShort((x * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
    }

    /** Writes what was recorded so far (also called when listening stops early). */
    fun finish() {
        if (finished) return
        finished = true
        val message = try {
            dir.mkdirs()
            File(dir, "mic.raw").writeBytes(mic.array().copyOf(mic.position()))
            File(dir, "ref.raw").writeBytes(ref.array().copyOf(ref.position()))
            File(dir, "out.raw").writeBytes(out.array().copyOf(out.position()))
            "Echo dump saved: ${blocks * 256 / 16} ms in ${dir.absolutePath}"
        } catch (e: Exception) {
            AppLog.e("Voice", "Echo dump failed", e)
            "Echo dump failed: ${e.message}"
        }
        AppLog.i("Voice", message)
        onFinished?.invoke(message)
    }
}
