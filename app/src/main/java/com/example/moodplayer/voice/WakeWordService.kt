package com.example.moodplayer.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.moodplayer.MoodPlayerApp
import com.example.moodplayer.diag.AppLog
import com.example.moodplayer.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Foreground service of type "microphone" that keeps wake-word listening alive while the app is
 * in the background.
 *
 * Android 14 rule: a microphone foreground service may only be STARTED while the app is visible,
 * so [start] is called only from the UI. Once started it may keep running with the screen off
 * (subject to OEM battery policies such as MIUI's).
 */
class WakeWordService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            AppLog.i(TAG, "Stop requested from notification: turning wake-word mode off")
            // An explicit stop means "off": otherwise opening the app would auto-start it again.
            val settings = (application as MoodPlayerApp).graph.settings
            scope.launch {
                settings.setVoiceMode(com.example.moodplayer.data.VoiceMode.PUSH_TO_TALK)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
            )
        } catch (e: Exception) {
            // Typically: started while the app was not visible (Android 14), or mic permission missing.
            AppLog.e(TAG, "Could not start microphone foreground service", e)
            stopSelf()
            return START_NOT_STICKY
        }
        _running.value = true
        val voice = (application as MoodPlayerApp).graph.voice
        scope.launch {
            if (!voice.startWakeWord()) {
                AppLog.w(TAG, "Wake-word listening failed to start; stopping service")
                stopSelf()
            }
        }
        // Not sticky: the system may not restart a mic service from the background anyway.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        (application as MoodPlayerApp).graph.voice.stop()
        _running.value = false
        scope.cancel()
        AppLog.i(TAG, "Wake-word service stopped")
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "گوش دادن صوتی", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("مود پلیر گوش می‌دهد")
            .setContentText("بگویید «${CommandVocabulary.WAKE_PHRASE}» و بعد دستور")
            .setContentIntent(open)
            .addAction(0, "توقف", stop)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "WakeService"
        private const val CHANNEL_ID = "wake_word"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "com.example.moodplayer.STOP_WAKE"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        /** Must be called while an activity of the app is visible (Android 14 mic FGS rule). */
        fun start(context: Context) {
            AppLog.i(TAG, "Starting wake-word service")
            ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }
    }
}
