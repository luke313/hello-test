package com.example.moodplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.moodplayer.data.LibrarySort
import com.example.moodplayer.data.VoiceMode
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import com.example.moodplayer.voice.CommandVocabulary

@Composable
fun LibraryScreen(
    vm: MainViewModel,
    onOpenNowPlaying: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
    onMic: () -> Unit,
    onWakeToggle: (Boolean) -> Unit,
) {
    val tracks by vm.filtered.collectAsStateWithLifecycle()
    val all by vm.tracks.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val scannedOnce by vm.scannedOnce.collectAsStateWithLifecycle()
    val player by vm.player.collectAsStateWithLifecycle()
    val voice by vm.voice.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val wakeRunning by vm.wakeServiceRunning.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = "مود پلیر", onBack = null) {
            IconButton(onClick = vm::refresh) { Icon(Icons.Filled.Refresh, contentDescription = "تازه‌سازی") }
            IconButton(onClick = onOpenLogs) { Icon(Icons.AutoMirrored.Filled.List, contentDescription = "گزارش‌ها") }
            IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, contentDescription = "تنظیمات") }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { vm.query.value = it },
            singleLine = true,
            placeholder = { Text("جستجوی آهنگ یا خواننده") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { vm.query.value = "" }) { Icon(Icons.Filled.Clear, contentDescription = "پاک کردن") }
                }
            },
            textStyle = MaterialTheme.typography.bodyLarge.contentDirection(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (query.isEmpty()) "${all.size} آهنگ" else "${tracks.size} از ${all.size} آهنگ",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            FilterChip(
                selected = settings.librarySort == LibrarySort.TITLE,
                onClick = { vm.setLibrarySort(LibrarySort.TITLE) },
                label = { Text("الفبایی") },
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = settings.librarySort == LibrarySort.DATE_ADDED,
                onClick = { vm.setLibrarySort(LibrarySort.DATE_ADDED) },
                label = { Text("جدیدترین") },
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tracks.isEmpty() && scannedOnce && !scanning) {
                Text(
                    if (all.isEmpty()) "هیچ آهنگی روی گوشی پیدا نشد.\nفایل‌های صوتی را در پوشهٔ Music بگذارید و تازه‌سازی را بزنید."
                    else "نتیجه‌ای پیدا نشد",
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(tracks, key = { it.id }) { track ->
                        TrackRow(track, isCurrent = track.mediaId == player.mediaId, onClick = { vm.play(track) })
                    }
                }
            }
        }
        HorizontalDivider()
        WakeWordToggle(
            enabled = settings.voiceMode == VoiceMode.WAKE_WORD,
            listening = wakeRunning,
            onToggle = onWakeToggle,
        )
        VoiceStatusLine(voice)
        MiniPlayer(
            state = player,
            voice = voice,
            onOpen = onOpenNowPlaying,
            onPlayPause = vm::playPause,
            onNext = vm::next,
            onMic = onMic,
        )
    }
}

/** Hands-free switch: "say the wake phrase, then a command", also with the screen locked. */
@Composable
private fun WakeWordToggle(enabled: Boolean, listening: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("بیدارباش «${CommandVocabulary.WAKE_PHRASE}»", style = MaterialTheme.typography.bodyMedium)
            Text(
                when {
                    enabled && listening -> "در حال گوش دادن؛ حتی با صفحهٔ قفل"
                    enabled -> "در حال راه‌اندازی…"
                    else -> "خاموش"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled && listening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = onToggle)
    }
}
