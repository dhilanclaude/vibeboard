// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Import words with letters outside the Basic Multilingual Plane (surrogate pairs): they are letters, and the length cut never splits a pair. */
class ImportWordsSurrogateTest {
    private fun words(s: String) = ImportWords.parse(s).words
    private val deseretA = "𐐀"       // capital Deseret letters, lower case U+10428 and U+10429
    private val deseretB = "𐐁"
    private val mathA = "𝐚"          // mathematical bold small a

    @Test fun aSupplementaryLetterWordIsAWordAndIsFolded() {
        val p = ImportWords.parse(deseretA + deseretB + " ok")
        assertEquals(listOf("𐐨𐐩", "ok"), p.words)
        assertEquals(0, p.notWords); assertEquals(0, p.tooShort)
    }

    @Test fun mathematicalLettersMixWithPlainOnes() = assertEquals(listOf("x" + mathA + "y"), words("x" + mathA + "y"))

    @Test fun marksAroundAPairWordAreDropped() = assertEquals(listOf(mathA + mathA + "b"), words("(" + mathA + mathA + "b)."))

    @Test fun aPairIsOneLetterWhenCountingTheMinimumLength() {
        assertEquals(listOf(mathA + "b"), words(mathA + "b"))
        assertEquals(1, ImportWords.parse(mathA).tooShort)
    }

    @Test fun aSupplementarySymbolInsideStillSkipsThePiece() {
        val emoji = "😀"
        val p = ImportWords.parse("ab" + emoji + "cd ok")
        assertEquals(listOf("ok"), p.words); assertEquals(1, p.notWords)
    }

    @Test fun theCutNeverSplitsAPair() {
        val text = "x".repeat(ImportWords.MAX_CHARS - 1) + deseretA
        val cut = ImportWords.safePrefix(text, ImportWords.MAX_CHARS)
        assertEquals(ImportWords.MAX_CHARS - 1, cut.length)
        assertFalse(Character.isHighSurrogate(cut.last()))
        // a pair that ends exactly at the limit stays whole
        val whole = ImportWords.safePrefix("x".repeat(ImportWords.MAX_CHARS - 2) + deseretA + "zz", ImportWords.MAX_CHARS)
        assertEquals(ImportWords.MAX_CHARS, whole.length); assertTrue(whole.endsWith(deseretA))
        assertEquals("abc", ImportWords.safePrefix("abc", ImportWords.MAX_CHARS))
    }

    @Test fun aLongTextWithAPairAtTheCutParsesWithoutALoneSurrogate() {
        val text = " ".repeat(ImportWords.MAX_CHARS - 1) + deseretA + deseretB
        val p = ImportWords.parse(text)
        assertTrue(p.words.isEmpty())
        val t2 = "ab " + " ".repeat(ImportWords.MAX_CHARS - 5) + deseretA + deseretB
        assertEquals(listOf("ab"), words(t2))
    }
}
