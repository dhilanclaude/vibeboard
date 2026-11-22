// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.PhoneLexicon
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LexiconBuilderTest {
    @Test fun acceptsOnlyLettersWithAtMostOneInnerApostrophe() {
        assertEquals("hello", LexiconBuilder.accept("Hello"))
        assertEquals("don't", LexiconBuilder.accept("Don’t"))
        assertEquals("a", LexiconBuilder.accept("A")); assertEquals("i", LexiconBuilder.accept("I"))
        for (w in listOf("x", "café", "co-op", "rock'n'roll", "'tis", "abc1", "", "a".repeat(25), "o'")) assertNull(LexiconBuilder.accept(w), w)
    }

    @Test fun mergeKeepsTheHighestFrequencyOfCaseVariantsOrdersByFrequencyAndBoostsPersonalWords() {
        val m = PhoneLexicon.merge(listOf("The" to 200, "the" to 255, "cat" to 150, "dog" to 150, "zebra" to 20, "x" to 255), listOf("zebra" to 5, "Vibeboard" to 250), chat = false)
        assertEquals(listOf("the", "vibeboard", "cat", "dog", "zebra"), m.map { it.first })
        assertEquals(255, m.first { it.first == "the" }.second)
        assertEquals(LexiconBuilder.PERSONAL_MIN_F, m.first { it.first == "zebra" }.second)   // a personal word is at least that frequent
    }

    @Test fun contractionTyposAreNotEntriesOfTheirOwnButRealWordsStay() {
        val m = LexiconBuilder.merge(listOf("im" to 200, "i'm" to 220, "dont" to 100, "thats" to 90, "its" to 230, "it's" to 235, "well" to 200, "we'll" to 150, "ill" to 120, "i'll" to 130, "id" to 60, "cant" to 40, "can't" to 180))
        val words = m.map { it.first }.toSet()
        assertTrue(words.none { it in setOf("im", "dont", "thats", "cant") }, "$words")
        assertTrue("don't" in words && "that's" in words, "apostrophe forms are added where the dictionary only had the typo: $words")
        assertEquals(220, m.first { it.first == "i'm" }.second)
        assertTrue(setOf("its", "it's", "well", "we'll", "ill", "i'll", "id", "can't").all { it in words })
    }

    @Test fun mergeIsBoundedByTheWordLimit() {
        val many = (0 until LexiconBuilder.MAX_WORDS + 5000).map { i -> ("w" + i.toString(26).map { 'a' + it.digitToInt(26) }.joinToString("")) to (i % 256) }
        assertEquals(LexiconBuilder.MAX_WORDS, LexiconBuilder.merge(many).size)
    }

    @Test fun lexiconProbabilitiesFollowTheDictionaryScale() {
        val lex = LexiconBuilder.toLexicon(PhoneLexicon.merge(listOf("the" to 255, "cat" to 150, "rare" to 20), chat = false))
        val lp = { w: String -> lex.lp[lex.indexOf(w)] }
        assertTrue(lp("the") > lp("cat") && lp("cat") > lp("rare"))
        // 255 -> 150 is 105 steps: exp(0.055 * 105) = 322 times as frequent
        assertEquals(Math.log(322.0), lp("the") - lp("cat"), 0.1)
        assertEquals(3, lex.size)
    }

    @Test fun cacheRoundTripAndInvalidation() {
        val dir = File.createTempFile("vblex", "").apply { delete(); mkdirs() }
        val f = File(dir, "sub/decoder-lexicon.bin")
        val entries = listOf("the" to 255, "don't" to 200, "cat" to 12)
        LexiconCache.write(f, "dict-A|1|v1", entries)
        assertEquals(entries, LexiconCache.read(f, "dict-A|1|v1"))
        assertNull(LexiconCache.read(f, "dict-A|2|v1"))          // another version of the dictionary: rebuilt
        f.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(LexiconCache.read(f, "dict-A|1|v1"))          // damaged file: rebuilt, no exception
        assertNull(LexiconCache.read(File(dir, "missing.bin"), "k"))
        dir.deleteRecursively()
    }

    @Test fun personalFingerprintChangesWithTheWords() {
        val a = LexiconBuilder.fingerprint(listOf("a" to 1, "bb" to 2)); val b = LexiconBuilder.fingerprint(listOf("a" to 1, "bc" to 2))
        assertTrue(a != b); assertEquals(a, LexiconBuilder.fingerprint(listOf("bb" to 2, "a" to 1)))
    }

    /** What a 100,000-word lexicon costs: reported, and bounded. */
    @Test fun memoryOfAHundredThousandWordLexicon() {
        val rnd = java.util.Random(1)
        val ws = LinkedHashSet<String>()
        while (ws.size < 100_000) ws += String(CharArray(3 + rnd.nextInt(8)) { 'a' + rnd.nextInt(26) })
        val entries = ws.mapIndexed { i, w -> w to (255 - i / 400) }
        fun used(): Long { repeat(3) { System.gc() }; return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory() }
        val before = used()
        val t0 = System.nanoTime()
        val lex = LexiconBuilder.toLexicon(PhoneLexicon.merge(entries, chat = false))
        val ms = (System.nanoTime() - t0) / 1e6
        val after = used()
        println("LEXICON 100k words: %d trie nodes, %.1f MB, built in %.0f ms".format(lex.nodeCount, (after - before) / 1e6, ms))
        assertEquals(100_000, lex.size)
        assertTrue((after - before) < 60_000_000L, "lexicon uses ${(after - before) / 1e6} MB")
        assertNotNull(lex.nodeCount)
    }

    @Test fun theKeyboardsLexiconHasTheChatAbbreviationsAndDemotesAcronymOnlyEntries() {
        val m = LexiconBuilder.merge(listOf("IFK" to 87, "the" to 222, "weird" to 96, "wired" to 99))
        assertTrue(m.any { it.first == "idk" } && m.any { it.first == "tbh" })
        assertEquals(87 - PhoneLexicon.ACRONYM_PENALTY, m.first { it.first == "ifk" }.second)
        // the cache of an earlier merge goes through the merge again unchanged
        assertEquals(m.toSet(), LexiconBuilder.merge(m).toSet())
    }
}
