package com.example.moodplayer.diag

import android.content.Context
import android.os.Build
import com.example.moodplayer.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Saves uncaught exceptions to a file so the next launch can show them with a "copy" button.
 */
object CrashHandler {
    private const val FILE_NAME = "last_crash.txt"

    fun install(context: Context) {
        val file = File(context.filesDir, FILE_NAME)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val report = buildString {
                    appendLine("MoodPlayer ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})")
                    appendLine("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Thread: ${thread.name}")
                    appendLine()
                    appendLine(sw.toString())
                    appendLine("---- last log lines ----")
                    appendLine(AppLog.dump().lines().takeLast(60).joinToString("\n"))
                }
                file.writeText(report)
            } catch (_: Throwable) {
                // Never throw from the crash handler.
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Returns the saved crash report, if any. */
    fun read(context: Context): String? =
        File(context.filesDir, FILE_NAME).takeIf { it.exists() }?.readText()

    fun clear(context: Context) {
        File(context.filesDir, FILE_NAME).delete()
    }
}
