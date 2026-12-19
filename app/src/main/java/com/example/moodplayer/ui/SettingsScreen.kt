package com.example.moodplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.moodplayer.BuildConfig
import com.example.moodplayer.data.MicSource
import com.example.moodplayer.data.VoiceMode
import com.example.moodplayer.voice.CommandVocabulary
import com.example.moodplayer.voice.ModelStatus

@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit, onOpenLogs: () -> Unit, onStartWake: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val model by vm.modelStatus.collectAsStateWithLifecycle()
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val wakeRunning by vm.wakeServiceRunning.collectAsStateWithLifecycle()
    val echo by vm.echoStats.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = "تنظیمات", onBack = onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Section("حالت فرمان صوتی")
            Choice("فشار برای صحبت (پیشنهادی)", settings.voiceMode == VoiceMode.PUSH_TO_TALK) {
                vm.setVoiceMode(VoiceMode.PUSH_TO_TALK)
            }
            Choice("کلمهٔ بیدارباش + فرمان (آزمایشی)", settings.voiceMode == VoiceMode.WAKE_WORD) {
                vm.setVoiceMode(VoiceMode.WAKE_WORD)
            }
            if (settings.voiceMode == VoiceMode.WAKE_WORD) {
                Hint(
                    "بگویید «${CommandVocabulary.WAKE_PHRASE}»، صدای موزیک کم می‌شود، سپس ظرف ۳ ثانیه دستور را بگویید " +
                        "(یا هر دو را پشت سر هم: «${CommandVocabulary.WAKE_PHRASE} بعدی»)."
                )
                Hint(
                    "محدودیت اندروید ۱۴: گوش دادن فقط وقتی شروع می‌شود که برنامه روی صفحه باز است. بعد از شروع، " +
                        "با خاموش شدن صفحه هم ادامه می‌دهد؛ اما MIUI ممکن است آن را ببندد (راهنما را در README ببینید). " +
                        "اگر نوتیفیکیشن «مود پلیر گوش می‌دهد» دیده نمی‌شود، یعنی دیگر گوش نمی‌دهد."
                )
                if (wakeRunning) {
                    OutlinedButton(onClick = vm::stopWakeService, modifier = Modifier.fillMaxWidth()) { Text("توقف گوش دادن") }
                } else {
                    Button(onClick = onStartWake, modifier = Modifier.fillMaxWidth()) { Text("شروع گوش دادن") }
                }
            }

            Section("دقت تشخیص")
            var conf by remember(settings.minConfidence) { mutableFloatStateOf(settings.minConfidence) }
            Text("حداقل اطمینان برای اجرای دستور: ${(conf * 100).toInt()}٪")
            Slider(
                value = conf,
                onValueChange = { conf = it },
                onValueChangeFinished = { vm.setMinConfidence(conf) },
                valueRange = 0.3f..0.95f,
            )
            Hint("اگر دستورها زیاد اشتباه اجرا می‌شوند بیشترش کنید؛ اگر دستورهای درست رد می‌شوند کمترش کنید.")

            Section("میکروفون")
            Choice("VOICE_RECOGNITION (پیش‌فرض)", settings.micSource == MicSource.VOICE_RECOGNITION) {
                vm.setMicSource(MicSource.VOICE_RECOGNITION)
            }
            Choice("VOICE_COMMUNICATION (حذف اکوی قوی‌تر در بعضی گوشی‌ها)", settings.micSource == MicSource.VOICE_COMMUNICATION) {
                vm.setMicSource(MicSource.VOICE_COMMUNICATION)
            }
            Choice(
                "UNPROCESSED (صدای خام، بدون پردازش گوشی)" + if (vm.unprocessedSupported) "" else " — گوشی پشتیبانی رسمی اعلام نکرده",
                settings.micSource == MicSource.UNPROCESSED,
            ) { vm.setMicSource(MicSource.UNPROCESSED) }
            Choice("MIC (میکروفون عمومی)", settings.micSource == MicSource.MIC) {
                vm.setMicSource(MicSource.MIC)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("حذف صدای موزیک از میکروفون (نرم‌افزاری)", Modifier.weight(1f))
                Switch(checked = settings.musicEchoCanceller, onCheckedChange = vm::setMusicEchoCanceller)
            }
            Hint("صدای آهنگی که خود برنامه پخش می‌کند از صدای میکروفون کم می‌شود تا فرمان شما بهتر شنیده شود. چند ثانیه بعد از شروع آهنگ به حداکثر دقت می‌رسد. وقتی روشن است، حذف اکوی سخت‌افزاری گوشی خودکار خاموش می‌شود.")
            if (settings.musicEchoCanceller) {
                var dumpMessage by remember { mutableStateOf<String?>(null) }
                OutlinedButton(
                    onClick = {
                        dumpMessage = if (vm.recordEchoDump()) {
                            "در حال ضبط ${MainViewModel.DUMP_SECONDS} ثانیه… در این مدت آهنگ پخش شود و چند فرمان بگویید."
                        } else {
                            "اول گوش دادن را روشن کنید (بیدارباش یا دکمهٔ میکروفون)، بعد دوباره بزنید."
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("ضبط ۲۰ ثانیه برای عیب‌یابی حذف صدا") }
                dumpMessage?.let { Hint(it) }
                Hint("فایل فقط روی خود گوشی ذخیره می‌شود و فقط با کابل و حالت برنامه‌نویس قابل برداشتن است.")
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("حذف اکو و نویز سخت‌افزاری گوشی (در صورت پشتیبانی)", Modifier.weight(1f))
                Switch(checked = settings.echoCanceler, onCheckedChange = vm::setEchoCanceler)
            }
            Hint("تغییر میکروفون از دفعهٔ بعدی که شنیدن شروع شود اعمال می‌شود.")

            Section("اطلاعات")
            Info("نسخه", "${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})")
            Info(
                "مدل صوتی",
                when (val m = model) {
                    ModelStatus.NotLoaded -> "بارگذاری نشده"
                    ModelStatus.Loading -> "در حال بارگذاری…"
                    is ModelStatus.Ready -> "آماده (${m.loadMs} میلی‌ثانیه)"
                    is ModelStatus.Failed -> "خطا: ${m.reason}"
                },
            )
            Info("تعداد آهنگ‌ها", tracks.size.toString())
            Info("منبع میکروفون", settings.micSource.name)
            Info("حذف اکو (AEC) در دسترس", if (vm.echoCancelerAvailable) "بله" else "خیر")
            Info("کاهش نویز در دسترس", if (vm.noiseSuppressorAvailable) "بله" else "خیر")
            Info("حالت بیدارباش", if (wakeRunning) "در حال گوش دادن" else "خاموش")
            Info(
                "حذف صدای موزیک",
                when {
                    echo == null -> "غیرفعال (در حال گوش دادن نیست)"
                    !echo!!.musicActive -> "منتظر پخش موزیک"
                    !echo!!.cancelling -> "در حال تنظیم…"
                    else -> "فعال، تأخیر ${echo!!.delayMs} ms، کاهش ${echo!!.erleDb.toInt()} dB"
                },
            )

            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onOpenLogs, modifier = Modifier.fillMaxWidth()) { Text("نمایش گزارش‌ها (لاگ)") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(12.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
}

@Composable
private fun Choice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onSelect, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Info(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium.contentDirection())
    }
}
