// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The model's letter prior from a word boundary's token list, and its mix with the n-gram's key prior. All tokens and numbers are synthetic. */
class ModelKeyPriorTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of("the" to 5000L, "they" to 900L, "then" to 800L, "there" to 700L, "to" to 2800L, "you" to 1600L, "your" to 700L,
        "young" to 90L, "hello" to 400L, "help" to 380L, "cat" to 300L, "car" to 250L, "quick" to 100L, "zebra" to 20L, "a" to 2600L, "i" to 1700L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private val height = geo.keys.maxOf { it.cy + it.h / 2 }
    private val cands = geo.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray()

    private fun ngramPrior(word: String): KeyPrior {
        val xs = DoubleArray(word.length) { geo.byCode[word[it].code]!!.cx }; val ys = DoubleArray(word.length) { geo.byCode[word[it].code]!!.cy }
        return Decoder(lex, model, uni).keyPrior(xs, ys, emptyList(), SubtreeMass.of(uni, lex, chars), KeyPriorParams(), word)
    }

    /** brute force over the token list: (ext per char index, exactly equal, shorter prefixes) */
    private fun brute(keys: List<String>, mass: List<Double>, prefix: String): Triple<DoubleArray, Double, Double> {
        val ext = DoubleArray(36); var eq = 0.0; var sh = 0.0
        for ((i, s) in keys.withIndex()) {
            if (s.isEmpty()) continue
            when {
                s.length > prefix.length && s.startsWith(prefix) -> ext[ModelLetterTable.indexOfChar(s[prefix.length])] += mass[i]
                s == prefix -> eq += mass[i]
                s.length < prefix.length && prefix.startsWith(s) -> sh += mass[i]
            }
        }
        return Triple(ext, eq, sh)
    }

    @Test fun keysOfPieces() {
        assertEquals("the", ModelLetterTable.keyOf(" The"))
        assertEquals("don", ModelLetterTable.keyOf(" don't"))
        assertEquals("ok", ModelLetterTable.keyOf("ok"))
        assertEquals("", ModelLetterTable.keyOf(" 'm"))
        assertEquals("caf", ModelLetterTable.keyOf(" café"))
        assertEquals("2nd", ModelLetterTable.keyOf(" 2nd"))
    }

    @Test fun lettersEqualBruteForceOnARandomVocabulary() {
        val rnd = Random(7)
        val alphabet = "abcdeghinorst01"
        repeat(40) { round ->
            val n = 5 + rnd.nextInt(200)
            val pieces = List(n) { (if (rnd.nextBoolean()) " " else "") + buildString { repeat(1 + rnd.nextInt(5)) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
                .let { if (rnd.nextInt(8) == 0) it.uppercase() else it } + (if (rnd.nextInt(10) == 0) "'s" else "") }
            val lps = DoubleArray(n) { -1.0 - 12 * rnd.nextDouble() }
            val t = ModelLetterTable.build(pieces, lps)
            val keys = pieces.map { ModelLetterTable.keyOf(it) }
            val mass = lps.map { exp(it) }
            val ext = DoubleArray(36)
            val prefixes = listOf("") + keys.flatMap { k -> (0..k.length).map { k.substring(0, it) } } + List(30) { buildString { repeat(rnd.nextInt(6)) { append(alphabet[rnd.nextInt(alphabet.length)]) } } } + listOf("x", "zz", "a-b")
            for (p in prefixes) {
                val (eq, sh) = t.letters(p, ext)
                val b = brute(keys, mass, p)
                for (c in 0 until 36) assertEquals(b.first[c], ext[c], 1e-12, "round $round prefix '$p' char $c")
                assertEquals(b.second, eq, 1e-12, "round $round prefix '$p' eq")
                assertEquals(b.third, sh, 1e-12, "round $round prefix '$p' shorter")
            }
        }
    }

    @Test fun maxTokensAndMinLogProbLeaveTokensOut() {
        val t = ModelLetterTable.build(listOf(" the", " to", " you", " cat"), doubleArrayOf(-1.0, -2.0, -3.0, -9.0), maxTokens = 3, minLogProb = -2.5)
        assertEquals(2, t.tokens)
        val ext = DoubleArray(36)
        t.letters("", ext)
        assertEquals(0.0, ext['y' - 'a'], 0.0); assertEquals(0.0, ext['c' - 'a'], 0.0)
        assertEquals(exp(-1.0) + exp(-2.0), ext['t' - 'a'], 1e-12)
    }

    @Test fun modelProbsFollowTheTokensAndFillTheRestFromTheNgram() {
        val t = ModelLetterTable.build(listOf(" you", " your", " young", " the", " th"), doubleArrayOf(ln(0.5), ln(0.1), ln(0.05), ln(0.3), ln(0.05)))
        val ng = ngramPrior("you")
        val pm = ModelKeyPrior.modelProbs(t, "you", ng)!!
        assertEquals(1.0, pm.sum(), 1e-9)
        val total = 0.5 + 0.1 + 0.05
        // r and n come only from the extending tokens (the n-gram's own r/n mass is "covered"), the rest of " you" goes to the uncovered keys
        assertEquals(0.1 / total, pm[KeyPrior.indexOf('r'.code)], 1e-9)
        assertEquals(0.05 / total, pm[KeyPrior.indexOf('n'.code)], 1e-9)
        val sp = pm[KeyPrior.indexOf(32)]
        assertTrue(sp > 0.5 / total * ng.prob(32) * 0.99, "space $sp")
        // a prefix that no token is consistent with: nothing to say
        assertNull(ModelKeyPrior.modelProbs(t, "zebr", ngramPrior("zebr")))
        // longer than every token: what the tokens say is the n-gram's own prior
        val ng2 = ngramPrior("there")
        val pm2 = ModelKeyPrior.modelProbs(t, "there", ng2)!!
        for (i in KeyPrior.CODES.indices) assertEquals(ng2.prob(KeyPrior.CODES[i]), pm2[i], 1e-12)
    }

    @Test fun mixWithoutATableIsTheNgramPriorItself() {
        val ng = ngramPrior("th")
        assertSame(ng, ModelKeyPrior.mix(ng, null, "th", ModelMixParams()))
        val t = ModelLetterTable.build(listOf(" cat"), doubleArrayOf(-1.0))
        assertSame(ng, ModelKeyPrior.mix(ng, t, "th", ModelMixParams()))
    }

    @Test fun mixIsNormalisedAndBetweenItsInputs() {
        val t = ModelLetterTable.build(listOf(" they", " then", " the"), doubleArrayOf(ln(0.6), ln(0.1), ln(0.3)))
        val ng = ngramPrior("the")
        val m = ModelKeyPrior.mix(ng, t, "the", ModelMixParams())
        assertEquals(1.0, m.sum(), 1e-9)
        assertTrue(m.prob('y'.code) > ng.prob('y'.code), "y ${m.prob('y'.code)} vs ${ng.prob('y'.code)}")
        // ngram weight 1, model 0: the n-gram's distribution
        val same = ModelKeyPrior.mix(ng, t, "the", ModelMixParams(1.0, 0.0, 0.05))
        for (c in KeyPrior.CODES) assertEquals(ng.prob(c), same.prob(c), 1e-12)
        assertEquals(ng.unknownShare, m.unknownShare); assertEquals(ng.touches, m.touches)
    }

    /** With no model prior the decision is the n-gram rule's, on a large random sample of taps and states. */
    @Test fun decisionUnchangedWithoutAModelPrior() {
        val rnd = Random(11)
        val words = listOf("", "t", "th", "the", "y", "yo", "you", "c", "ca", "q", "he", "hel", "z")
        val rule = PriorRuleParams(0.5, 3.0, 0.5, 1.0)
        val empty = ModelLetterTable.build(emptyList(), DoubleArray(0))
        var n = 0
        for (w in words) {
            val ng = ngramPrior(w)
            for (prior in listOf(ModelKeyPrior.mix(ng, null, w, ModelMixParams()), ModelKeyPrior.mix(ng, empty, w, ModelMixParams()))) {
                repeat(20_000) {
                    val x = rnd.nextDouble() * geo.widthPx; val y = rnd.nextDouble() * height
                    val printed = geo.printedKey(x, y)
                    val static = printed.code
                    assertEquals(PriorRule.decide(x, y, static, printed, ng, model, cands, rule), PriorRule.decide(x, y, static, printed, prior, model, cands, rule))
                    n++
                }
            }
        }
        assertEquals(words.size * 2 * 20_000, n)
    }

    @Test fun aModelThatIsSureMovesABorderOnlyWithinTheCap() {
        // the model is sure of "they"; at "the" the y/t/space borders may move, never in a core
        val t = ModelLetterTable.build(listOf(" they"), doubleArrayOf(ln(0.9)))
        val ng = ngramPrior("the")
        val m = ModelKeyPrior.mix(ng, t, "the", ModelMixParams())
        val rule = PriorRuleParams(0.5, 3.0, 0.5, 1.0)
        val rnd = Random(3)
        repeat(50_000) {
            val x = rnd.nextDouble() * geo.widthPx; val y = rnd.nextDouble() * height
            val printed = geo.printedKey(x, y)
            if (PriorRule.inCore(x, y, printed, geo.pitch, 0.5)) assertEquals(printed.code, PriorRule.decide(x, y, printed.code, printed, m, model, cands, rule))
        }
        assertTrue(abs(m.sum() - 1.0) < 1e-9)
    }
}
