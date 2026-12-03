// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A rebuild of a first-token index takes over the tokens of the build before it and asks the tokenizer only for what changed; the result is the same array a full build makes. Synthetic words only. */
class FirstTokenReuseTest {
    private val words = arrayOf("lol", "lmao", "haha", "the", "i", "gpu", "")
    /** a stand-in tokenizer that depends on the shown form only (as the model's does, for a fixed lead) */
    private fun tok(s: String): Int = if (s.isEmpty()) -1 else s.hashCode() and 0xFFFF
    private fun shownOf(extras: List<String>, cap: Boolean, forms: Map<String, String>): List<String> =
        words.map { w -> forms[w] ?: if (cap && w.isNotEmpty()) w.replaceFirstChar { it.uppercaseChar() } else w } + extras

    /** a build as PredictIndexStore makes it: plan, tokenize the needed entries only, memo; returns (first, memo, number of entries tokenized) */
    private fun build(shown: List<String>, cap: Boolean, memo: FirstTokenReuse.Memo?, gen: Int = 1): Triple<IntArray, FirstTokenReuse.Memo, Int> {
        val first = IntArray(shown.size)
        val need = FirstTokenReuse.plan(words, words.size, shown, cap, memo, gen, first)
        for (i in need) first[i] = tok(shown[i])
        return Triple(first, FirstTokenReuse.memoOf(words, words.size, shown, cap, gen, first), need.size)
    }

    private fun full(shown: List<String>) = IntArray(shown.size) { tok(shown[it]) }

    @Test fun aRebuildWithNothingChangedTokenizesOnlyTheUsersWordsAndTheNoTokenEntries() {
        for (cap in listOf(false, true)) {
            val s1 = shownOf(listOf("zzq"), cap, emptyMap())
            val (f1, m1, n1) = build(s1, cap, null)
            assertEquals(s1.size, n1, "the first build tokenizes everything")
            assertContentEquals(full(s1), f1)
            val s2 = shownOf(listOf("zzq", "newword"), cap, emptyMap())
            val (f2, _, n2) = build(s2, cap, m1)
            assertContentEquals(full(s2), f2, "same array as a full build (cap=$cap)")
            // the two user words and the empty lexicon entry (no token: never taken over)
            assertEquals(3, n2, "tokenized: 2 user words + 1 no-token entry (cap=$cap)")
        }
    }

    @Test fun aChangedShownFormIsTokenizedAgainAndOnlyThat() {
        val s1 = shownOf(emptyList(), false, emptyMap())
        val (_, m1, _) = build(s1, false, null)
        // a learned capital appears for one word, the automatic I for another
        val s2 = shownOf(emptyList(), false, mapOf("gpu" to "GPU", "i" to "I"))
        val (f2, m2, n2) = build(s2, false, m1)
        assertContentEquals(full(s2), f2)
        assertEquals(3, n2, "gpu, i and the empty entry")
        // unchanged special forms are taken over, and a form that goes back to plain is tokenized again
        val (f3, _, n3) = build(s2, false, m2)
        assertContentEquals(full(s2), f3)
        assertEquals(1, n3, "only the empty entry")
        val s4 = shownOf(emptyList(), false, mapOf("gpu" to "GPU"))
        val (f4, _, n4) = build(s4, false, m2)
        assertContentEquals(full(s4), f4, "i is plain again")
        assertEquals(2, n4, "i and the empty entry")
        // a special form that changes to another special form
        val s5 = shownOf(emptyList(), false, mapOf("gpu" to "Gpu", "i" to "I"))
        val (f5, _, n5) = build(s5, false, m2)
        assertContentEquals(full(s5), f5)
        assertEquals(2, n5, "gpu and the empty entry")
    }

    @Test fun aMemoOfAnotherModelOrAnotherLexiconSizeIsNotUsed() {
        val s = shownOf(listOf("zzq"), false, emptyMap())
        val (_, m, _) = build(s, false, null, gen = 1)
        val (f, _, n) = build(s, false, m, gen = 2)
        assertEquals(s.size, n, "another model: everything again")
        assertContentEquals(full(s), f)
        val first = IntArray(s.size)
        val need = FirstTokenReuse.plan(words, words.size - 1, s, false, m, 1, first)   // lexicon of another size
        assertEquals(s.size, need.size)
    }

    @Test fun plainFormMatchesWhatDisplayMakes() {
        assertTrue(FirstTokenReuse.isPlain("lol", "lol", false))
        assertFalse(FirstTokenReuse.isPlain("lol", "Lol", false))
        assertTrue(FirstTokenReuse.isPlain("lol", "Lol", true))
        assertFalse(FirstTokenReuse.isPlain("lol", "LOL", true))
        assertFalse(FirstTokenReuse.isPlain("lol", "lol", true))
        assertTrue(FirstTokenReuse.isPlain("été", "Été", true))
        assertTrue(FirstTokenReuse.isPlain("", "", true))
    }
}
