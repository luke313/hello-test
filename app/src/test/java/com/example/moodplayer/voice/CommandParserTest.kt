package com.example.moodplayer.voice

import com.example.moodplayer.voice.VoiceCommand.NEXT
import com.example.moodplayer.voice.VoiceCommand.PAUSE
import com.example.moodplayer.voice.VoiceCommand.PLAY
import com.example.moodplayer.voice.VoiceCommand.PREVIOUS
import com.example.moodplayer.voice.VoiceCommand.REPEAT_TOGGLE
import com.example.moodplayer.voice.VoiceCommand.SHUFFLE_OFF
import com.example.moodplayer.voice.VoiceCommand.SHUFFLE_ON
import com.example.moodplayer.voice.VoiceCommand.VOLUME_DOWN
import com.example.moodplayer.voice.VoiceCommand.VOLUME_UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserTest {
    private val parser = CommandParser()

    private fun check(expected: VoiceCommand?, vararg inputs: String) {
        for (input in inputs) assertEquals("input: '$input'", expected, parser.parse(input))
    }

    @Test fun next() = check(NEXT, "بعدی", "آهنگ بعدی", "برو بعدی", "بعدی رو بزن", "رد کن", "[unk] بعدی", "بعدي")
    @Test fun previous() = check(PREVIOUS, "قبلی", "آهنگ قبلی", "برگرد", "برگرد عقب", "قبلي")
    @Test fun pause() = check(PAUSE, "توقف", "قطع کن", "قطعش کن", "وایسا", "صبر کن", "مکث", "استپ", "پاز", "بسه", "نگه دار", "قطع كن")
    @Test fun play() = check(PLAY, "پخش", "پخش کن", "پلی", "ادامه", "ادامه بده", "شروع", "بخون")
    @Test fun shuffleOn() = check(SHUFFLE_ON, "شافل", "شافل روشن", "پخش تصادفی", "تصادفی روشن", "درهم")
    @Test fun shuffleOff() = check(SHUFFLE_OFF, "شافل خاموش", "تصادفی خاموش", "بدون شافل", "ترتیبی", "پخش ترتیبی")
    @Test fun repeat() = check(REPEAT_TOGGLE, "تکرار", "تکرار کن", "تکراری")
    @Test fun volumeUp() = check(VOLUME_UP, "بلندتر", "بلند‌تر", "صدا رو زیاد کن", "صدا بیشتر", "صدا بلند", "زیادش کن")
    @Test fun volumeDown() = check(VOLUME_DOWN, "آرومتر", "آروم‌تر", "یواش", "یواش‌تر", "صدا رو کم کن", "کمش کن", "کمتر")

    @Test fun longestPhraseWins() {
        // "پخش" alone is PLAY, but these longer phrases must win.
        check(SHUFFLE_ON, "پخش تصادفی")
        check(SHUFFLE_OFF, "پخش ترتیبی")
        // "شافل" alone is SHUFFLE_ON, but "بدون شافل" / "شافل خاموش" turn it off.
        check(SHUFFLE_OFF, "بدون شافل", "شافل خاموش")
    }

    @Test fun commandsInsideLongerUtterances() {
        check(NEXT, "لطفا آهنگ بعدی", "[unk] [unk] بعدی")
        check(VOLUME_UP, "یه کم صدا رو زیاد کن")
    }

    @Test fun nothingMatches() = check(null, "", "[unk]", "سلام", "hello", "صدا", "آهنگ", "کن")

    @Test fun wakeAlone() {
        val m = parser.parseWake("سیمرغ")
        assertTrue(m.wakeHeard)
        assertNull(m.command)
    }

    @Test fun wakeWithCommand() {
        assertEquals(WakeMatch(true, NEXT), parser.parseWake("سیمرغ بعدی"))
        assertEquals(WakeMatch(true, VOLUME_DOWN), parser.parseWake("[unk] سیمرغ صدا رو کم کن"))
        assertEquals(WakeMatch(true, PAUSE), parser.parseWake("  سيمرغ  توقف "))
    }

    @Test fun commandBeforeWakeIsIgnored() {
        // Only words after the wake phrase count, so music lyrics before it cannot trigger.
        assertEquals(WakeMatch(true, null), parser.parseWake("بعدی سیمرغ"))
    }

    @Test fun noWake() {
        assertFalse(parser.parseWake("بعدی").wakeHeard)
        assertFalse(parser.parseWake("مود").wakeHeard)
        assertFalse(parser.parseWake("پلیر مود").wakeHeard)
    }

    @Test fun everyVocabularyPhraseParsesToItsOwnCommand() {
        for ((cmd, list) in CommandVocabulary.phrases) for (p in list) {
            assertEquals("phrase '$p'", cmd, parser.parse(p))
        }
    }

    @Test fun grammarJsonIsWellFormed() {
        val json = CommandVocabulary.grammarJson(includeWake = true)
        assertTrue(json.startsWith("[\"") && json.endsWith("\"]"))
        assertTrue(json.contains("\"[unk]\""))
        assertTrue(json.contains("\"سیمرغ بعدی\""))
        assertFalse(CommandVocabulary.grammarJson(includeWake = false).contains("سیمرغ"))
    }
}

class DecoyGrammarTest {
    private val commandTokens = CommandVocabulary.phrases.values.flatten()
        .flatMap { PersianNormalizer.tokens(it) }.toSet() + PersianNormalizer.tokens(CommandVocabulary.WAKE_PHRASE)

    @org.junit.Test fun decoysNeverOverlapCommandsOrWakeWord() {
        val clash = CommandVocabulary.DECOY_WORDS.map { PersianNormalizer.normalize(it) }.filter { it in commandTokens }
        org.junit.Assert.assertTrue("decoys that are command words: $clash", clash.isEmpty())
    }

    @org.junit.Test fun decoysAreInBothGrammars() {
        val wakeGrammar = CommandVocabulary.grammarJson(includeWake = true)
        val pttGrammar = CommandVocabulary.grammarJson(includeWake = false)
        for (d in listOf("سیم", "مرغ", "سیما")) {
            org.junit.Assert.assertTrue(wakeGrammar.contains("\"$d\""))
            org.junit.Assert.assertTrue(pttGrammar.contains("\"$d\""))
        }
        val verify = CommandVocabulary.wakeVerifyGrammarJson()
        org.junit.Assert.assertTrue(verify.contains("\"${CommandVocabulary.WAKE_PHRASE}\""))
        org.junit.Assert.assertFalse("verify grammar must not contain commands", verify.contains("\"بعدی\""))
    }

    @org.junit.Test fun decoysDoNotBreakCommandParsing() {
        val parser = CommandParser()
        org.junit.Assert.assertEquals(WakeMatch(true, VoiceCommand.NEXT), parser.parseWake("مرغ سیم سیمرغ بعدی"))
        org.junit.Assert.assertEquals(WakeMatch(false, null), parser.parseWake("سیم مرغ سیما"))
    }

    @org.junit.Test fun confidenceOfUsesTheWordItself() {
        val r = Recognition(
            "او سیمرغ بعدی", 0.5f,
            listOf(RecognizedWord("او", 0.2f), RecognizedWord("سیمرغ", 0.95f), RecognizedWord("بعدی", 0.4f)),
        )
        org.junit.Assert.assertEquals(0.95f, r.confidenceOf("سیمرغ"), 1e-6f)
        org.junit.Assert.assertEquals(0f, r.confidenceOf("مرغ"), 1e-6f)
    }
}
