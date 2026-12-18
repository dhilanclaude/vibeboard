// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The run pass: runs of three to five words typed with no space between them (docs/engine-decoder.md, section "Runs of three to five words"). Synthetic English only. */
class RunPassTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "is" to 1900L, "it" to 1800L, "i" to 1700L,
        "you" to 1600L, "that" to 1500L, "he" to 1200L, "was" to 1100L, "for" to 1000L, "on" to 900L, "are" to 800L, "with" to 700L,
        "do" to 1500L, "not" to 1400L, "know" to 450L, "what" to 900L, "this" to 650L, "test" to 300L, "see" to 600L, "good" to 500L, "night" to 220L,
        "world" to 260L, "hello" to 400L, "will" to 800L, "go" to 700L, "home" to 300L, "now" to 500L, "everyday" to 30L, "every" to 200L, "day" to 350L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)

    private fun params(run: Boolean, configure: DecoderParams.() -> Unit = {}) = DecoderParams(splitCommonMargin = -8.0, pOmitSpace = 0.001).also {
        if (run) { it.runGaps = 5; it.runPOmit = 0.02; it.runMinGaps = 2; it.runMinTaps = 8 }
        it.configure()
    }
    private fun decoder(p: DecoderParams) = Decoder(lex, model, uni, p)
    private fun taps(s: String): Pair<DoubleArray, DoubleArray> {
        val pts = s.map { c -> geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) } }
        return Pair(DoubleArray(pts.size) { pts[it][0] }, DoubleArray(pts.size) { pts[it][1] })
    }
    private fun decode(d: Decoder, s: String) = taps(s).let { d.decode(it.first, it.second, emptyList()) }

    @Test fun offByDefault() {
        assertEquals(0, DecoderParams().runGaps)
        // five words: without the pass at most four words can be read, and a typed string of this length stays as typed or is cut into at most four
        val r = decode(decoder(params(false)), "seeyouintheworld")
        assertTrue(r.ranked.all { it.words <= 4 }, "no reading of five words without the run pass")
        assertTrue(r.output != "see you in the world")
    }

    @Test fun fiveWordsAreSplit() {
        val d = decoder(params(true))
        assertEquals("see you in the world", decode(d, "seeyouintheworld").output)
        assertEquals("what is this of the test", decode(d, "whatisthisofthetest").output)   // six words: runGaps 5 allows up to six
        assertEquals(2, d.runPasses)
    }

    @Test fun threeAndFourWordsAreSplitToo() {
        val d = decoder(params(true))
        assertEquals("i do not know", decode(d, "idonotknow").output)
        assertEquals("hello world see you", decode(d, "helloworldseeyou").output)
    }

    @Test fun readingsOfFewerGapsThanTheMinimumAreLeftToTheOrdinarySearch() {
        // a pass that supplies only readings of three gaps or more: a token of three words is decided exactly as without the pass
        val on = decoder(params(true) { runMinGaps = 3 }); val off = decoder(params(false))
        for (s in listOf("idonot", "helloworld", "goodnightsee", "seeyouin")) {
            val a = decode(on, s); val b = decode(off, s)
            assertEquals(b.output, a.output, s)
            // the readings of up to three words (two gaps) are the ordinary search's, with the same scores
            assertEquals(b.ranked.filter { it.words <= 3 }.map { it.text }, a.ranked.filter { it.words <= 3 }.map { it.text }, s)
            assertEquals(b.ranked.filter { it.words <= 3 }.map { it.score }, a.ranked.filter { it.words <= 3 }.map { it.score }, s)
        }
        // four words are three gaps: the pass supplies them
        assertEquals("iwillgohome", decode(off, "iwillgohome").output)
        assertEquals("i will go home", decode(on, "iwillgohome").output)
    }

    @Test fun aTypedWordIsNeverGivenToThePass() {
        val d = decoder(params(true))
        val r = decode(d, "everyday")
        assertEquals("everyday", r.output)
        assertEquals(0, d.runPasses)
        // a typed string of fewer taps than the minimum either
        decode(d, "idoit")
        assertEquals(0, d.runPasses)
    }

    @Test fun theParametersAreRestoredAndTheSecondDecodeIsTheSame() {
        val p = params(true)
        val d = decoder(p)
        val before = listOf(p.maxWords, p.segBeam, p.segCutsPerLayer, p.pOmitSpace, p.segPrune)
        val a = decode(d, "seeyouintheworld"); val b = decode(d, "seeyouintheworld")
        assertEquals(before, listOf(p.maxWords, p.segBeam, p.segCutsPerLayer, p.pOmitSpace, p.segPrune))
        assertEquals(a.ranked.map { it.text }, b.ranked.map { it.text })
        assertEquals(a.ranked.map { it.score }, b.ranked.map { it.score })
        // the one-word and short readings of a token the pass does not touch are identical with the pass off
        val plain = decoder(params(false))
        for (s in listOf("hello", "idoit", "thetes", "gohome")) {
            val x = decode(d, s); val y = decode(plain, s)
            assertEquals(y.ranked.map { it.text }, x.ranked.map { it.text }, s)
            assertEquals(y.ranked.map { it.score }, x.ranked.map { it.score }, s)
        }
    }

    @Test fun aTypedStringOfMoreThanTwentyFourTapsIsReadByThePass() {
        val s = "helloworldnighteverygoodknow"   // 28 taps: the ordinary search (24 at most) does not decode it
        assertEquals(28, s.length)
        val off = decode(decoder(params(false)), s)
        assertEquals(s, off.output)
        assertEquals(1, off.ranked.size)
        assertEquals("hello world night every good know", decode(decoder(params(true)), s).output)
        // and not above the limit of the pass
        assertEquals(s, decode(decoder(params(true) { runMaxTaps = 27 }), s).output)
    }

    @Test fun theTimeBudgetEndsThePassWithoutAReading() {
        val d = decoder(params(true) { runBudgetMs = 1e-6; runExactCuts = false })
        val r = decode(d, "seeyouintheworld")
        assertEquals("seeyouintheworld", r.output)
        assertEquals(1, d.runPasses)
        assertTrue(d.runPassTimeouts >= 1)
        // the parameters are the ones before, so that the next token is read as usual
        assertEquals(4, d.params.maxWords)
        assertEquals(8, d.params.segBeam)
    }

    @Test fun theExactOptionSkipsAStringWithASlippedLetter() {
        val d = decoder(params(true) { runExact = true })
        decode(d, "seeyouintheworld")
        assertEquals(1, d.runPasses)
        decode(d, "seeyouinthewprld")   // a tap on the key beside o: not cuttable as typed
        assertEquals(1, d.runPasses)
        assertNull(decode(d, "seeyouinthewprld").bestMulti?.takeIf { it.words > 4 })
    }

    /** the strings a device check typed with no space (exact taps, empty field): every one is split into its words by the live settings of the pass */
    @Test fun runsTypedWithNoSpaceAreSplitWithTheLiveSettings() {
        val words = ("this is a test i am going to the store there no problem with it we are today was very good time remember of keyboard love much " +
            "thin sat tes ate ts pro wit hit usage remembered stores stored").split(" ")
        val big = Lexicon.of(*words.mapIndexed { i, w -> w to (3000L - i * 20) }.toTypedArray())
        val bigUni = UnigramLm(big, CharModel(big.words))
        val p = DecoderParams(splitCommonMargin = LiveParams.EAGER_SPLIT_MARGIN, pOmitSpace = 0.001)
        LiveParams.applyRunPass(p, 0.001, false, true)
        val d = Decoder(big, model, bigUni, p)
        for (s in listOf("this is a test", "i am going to the store", "there is no problem with it", "we are going to the store today",
            "it was a very good time to remember", "this is a test of the keyboard", "i love this keyboard very much")) {
            val r = taps(s.replace(" ", "")).let { d.decode(it.first, it.second, emptyList()) }
            assertEquals(s, r.output, s)
        }
    }

    @Test fun theLivePriceOfAnOmittedSpaceInThePass() {
        // LiveParams: for everyone readings of four words or more, with the personal rate on and high those of three words too, at a higher price
        val p = DecoderParams(splitCommonMargin = LiveParams.EAGER_SPLIT_MARGIN)
        LiveParams.applyRunPass(p, 0.001, false, true)
        assertEquals(7, p.runGaps); assertEquals(3, p.runMinGaps); assertEquals(10, p.runMinTaps); assertEquals(0.02, p.runPOmit)
        LiveParams.applyRunPass(p, 0.02, false, true)   // a high rate without the setting is not a personal rate
        assertEquals(3, p.runMinGaps)
        LiveParams.applyRunPass(p, 0.003, true, true)
        assertEquals(3, p.runMinGaps)
        LiveParams.applyRunPass(p, 0.004, true, true)
        assertEquals(2, p.runMinGaps); assertEquals(8, p.runMinTaps); assertEquals(0.02, p.runPOmit)
        LiveParams.applyRunPass(p, 0.013, true, true)
        assertEquals(0.065, p.runPOmit!!, 1e-12)
        LiveParams.applyRunPass(p, 0.02, true, true)
        assertEquals(0.1, p.runPOmit!!, 1e-12)
        LiveParams.applyRunPass(p, 0.02, true, false)   // "Split run-together words" off: no pass
        assertEquals(0, p.runGaps)
        assertEquals(0, LiveParams.decoderParams(ngram = true, eagerSplit = false).runGaps)
        assertEquals(7, LiveParams.decoderParams(ngram = true, eagerSplit = true).runGaps)
        assertEquals(0, LiveParams.decoderParams(ngram = false, eagerSplit = true).runGaps)
    }
}
