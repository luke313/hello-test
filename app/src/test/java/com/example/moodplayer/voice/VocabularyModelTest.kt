package com.example.moodplayer.voice

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream

/**
 * Fails when a grammar word is not in the Vosk model vocabulary (Vosk would silently drop it).
 *
 * vosk-model-small-fa-0.42 has no graph/words.txt; its word list is the output symbol table
 * embedded in graph/Gr.fst (OpenFST binary format), so we read it from there.
 * CI sets REQUIRE_VOSK_MODEL=1 after installing the model, which makes a missing model a failure;
 * on a machine without the model the test is skipped.
 */
class VocabularyModelTest {

    private val modelDir = File("src/main/assets/model-fa")

    @Test fun everyGrammarWordIsInTheModelVocabulary() {
        val vocab = loadVocabulary()
        assumeTrue("Vosk model not installed; skipping", vocab != null)
        vocab!!
        assertTrue("Vocabulary suspiciously small: ${vocab.size}", vocab.size > 1000)

        val missing = CommandVocabulary.allWords().filterNot { it in vocab }
        if (missing.isNotEmpty()) {
            fail(
                "These grammar words are NOT in the Vosk model vocabulary and would be ignored: " +
                    missing.joinToString(", ") + ". Edit CommandVocabulary.kt."
            )
        }
        assertTrue("[unk] must be supported by the model", PersianNormalizer.UNK in vocab)
    }

    private fun loadVocabulary(): Set<String>? {
        File(modelDir, "graph/words.txt").takeIf { it.exists() }?.let { f ->
            return f.readLines().mapNotNull { it.substringBefore(' ').takeIf(String::isNotBlank) }.toSet()
        }
        val fst = File(modelDir, "graph/Gr.fst").takeIf { it.exists() }
            ?: File(modelDir, "graph/HCLG.fst").takeIf { it.exists() }
        if (fst == null) {
            if (System.getenv("REQUIRE_VOSK_MODEL") == "1") {
                fail("REQUIRE_VOSK_MODEL=1 but no model vocabulary found under ${modelDir.absolutePath}")
            }
            return null
        }
        return BufferedInputStream(fst.inputStream(), 1 shl 16).use { FstSymbols.readOutputSymbols(it) }
    }
}

/** Minimal reader for the symbol tables in an OpenFST binary header (little-endian). */
internal object FstSymbols {
    private const val FST_MAGIC = 2125659606
    private const val SYMTAB_MAGIC = 2125658996
    private const val HAS_ISYMBOLS = 1
    private const val HAS_OSYMBOLS = 2

    fun readOutputSymbols(input: InputStream): Set<String> {
        val r = LeReader(DataInputStream(input))
        check(r.int() == FST_MAGIC) { "Not an OpenFST file" }
        r.string() // fst type
        r.string() // arc type
        r.int() // version
        val flags = r.int()
        r.long(); r.long(); r.long(); r.long() // properties, start, numstates, numarcs
        check(flags and HAS_OSYMBOLS != 0) { "FST has no output symbol table (flags=$flags)" }
        if (flags and HAS_ISYMBOLS != 0) readTable(r, keep = false)
        return readTable(r, keep = true)
    }

    private fun readTable(r: LeReader, keep: Boolean): Set<String> {
        check(r.int() == SYMTAB_MAGIC) { "Bad symbol table magic" }
        r.string() // name
        r.long() // available key
        val size = r.long()
        val out = if (keep) HashSet<String>(size.toInt() * 2) else HashSet()
        repeat(size.toInt()) {
            val sym = r.string()
            r.long() // key
            if (keep) out += sym
        }
        return out
    }

    private class LeReader(private val d: DataInputStream) {
        fun int(): Int = Integer.reverseBytes(d.readInt())
        fun long(): Long = java.lang.Long.reverseBytes(d.readLong())
        fun string(): String {
            val len = int()
            if (len < 0 || len > 1 shl 20) throw EOFException("Bad string length $len")
            val bytes = ByteArray(len)
            d.readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }
}
