package com.example.moodplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player

@Composable
fun NowPlayingScreen(vm: MainViewModel, onBack: () -> Unit, onMic: () -> Unit) {
    val player by vm.player.collectAsStateWithLifecycle()
    val position by vm.position.collectAsStateWithLifecycle()
    val voice by vm.voice.collectAsStateWithLifecycle()
    val track = vm.trackFor(player.mediaId)

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        ScreenHeader(title = "در حال پخش", onBack = onBack)

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = min(maxWidth, maxHeight) * 0.85f
            Artwork(track?.uri ?: player.trackUri, size = side)
        }

        Text(
            player.title ?: "آهنگی انتخاب نشده",
            style = MaterialTheme.typography.headlineSmall.contentDirection(),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        )
        Text(
            player.artist ?: "هنرمند ناشناس",
            style = MaterialTheme.typography.bodyLarge.contentDirection(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
        )

        // Timeline and transport controls keep left-to-right order, as is conventional in RTL UIs.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            var dragging by remember { mutableStateOf<Float?>(null) }
            val duration = player.durationMs.coerceAtLeast(1)
            val fraction = dragging ?: (position.toFloat() / duration).coerceIn(0f, 1f)
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                Slider(
                    value = fraction,
                    onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        dragging?.let { vm.seekTo((it * duration).toLong()) }
                        dragging = null
                    },
                    enabled = player.durationMs > 0,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime((fraction * player.durationMs).toLong()), style = MaterialTheme.typography.labelMedium)
                    Text(formatTime(player.durationMs), style = MaterialTheme.typography.labelMedium)
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = vm::toggleShuffle) {
                    Icon(
                        AppIcons.Shuffle,
                        contentDescription = if (player.shuffle) "پخش تصادفی: روشن" else "پخش تصادفی: خاموش",
                        tint = if (player.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                }
                IconButton(onClick = vm::previous, enabled = player.queueSize > 0) {
                    Icon(AppIcons.SkipPrevious, contentDescription = "قبلی", modifier = Modifier.size(36.dp))
                }
                FilledIconButton(onClick = vm::playPause, enabled = player.queueSize > 0, modifier = Modifier.size(72.dp)) {
                    Icon(
                        if (player.isPlaying) AppIcons.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (player.isPlaying) "توقف" else "پخش",
                        modifier = Modifier.size(40.dp),
                    )
                }
                IconButton(onClick = vm::next, enabled = player.queueSize > 0) {
                    Icon(AppIcons.SkipNext, contentDescription = "بعدی", modifier = Modifier.size(36.dp))
                }
                IconButton(onClick = vm::cycleRepeat) {
                    val (icon, desc) = when (player.repeatMode) {
                        Player.REPEAT_MODE_ONE -> AppIcons.RepeatOne to "تکرار: همین آهنگ"
                        Player.REPEAT_MODE_ALL -> AppIcons.Repeat to "تکرار: همه"
                        else -> AppIcons.Repeat to "تکرار: خاموش"
                    }
                    Icon(
                        icon,
                        contentDescription = desc,
                        tint = if (player.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                }
            }
        }

        VoiceStatusLine(voice)
        Spacer(Modifier.height(8.dp))
        MicButton(voice, large = true, onClick = onMic)
        Spacer(Modifier.height(24.dp))
    }
}
