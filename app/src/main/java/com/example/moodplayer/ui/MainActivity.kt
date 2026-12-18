package com.example.moodplayer.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.moodplayer.diag.AppLog

private enum class Screen { LIBRARY, NOW_PLAYING, SETTINGS, LOGS }

/** What to do once RECORD_AUDIO is granted. */
private enum class MicAction { PUSH_TO_TALK, START_WAKE }

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MoodPlayerTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) { AppRoot(vm) }
                }
            }
        }
    }
}

private fun Context.granted(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private val audioPermission =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
private fun AppRoot(vm: MainViewModel) {
    val context = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.LIBRARY) }
    var audioGranted by remember { mutableStateOf(context.granted(audioPermission)) }
    var askedAudio by rememberSaveable { mutableStateOf(false) }

    // --- library permission (+ notifications on Android 13+) ---
    val audioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        AppLog.i("Permission", "Result: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" })
        askedAudio = true
        audioGranted = context.granted(audioPermission)
        if (audioGranted) vm.onAudioPermissionGranted()
    }
    LifecycleResumeEffect(Unit) {
        audioGranted = context.granted(audioPermission)
        if (audioGranted) vm.onAudioPermissionGranted()
        onPauseOrDispose { }
    }

    // --- wake word: auto-start whenever the UI is visible and the mode is on ---
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.settings.collect { vm.autoStartWakeWordIfEnabled(context.granted(Manifest.permission.RECORD_AUDIO)) }
        }
    }

    // --- microphone permission, asked on first mic use with a rationale ---
    var micRationaleFor by remember { mutableStateOf<MicAction?>(null) }
    var pendingMic by remember { mutableStateOf<MicAction?>(null) }
    var micDenied by remember { mutableStateOf(false) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        AppLog.i("Permission", "RECORD_AUDIO=$ok")
        val action = pendingMic
        pendingMic = null
        if (ok) {
            when (action) {
                MicAction.PUSH_TO_TALK -> vm.onMicPressed()
                MicAction.START_WAKE -> vm.enableWakeWord()
                null -> Unit
            }
        } else {
            micDenied = true
        }
    }
    fun withMic(action: MicAction) {
        if (context.granted(Manifest.permission.RECORD_AUDIO)) {
            when (action) {
                MicAction.PUSH_TO_TALK -> vm.onMicPressed()
                MicAction.START_WAKE -> vm.enableWakeWord()
            }
        } else {
            micRationaleFor = action
        }
    }

    // --- haptic feedback for voice commands ---
    val view = LocalView.current
    LaunchedEffect(Unit) {
        vm.voiceFeedback.collect { success ->
            val c = if (Build.VERSION.SDK_INT >= 30) {
                if (success) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT
            } else {
                if (success) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.LONG_PRESS
            }
            view.performHapticFeedback(c)
        }
    }

    BackHandler(enabled = screen != Screen.LIBRARY) {
        screen = if (screen == Screen.LOGS) Screen.SETTINGS else Screen.LIBRARY
    }

    if (!audioGranted) {
        PermissionScreen(
            denied = askedAudio,
            onRequest = {
                val perms = buildList {
                    add(audioPermission)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }
                audioLauncher.launch(perms.toTypedArray())
            },
            onOpenSettings = { context.openAppSettings() },
        )
    } else {
        val onMic = { withMic(MicAction.PUSH_TO_TALK) }
        when (screen) {
            Screen.LIBRARY -> LibraryScreen(
                vm,
                onOpenNowPlaying = { screen = Screen.NOW_PLAYING },
                onOpenSettings = { screen = Screen.SETTINGS },
                onOpenLogs = { screen = Screen.LOGS },
                onMic = onMic,
                onWakeToggle = { on -> if (on) withMic(MicAction.START_WAKE) else vm.disableWakeWord() },
            )
            Screen.NOW_PLAYING -> NowPlayingScreen(vm, onBack = { screen = Screen.LIBRARY }, onMic = onMic)
            Screen.SETTINGS -> SettingsScreen(
                vm,
                onBack = { screen = Screen.LIBRARY },
                onOpenLogs = { screen = Screen.LOGS },
                onStartWake = { withMic(MicAction.START_WAKE) },
            )
            Screen.LOGS -> LogScreen(
                onBack = { screen = Screen.SETTINGS },
                onCopied = { Toast.makeText(context, "گزارش‌ها کپی شد", Toast.LENGTH_SHORT).show() },
            )
        }
    }

    micRationaleFor?.let { action ->
        AlertDialog(
            onDismissRequest = { micRationaleFor = null },
            title = { Text("دسترسی به میکروفون") },
            text = {
                Text(
                    "برای فرمان صوتی، مود پلیر صدای شما را از میکروفون می‌شنود. تشخیص گفتار کاملاً روی خود گوشی " +
                        "انجام می‌شود و هیچ صدایی ضبط یا به اینترنت فرستاده نمی‌شود."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    micRationaleFor = null
                    pendingMic = action
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text("ادامه") }
            },
            dismissButton = { TextButton(onClick = { micRationaleFor = null }) { Text("بعداً") } },
        )
    }

    if (micDenied) {
        AlertDialog(
            onDismissRequest = { micDenied = false },
            title = { Text("میکروفون در دسترس نیست") },
            text = { Text("بدون اجازهٔ میکروفون فرمان صوتی کار نمی‌کند. می‌توانید از تنظیمات برنامه اجازه را بدهید.") },
            confirmButton = {
                TextButton(onClick = { micDenied = false; context.openAppSettings() }) { Text("تنظیمات برنامه") }
            },
            dismissButton = { TextButton(onClick = { micDenied = false }) { Text("بستن") } },
        )
    }

    CrashDialog(vm)
}

@Composable
private fun PermissionScreen(denied: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("مود پلیر", style = MaterialTheme.typography.headlineMedium)
        Text(
            if (!denied) "برای نمایش و پخش آهنگ‌های روی گوشی، مود پلیر به دسترسی «موسیقی و صدا» نیاز دارد. " +
                "فایل‌ها فقط روی گوشی خوانده می‌شوند و جایی فرستاده نمی‌شوند."
            else "دسترسی به فایل‌های صوتی داده نشد. بدون آن نمی‌توانیم آهنگ‌های شما را پیدا کنیم. " +
                "اگر دکمهٔ «اجازه دادن» کاری نمی‌کند، از تنظیمات برنامه بخش «مجوزها» را باز کنید.",
            textAlign = TextAlign.Center,
        )
        Button(onClick = onRequest, modifier = Modifier.fillMaxWidth()) { Text(if (denied) "تلاش دوباره" else "اجازه دادن") }
        if (denied) {
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) { Text("باز کردن تنظیمات برنامه") }
        }
    }
}

@Composable
private fun CrashDialog(vm: MainViewModel) {
    val report by vm.crashReport.collectAsStateWithLifecycle()
    val text = report ?: return
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = vm::clearCrash,
        title = { Text("برنامه دفعهٔ قبل بسته شد (کرش)") },
        text = {
            Column {
                Text("لطفاً این گزارش را کپی کنید و برای توسعه‌دهنده بفرستید.")
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(text))
                Toast.makeText(context, "گزارش کرش کپی شد", Toast.LENGTH_SHORT).show()
            }) { Text("کپی") }
        },
        dismissButton = { TextButton(onClick = vm::clearCrash) { Text("بستن") } },
    )
}

private fun Context.openAppSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}
