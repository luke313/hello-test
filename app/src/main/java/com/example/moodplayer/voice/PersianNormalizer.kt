package com.example.moodplayer.voice

/**
 * Canonical form for matching Persian text (recognizer output and vocabulary phrases).
 *
 * - Arabic letter variants -> Persian (ي ى -> ی, ك -> ک, ة ۀ -> ه, أ إ ٱ -> ا, ؤ -> و)
 * - ZWNJ/ZWJ, bidi marks and tatweel removed (so "آروم‌تر" == "آرومتر")
 * - Arabic diacritics (harakat) removed
 * - Persian and Arabic-Indic digits -> ASCII
 * - Punctuation -> space, whitespace collapsed, lower-cased (for mixed English)
 */
object PersianNormalizer {

    fun normalize(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '\u064A', '\u0649' -> sb.append('\u06CC') // ي ى -> ی
                '\u0643' -> sb.append('\u06A9') // ك -> ک
                '\u0629', '\u06C0' -> sb.append('\u0647') // ة ۀ -> ه
                '\u0623', '\u0625', '\u0671' -> sb.append('\u0627') // أ إ ٱ -> ا
                '\u0624' -> sb.append('\u0648') // ؤ -> و
                in '\u06F0'..'\u06F9' -> sb.append('0' + (ch - '\u06F0')) // ۰-۹
                in '\u0660'..'\u0669' -> sb.append('0' + (ch - '\u0660')) // ٠-٩
                in '\u064B'..'\u065F', '\u0670', '\u0640' -> Unit // diacritics, tatweel
                in '\u200B'..'\u200F', in '\u202A'..'\u202E', in '\u2066'..'\u2069', '\uFEFF' -> Unit
                '\u060C', '\u061B', '\u061F', '\u066B', '\u066C' -> sb.append(' ') // ، ؛ ؟
                else -> sb.append(
                    when {
                        ch.isWhitespace() -> ' '
                        ch == '[' || ch == ']' -> ch // keep "[unk]" recognisable
                        !ch.isLetterOrDigit() -> ' '
                        else -> ch.lowercaseChar()
                    }
                )
            }
        }
        return sb.toString().trim().replace(MULTI_SPACE, " ")
    }

    fun tokens(input: String): List<String> =
        normalize(input).split(' ').filter { it.isNotEmpty() && it != UNK }

    const val UNK = "[unk]"
    private val MULTI_SPACE = Regex(" {2,}")
}
