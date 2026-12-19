package com.example.moodplayer.voice

/** Result of looking for the wake phrase in an utterance. */
data class WakeMatch(
    val wakeHeard: Boolean,
    /** Command spoken in the same utterance after the wake phrase, if any. */
    val command: VoiceCommand?,
)

/**
 * Maps recognizer text to a [VoiceCommand]. Pure Kotlin, unit-tested.
 * A phrase matches when its normalized tokens appear contiguously in the utterance;
 * the longest matching phrase wins.
 */
class CommandParser(
    phrases: Map<VoiceCommand, List<String>> = CommandVocabulary.phrases,
    wakePhrase: String = CommandVocabulary.WAKE_PHRASE,
) {
    private data class Entry(val command: VoiceCommand, val tokens: List<String>)

    private val entries: List<Entry> = phrases
        .flatMap { (cmd, list) -> list.map { Entry(cmd, PersianNormalizer.tokens(it)) } }
        .filter { it.tokens.isNotEmpty() }
        .sortedByDescending { e -> e.tokens.size * 1000 + e.tokens.sumOf { it.length } }

    private val wakeTokens = PersianNormalizer.tokens(wakePhrase)

    fun parse(text: String): VoiceCommand? = parseTokens(PersianNormalizer.tokens(text))

    fun parseWake(text: String): WakeMatch {
        val tokens = PersianNormalizer.tokens(text)
        val at = indexOf(tokens, wakeTokens)
        if (at < 0) return WakeMatch(false, null)
        val after = tokens.subList(at + wakeTokens.size, tokens.size)
        return WakeMatch(true, parseTokens(after))
    }

    private fun parseTokens(tokens: List<String>): VoiceCommand? {
        if (tokens.isEmpty()) return null
        return entries.firstOrNull { indexOf(tokens, it.tokens) >= 0 }?.command
    }

    private fun indexOf(haystack: List<String>, needle: List<String>): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        for (i in 0..haystack.size - needle.size) {
            var ok = true
            for (j in needle.indices) if (haystack[i + j] != needle[j]) { ok = false; break }
            if (ok) return i
        }
        return -1
    }
}
