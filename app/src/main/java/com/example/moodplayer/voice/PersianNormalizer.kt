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
                'ي', 'ى' -> sb.append('ی') // ي ى -> ی
                'ك' -> sb.append('ک') // ك -> ک
                'ة', 'ۀ' -> sb.append('ه') // ة ۀ -> ه
                'أ', 'إ', 'ٱ' -> sb.append('ا') // أ إ ٱ -> ا
                'ؤ' -> sb.append('و') // ؤ -> و
                in '۰'..'۹' -> sb.append('0' + (ch - '۰')) // ۰-۹
                in '٠'..'٩' -> sb.append('0' + (ch - '٠')) // ٠-٩
                in 'ً'..'ٟ', 'ٰ', 'ـ' -> Unit // diacritics, tatweel
                in '​'..'‏', in '‪'..'‮', in '⁦'..'⁩', '﻿' -> Unit
                '،', '؛', '؟', '٫', '٬' -> sb.append(' ') // ، ؛ ؟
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
