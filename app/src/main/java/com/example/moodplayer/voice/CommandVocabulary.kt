package com.example.moodplayer.voice

/**
 * THE place to tune voice commands after testing on the phone.
 *
 * Rules:
 * - Every word must exist in the Vosk model vocabulary, spelled exactly as in the model
 *   (Persian ی/ک; the model has no words.txt, its word list lives in graph/Gr.fst).
 *   `VocabularyModelTest` fails the CI build if a word is missing; missing words are
 *   silently ignored by Vosk at runtime, so do not skip that test.
 * - Phrases are matched after [PersianNormalizer.normalize]; when several phrases match,
 *   the longest one wins (so "پخش تصادفی" beats "پخش").
 * - Fewer, acoustically distinct phrases give better accuracy than many similar ones.
 */
object CommandVocabulary {

    /**
     * Wake phrase for hands-free mode: the app name. Both words are in the model and "پلیر" is
     * rare in Persian lyrics, which keeps false triggers from the music itself low.
     */
    const val WAKE_PHRASE = "مود پلیر"

    val phrases: Map<VoiceCommand, List<String>> = linkedMapOf(
        VoiceCommand.NEXT to listOf(
            "بعدی", "آهنگ بعدی", "برو بعدی", "بعدی رو بزن", "رد کن", "رد کن بره",
        ),
        VoiceCommand.PREVIOUS to listOf(
            "قبلی", "آهنگ قبلی", "برو قبلی", "برگرد", "برگرد عقب", "قبلی رو بزن",
        ),
        VoiceCommand.PAUSE to listOf(
            "توقف", "قطع کن", "قطعش کن", "وایسا", "صبر کن", "مکث", "استپ", "استوپ", "پاز", "بسه",
            "نگه دار",
        ),
        VoiceCommand.PLAY to listOf(
            "پخش", "پخش کن", "پلی", "پلی کن", "ادامه", "ادامه بده", "شروع", "شروع کن", "بخون",
        ),
        VoiceCommand.SHUFFLE_ON to listOf(
            "شافل", "شافل روشن", "شافل کن", "پخش تصادفی", "تصادفی", "تصادفی روشن", "درهم",
        ),
        VoiceCommand.SHUFFLE_OFF to listOf(
            "شافل خاموش", "تصادفی خاموش", "بدون شافل", "ترتیبی", "پخش ترتیبی",
        ),
        VoiceCommand.REPEAT_TOGGLE to listOf(
            "تکرار", "تکرار کن", "تکراری",
        ),
        VoiceCommand.VOLUME_UP to listOf(
            "بلندتر", "صدا بلند", "صدا رو بلند کن", "صدا زیاد", "صدا رو زیاد کن", "صدا بیشتر",
            "بلند کن", "زیادش کن",
        ),
        VoiceCommand.VOLUME_DOWN to listOf(
            "آرومتر", "آرامتر", "یواشتر", "یواش", "صدا کم", "صدا رو کم کن", "صدا کمتر", "کمش کن",
            "کمتر",
        ),
    )

    /** Phrases given to the recognizer as a closed grammar (plus "[unk]"). */
    fun grammarPhrases(includeWake: Boolean): List<String> {
        val commands = phrases.values.flatten()
        if (!includeWake) return commands
        // The wake phrase alone, and wake + command in one breath.
        return listOf(WAKE_PHRASE) + commands.map { "$WAKE_PHRASE $it" } + commands
    }

    /** JSON array accepted by `org.vosk.Recognizer(model, rate, grammar)`. */
    fun grammarJson(includeWake: Boolean): String =
        (grammarPhrases(includeWake) + PersianNormalizer.UNK)
            .distinct()
            .joinToString(prefix = "[", postfix = "]", separator = ",") { "\"" + escape(it) + "\"" }

    /** Every distinct word used anywhere in the grammar (model spelling, not normalized). */
    fun allWords(): Set<String> =
        (phrases.values.flatten() + WAKE_PHRASE).flatMap { it.split(' ') }.filter { it.isNotBlank() }.toSet()

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
