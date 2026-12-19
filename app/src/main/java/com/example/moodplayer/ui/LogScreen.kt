package com.example.moodplayer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.moodplayer.BuildConfig
import com.example.moodplayer.diag.AppLog

@Composable
fun LogScreen(onBack: () -> Unit, onCopied: () -> Unit) {
    val entries by AppLog.entries.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = "گزارش‌ها (${entries.size})", onBack = onBack) {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString("MoodPlayer ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})\n" + AppLog.dump()))
                onCopied()
            }) { Text("کپی همه") }
            TextButton(onClick = AppLog::clear) { Text("پاک کردن") }
        }
        // Log lines are English technical text: show them left-to-right, newest first.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                items(entries.asReversed()) { e ->
                    Text(
                        e.format(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = when (e.level) {
                            'E' -> MaterialTheme.colorScheme.error
                            'W' -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        style = MaterialTheme.typography.bodySmall.contentDirection(),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}
