package com.example.moodplayer.voice

/** Everything the player can be told by voice. [label] is the Persian on-screen feedback. */
enum class VoiceCommand(val label: String) {
    NEXT("آهنگ بعدی"),
    PREVIOUS("آهنگ قبلی"),
    PAUSE("توقف"),
    PLAY("پخش"),
    SHUFFLE_ON("پخش تصادفی روشن"),
    SHUFFLE_OFF("پخش تصادفی خاموش"),
    REPEAT_TOGGLE("تغییر حالت تکرار"),
    VOLUME_UP("صدا بلندتر"),
    VOLUME_DOWN("صدا آرام‌تر"),
}
