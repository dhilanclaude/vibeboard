// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertTrue

class LanguageModelTest {
    private val lex = Lexicon.of("the" to 100L, "cat" to 20L, "sat" to 15L, "mat" to 10L, "dog" to 18L, "a" to 60L, "on" to 40L)
    private val chars = CharModel(lex.words)

    @Test fun unigramGivesUnknownStringsAProbabilityBelowKnownWords() {
        val u = UnigramLm(lex, chars)
        assertTrue(u.lp("the") > u.lp("zzxq"))
        assertTrue(u.lp("cat") > u.lp("cax"))
        assertTrue(chars.logProb("cat") > chars.logProb("qqq"))
    }

    @Test fun ngramLearnsContext() {
        val f = File.createTempFile("ngram", ".txt")
        f.writeText((List(50) { "the cat sat on a mat" } + List(50) { "the dog sat on a mat" } + List(5) { "a dog on the cat" }).joinToString("\n"))
        val ng = NgramLm(lex, chars); ng.train(f.path)
        val s = ng.score(listOf("the", "cat"), listOf("sat", "mat", "zzz"))
        assertTrue(s[0] > s[1], "sat should follow 'the cat'")
        assertTrue(s[1] > s[2])
        // a distribution: probabilities over the lexicon plus the unknown class sum to about one
        val tot = lex.words.sumOf { exp(ng.logProbWord(listOf("the", "cat"), it)) } + exp(ng.logProbWord(listOf("the", "cat"), "qqzz") - chars.logProb("qqzz"))
        assertTrue(tot in 0.95..1.05, "sum $tot")
        f.delete()
    }

    @Test fun plainCorrectorFindsFrequentNeighbour() {
        val pc = PlainCorrector(lex, 2)
        assertTrue(pc.correct("cat")[0] == "cat")
        assertTrue(pc.correct("cst")[0] == "cat")
        assertTrue(pc.correct("hte")[0] == "the")
        assertTrue(pc.correct("zzzzz")[0] == "zzzzz")
    }
}

class CaseUtilTest {
    @Test fun replacementTakesTheTypedCase() {
        assertTrue(CaseUtil.apply("Teh", "the") == "The")
        assertTrue(CaseUtil.apply("TEH", "the") == "THE")
        assertTrue(CaseUtil.apply("teh", "the") == "the")
        assertTrue(CaseUtil.apply("Dont", "don't") == "Don't")
        assertTrue(CaseUtil.apply("I", "i") == "I")
    }
}
