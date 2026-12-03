// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import dev.vibeboard.collect.BackupFile
import dev.vibeboard.collect.BackupTransport
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.SecureStore
import dev.vibeboard.engine.personal.PersonalModel
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Import words: what is read from a text, a file or a list of contact names (synthetic words only), and that imported words never leave the device. */
class ImportWordsTest {
    private fun words(s: String) = ImportWords.parse(s).words

    @Test fun oneWordPerLine() = assertEquals(listOf("alpha", "beta", "gamma"), words("alpha\nbeta\r\ngamma\n"))

    @Test fun commasSemicolonsSpacesAndTabs() = assertEquals(listOf("alpha", "beta", "gamma", "delta", "epsilon"), words("alpha, beta;gamma\tdelta   epsilon,"))

    @Test fun aMixOfAll() = assertEquals(listOf("one", "two", "three", "four"), words("one two\nthree,four"))

    @Test fun caseIsFoldedAndRepeatsCountOnce() {
        val p = ImportWords.parse("Alpha ALPHA alpha\nBeta beta")
        assertEquals(listOf("alpha", "beta"), p.words)
        assertEquals(3, p.duplicates)
    }

    @Test fun lengthLimits() {
        val p = ImportWords.parse("a ab " + "x".repeat(ImportWords.MAX_LENGTH) + " " + "y".repeat(ImportWords.MAX_LENGTH + 1))
        assertEquals(listOf("ab", "x".repeat(ImportWords.MAX_LENGTH)), p.words)
        assertEquals(1, p.tooShort); assertEquals(1, p.tooLong)
    }

    @Test fun nonLettersSkipThePiece() {
        val p = ImportWords.parse("abc123 12345 user@example.org https://example.org/x 3.5 file.txt a_b ok")
        assertEquals(listOf("ok"), p.words)
        assertEquals(7, p.notWords)
    }

    @Test fun marksAroundAWordGoMarksInsideAnApostropheOrHyphenStay() {
        assertEquals(listOf("hello", "world", "quoted", "don't", "anne-marie", "o'neil"), words("(hello) world. \"quoted\" don't anne-marie O’Neil -"))
    }

    @Test fun marksAloneAreNotCounted() {
        val p = ImportWords.parse("- ... * • word")
        assertEquals(listOf("word"), p.words); assertEquals(0, p.skipped)
    }

    @Test fun doubledJoinersAreNotWords() = assertEquals(emptyList(), words("a--b it''s"))

    @Test fun accentsAreLettersAndFoldToLowerCase() = assertEquals(listOf("zoë", "émile"), words("Zoë Émile"))

    @Test fun emptyOrBlankGivesNothing() { assertEquals(emptyList(), words("")); assertEquals(emptyList(), words(" \n\t , ; ")) }

    @Test fun anImportIsCutAtTheLimit() {
        val text = (0 until ImportWords.MAX_WORDS + 50).joinToString(" ") { "w" + "abcdefghij".repeat(1) + it.toString().map { c -> 'a' + (c - '0') }.joinToString("") }
        val p = ImportWords.parse(text)
        assertEquals(ImportWords.MAX_WORDS, p.words.size); assertTrue(p.cut)
    }

    @Test fun contactNamesGiveTheirPartsAndNothingElse() {
        val p = ImportWords.parseNames(listOf("Dr. Jane O'Neil-Smith", "+1 555 0100", "jane@example.org", "Zoë Quixle", "Jane Doe"))
        assertEquals(listOf("dr", "jane", "o'neil-smith", "zoë", "quixle", "doe"), p.words)
        assertEquals(1, p.duplicates)
        assertEquals(4, p.notWords, "the three pieces of the number and the e-mail address")
    }

    // ---- private: nothing of an imported word is in what the backup copy and the backup file carry

    private fun plain(b: ByteArray) = String(GZIPInputStream(ByteArrayInputStream(b)).readBytes(), Charsets.ISO_8859_1)

    @Test fun importedWordsAreNotInTheBackupCopyOrTheBackupFile() {
        val model = PersonalModel()
        repeat(3) { model.observe("hello", null, null, 100); model.observe("world", "hello", null, 100) }
        for (w in listOf("zorblat", "quixle", "wumpus")) assertTrue(model.importWord(w, 100))
        val dir = createTempDirectory("vbimport").toFile()
        val store = SecureStore(File(dir, "personal.bin"), FakeCipher(), PersonalPayload(model), { 1_000_000L })
        assertEquals(SecureStore.State.READY, store.load())
        assertTrue(store.save(force = true, minIntervalMs = 0))
        val transport = assertNotNull(store.transportBytes())
        val file = BackupFile.encode("pass".toCharArray(), mapOf(BackupTransport.Part.PERSONAL to transport), iterations = 1000)
        val d = BackupFile.decode("pass".toCharArray(), file)
        assertIs<BackupFile.Decoded.Ok>(d)
        val parts = d.parts[BackupTransport.Part.PERSONAL]!!
        for (bytes in listOf(transport, parts)) {
            val txt = plain(bytes)
            for (w in listOf("zorblat", "quixle", "wumpus")) assertFalse(txt.contains(w), "$w must not be in the backup")
            assertTrue(txt.contains("hello") && txt.contains("world"), "typed words are")
        }
        val restored = PersonalModel(); assertTrue(restored.mergeOlder(parts))
        for (w in listOf("zorblat", "quixle", "wumpus")) { assertFalse(restored.isImported(w)); assertEquals(-1, restored.userF(w)) }
        assertTrue(restored.userF("hello") >= 100)
        // the numbers the export carries come from forEachEntry: it leaves imported words out unless asked
        val seen = ArrayList<String>(); model.forEachEntry { w, _ -> seen += w }
        assertEquals(listOf("hello", "world"), seen.sorted())
    }
}
