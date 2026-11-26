// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Completions of a word in progress ([Decoder.completions]): the taps so far against the first letters of each word, the language model's mass, the model's table, the user's words. Synthetic words only. */
class CompletionTest {
    private val geo = KeyboardGeometry.standard()
    private val touch = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "they" to 900L, "then" to 800L, "there" to 700L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "in" to 2000L,
        "international" to 60L, "internet" to 90L, "interesting" to 200L, "interest" to 150L, "information" to 300L, "important" to 400L,
        "hello" to 400L, "help" to 380L, "don't" to 500L, "wonderful" to 120L, "wonder" to 110L, "zebra" to 20L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private fun centre(c: Char): DoubleArray = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun taps(word: String) = Pair(DoubleArray(word.length) { centre(word[it])[0] }, DoubleArray(word.length) { centre(word[it])[1] })
    private fun rank(typed: String, ctx: List<String> = emptyList(), table: ModelLetterTable? = null, p: CompletionParams = CompletionParams(), user: Lexicon? = null, aim: String = typed): List<Completion> {
        val t = taps(aim)
        val d = Decoder(lex, touch, uni); d.userWords = user
        return d.completions(t.first, t.second, ctx, SubtreeMass.of(uni, lex, chars), table, p)
    }

    @Test fun theBestWordHeadingOnIsTheLikeliestOneWithThatBeginning() {
        val r = rank("int")
        assertTrue(r.all { it.word.startsWith("int") && it.word.length > 3 })
        assertEquals("interesting", r.first().word)   // 200 is the most frequent of the int- words
    }

    @Test fun onlyLongerWordsAreOffered() {
        for (typed in listOf("the", "he", "in")) assertTrue(rank(typed).all { w -> w.word.length > typed.length }, typed)
        assertTrue(rank("the").map { it.word }.containsAll(listOf("they", "then", "there")))
        assertTrue("the" !in rank("the").map { it.word })
    }

    @Test fun aSlipInThePrefixDoesNotHideTheWord() {
        // "ubt": the first tap landed on u instead of i? use a real neighbor: "omt" for "int"? i and o are neighbors: o m t is two slips; one slip: "ont" for "int"
        val r = rank("ont", aim = "ont")
        assertTrue(r.map { it.word }.any { it.startsWith("int") }, "got ${r.map { it.word }}")
        // a literal-prefix list would have nothing ("ont..."): the touch term is what finds them
        assertTrue(r.none { it.word.startsWith("ont") })
    }

    @Test fun theContextChangesTheOrder() {
        val t = taps("int")
        val plain = Decoder(lex, touch, uni).completions(t.first, t.second, listOf("global"), SubtreeMass.of(uni, lex, chars))
        assertEquals("interesting", plain.first().word)
        // a mass that favors one word after "global" (the AssetLm's job): the same search, another order
        val base = SubtreeMass.of(uni, lex, chars)
        val boosted = HashSet<Int>()
        var last = 0; for (c in "international") { last = lex.child(last, Sym.of(c)); boosted.add(last) }
        val target = last
        val mass = object : SubtreeMass {
            private var on = false
            override fun prepare(context: List<String>) { on = context.lastOrNull() == "global" }
            override fun mass(node: Int) = base.mass(node) + (if (on && node in boosted) 0.5 else 0.0)
            override fun word(node: Int) = base.word(node) + (if (on && node == target) 0.5 else 0.0)
            override fun unknownPrefixLog(prefix: String) = base.unknownPrefixLog(prefix)
        }
        assertEquals("international", Decoder(lex, touch, uni).completions(t.first, t.second, listOf("global"), mass).first().word)
        assertEquals("interesting", Decoder(lex, touch, uni).completions(t.first, t.second, emptyList(), mass).first().word)
    }

    @Test fun theModelTablePromotesTheWordItLikes() {
        // the model's word-start tokens after some text: " internet" is very likely
        val table = ModelLetterTable.build(listOf(" internet", " the", " of"), doubleArrayOf(Math.log(0.3), Math.log(0.2), Math.log(0.1)))
        val without = rank("int")
        val with = rank("int", table = table)
        assertEquals("interesting", without.first().word)
        assertEquals("internet", with.first().word)
        // no table, or a model weight of 0: the n-gram alone, to the last digit
        val zero = rank("int", table = table, p = CompletionParams(modelWeight = 0.0))
        assertEquals(without.map { it.word }, zero.map { it.word })
        for (i in without.indices) assertEquals(without[i].score, zero[i].score, 1e-12)
    }

    @Test fun theUsersOwnWordsTakePart() {
        val user = UserWords.build(lex, listOf("internyx" to 20, "kubectl" to 15))
        assertNotNull(user)
        val r = rank("int", user = user)
        assertTrue(r.any { it.word == "internyx" && it.fromUser }, "got ${r.map { it.word }}")
        assertTrue(rank("kub", user = user).first().word == "kubectl")
        assertTrue(rank("kub").isEmpty() || rank("kub").none { it.word == "kubectl" })
    }

    @Test fun nothingComesBackWithoutTapsOrWordsAndApostrophesWork() {
        val d = Decoder(lex, touch, uni)
        assertTrue(d.completions(DoubleArray(0), DoubleArray(0), emptyList(), SubtreeMass.of(uni, lex, chars)).isEmpty())
        assertTrue(rank("xzq").none { it.word.startsWith("hel") })
        assertTrue(rank("don").any { it.word == "don't" })
    }

    @Test fun theSearchHasNoSideEffectsOnLaterDecodes() {
        val d = Decoder(lex, touch, uni)
        val t = taps("hello")
        val before = d.decode(t.first, t.second, emptyList()).output
        d.completions(t.first.copyOf(3), t.second.copyOf(3), emptyList(), SubtreeMass.of(uni, lex, chars))
        assertEquals(before, d.decode(t.first, t.second, emptyList()).output)
    }

    @Test fun tableWalkGivesTheTokensOfEachPrefix() {
        val table = ModelLetterTable.build(listOf(" in", " int", " internet"), doubleArrayOf(Math.log(0.1), Math.log(0.2), Math.log(0.3)))
        val out = DoubleArray(12)
        table.eqAlong("internets", out)
        assertEquals(0.0, out[0], 0.0); assertEquals(0.1, out[2], 1e-12); assertEquals(0.2, out[3], 1e-12); assertEquals(0.0, out[4], 0.0)
        assertEquals(0.3, out[8], 1e-12); assertEquals(0.0, out[9], 0.0)
    }
}
