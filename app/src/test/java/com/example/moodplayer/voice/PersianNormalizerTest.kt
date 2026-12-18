package com.example.moodplayer.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class PersianNormalizerTest {
    private fun n(s: String) = PersianNormalizer.normalize(s)

    @Test fun arabicYehAndKafBecomePersian() {
        assertEquals("یک", n("يك"))
        assertEquals("بعدی", n("بعدي"))
        assertEquals("کن", n("كن"))
        assertEquals("موسیقی", n("موسيقى"))
    }

    @Test fun zwnjAndBidiMarksAreRemoved() {
        assertEquals("آرومتر", n("آروم‌تر"))
        assertEquals("آرومتر", n("آروم‏تر"))
        assertEquals("بیصدا", n("بی‌صدا"))
        assertEquals("بعدی", n("‫بعدی‬"))
    }

    @Test fun diacriticsAndTatweelAreRemoved() {
        assertEquals("بعدی", n("بَعْدی"))
        assertEquals("تکرار", n("تکـــرار"))
        assertEquals("اهنگ", n("اَهَنگ"))
    }

    @Test fun digitsBecomeAscii() {
        assertEquals("123", n("۱۲۳"))
        assertEquals("456", n("٤٥٦"))
        assertEquals("track 7", n("Track ۷"))
    }

    @Test fun otherArabicForms() {
        assertEquals("خانه", n("خانة"))
        assertEquals("خانه", n("خانۀ"))
        assertEquals("اسم", n("إسم"))
    }

    @Test fun whitespaceAndPunctuationCollapse() {
        assertEquals("صدا رو کم کن", n("  صدا،  رو\tکم   کن؟ "))
        assertEquals("next song", n("NEXT, song!"))
    }

    @Test fun tokensDropUnk() {
        assertEquals(listOf("بعدی"), PersianNormalizer.tokens("[unk] بعدی [unk]"))
        assertEquals(emptyList<String>(), PersianNormalizer.tokens("[unk]"))
        assertEquals(emptyList<String>(), PersianNormalizer.tokens(""))
    }
}
