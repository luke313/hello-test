package com.example.moodplayer.diag

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-app ring-buffer log, because the user cannot read logcat.
 * Thread-safe; also mirrors every line to logcat for adb users.
 */
object AppLog {
    private const val CAPACITY = 500
    private const val TAG = "MoodPlayer"

    data class Entry(val timeMs: Long, val level: Char, val tag: String, val message: String) {
        fun format(): String = "${timeFormat.get()!!.format(Date(timeMs))} $level/$tag: $message"
    }

    private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    private val buffer = ArrayDeque<Entry>(CAPACITY)
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    fun i(tag: String, message: String) = add('I', tag, message)
    fun w(tag: String, message: String) = add('W', tag, message)
    fun e(tag: String, message: String, t: Throwable? = null) =
        add('E', tag, if (t == null) message else "$message: ${t.javaClass.simpleName}: ${t.message}")

    private fun add(level: Char, tag: String, message: String) {
        when (level) {
            'E' -> Log.e(TAG, "$tag: $message")
            'W' -> Log.w(TAG, "$tag: $message")
            else -> Log.i(TAG, "$tag: $message")
        }
        synchronized(buffer) {
            if (buffer.size >= CAPACITY) buffer.removeFirst()
            buffer.addLast(Entry(System.currentTimeMillis(), level, tag, message))
            _entries.value = buffer.toList()
        }
    }

    fun dump(): String = synchronized(buffer) { buffer.joinToString("\n") { it.format() } }

    fun clear() = synchronized(buffer) {
        buffer.clear()
        _entries.value = emptyList()
    }
}
