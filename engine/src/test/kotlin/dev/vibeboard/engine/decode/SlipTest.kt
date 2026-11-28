// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.exp
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Slips (docs/engine-decoder.md, section "Slips"): the touch model with a slip share, in the decoder and in the tap decision. Synthetic geometry and words. */
class SlipTest {
    private val geo = KeyboardGeometry.standard()
    private val base = TouchModel.simple(geo, 0.22, tailWeight = 0.04, tailScale = 3.0)
    private fun centre(c: Char) = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private val letters = ('a'..'z').toList()

    @Test fun zeroSlipIsTheModelBefore() {
        val z = base.withSlip(0.0)
        val r = Random(5)
        repeat(20000) {
            val x = r.nextDouble() * geo.widthPx; val y = r.nextDouble() * 4 * geo.pitch
            val c = letters[r.nextInt(26)].code
            assertEquals(base.logDensity(c, x, y), z.logDensity(c, x, y), 0.0)
        }
        val r1 = Random(9); val r2 = Random(9)
        repeat(5000) { val c = letters[it % 26].code; val a = base.sample(c, r1); val b = z.sample(c, r2); assertEquals(a[0], b[0], 0.0); assertEquals(a[1], b[1], 0.0) }
    }

    @Test fun theEvidenceAgainstAnAdjacentLetterSaturates() {
        for (sd in doubleArrayOf(0.12, 0.2, 0.3)) {
            val g = TouchModel.simple(geo, sd, tailWeight = 0.0)
            val s = g.withSlip(0.01)
            for (a in letters) for ((b, share) in s.slipTargets(a.code)) {
                val c = centre(a)
                val evidence = s.logDensity(a.code, c[0], c[1]) - s.logDensity(b, c[0], c[1])
                // at a's center b's density is at least slip x b's share of a's own core density: the evidence is bounded whatever the width
                val shareBA = s.slipTargets(b).first { it.first == a.code }.second
                assertTrue(evidence <= -ln(0.01 * shareBA) + 0.02, "$a vs ${b.toChar()} sd $sd: $evidence")
                assertTrue(evidence > 0, "the letter itself stays more likely at its centre")
                val plain = g.logDensity(a.code, c[0], c[1]) - g.logDensity(b, c[0], c[1])
                assertTrue(evidence <= plain + 1e-9)
                assertTrue(share > 0)
            }
        }
    }

    @Test fun theDensityStillIntegratesToOne() {
        val s = base.withSlip(0.02)
        for (c in listOf('g', 'q', 'm', 'p')) {
            var sum = 0.0; val h = geo.pitch / 40
            var x = -geo.pitch; while (x < geo.widthPx + geo.pitch) { var y = -2 * geo.pitch; while (y < 6 * geo.pitch) { sum += exp(s.logDensity(c.code, x, y)); y += h }; x += h }
            val p2 = geo.pitch * geo.pitch
            assertEquals(1.0, sum * h * h / p2, 0.01, "letter $c")
        }
    }

    @Test fun samplesSlipAtTheRate() {
        val s = TouchModel.simple(geo, 0.12, tailWeight = 0.0, outlier = 0.0).withSlip(0.02)
        val r = Random(1); var away = 0; val n = 200000
        repeat(n) { val p = s.sample('g'.code, r); if (geo.printedKey(p[0], p[1]).code != 'g'.code) away++ }
        // a core this narrow almost never leaves the key: what lands elsewhere is the slip share
        assertEquals(0.02, away.toDouble() / n, 0.002)
    }

    @Test fun aLargeRandomSampleDecodesAsBeforeWithZeroSlip() {
        val lex = Lexicon.of("is" to 50000L, "us" to 8000L, "it" to 50000L, "in" to 40000L, "on" to 30000L, "the" to 100000L, "cat" to 3000L, "car" to 4000L,
            "bat" to 2000L, "hello" to 5000L, "jello" to 100L, "world" to 4000L, "word" to 6000L, "form" to 3000L, "from" to 20000L)
        val lm = UnigramLm(lex, CharModel(lex.words))
        val p = DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0)
        val d0 = Decoder(lex, base, lm, p); val d1 = Decoder(lex, base.withSlip(0.0), lm, p)
        val r = Random(11); val words = lex.words.toList()
        repeat(3000) {
            val w = words[r.nextInt(words.size)]
            val pts = w.map { base.sample(it.code, r) }
            val xs = DoubleArray(pts.size) { pts[it][0] }; val ys = DoubleArray(pts.size) { pts[it][1] }
            val a = d0.decode(xs, ys, emptyList()); val b = d1.decode(xs, ys, emptyList())
            assertEquals(a.output, b.output)
            assertEquals(a.ranked.map { it.text }, b.ranked.map { it.text })
            for (i in a.ranked.indices) assertEquals(a.ranked[i].score, b.ranked[i].score, 0.0)
        }
    }

    @Test fun aCleanTapOnTheNeighbourGetsCorrectedOnlyWithEnoughContext() {
        // "us" typed with both taps at the key centers; "is" is the far likelier word: the tail lets a strong preference win, a weak one does not
        val lex = Lexicon.of("is" to 50000L, "us" to 8000L)
        val p = DecoderParams(alpha = 1.0, margin = 0.0, unknownMargin = 0.0)
        val xs = doubleArrayOf(centre('u')[0], centre('s')[0]); val ys = doubleArrayOf(centre('u')[1], centre('s')[1])
        fun lead(tm: TouchModel): Double {
            val r = Decoder(lex, tm, UnigramLm(lex, CharModel(lex.words)), p).decode(xs, ys, emptyList(), literalText = "us")
            return r.ranked.first { it.text == "is" }.touchLogLik - r.ranked.first { it.isLiteral }.touchLogLik
        }
        val g = TouchModel.simple(geo, 0.2, tailWeight = 0.0)
        val before = lead(g); val after = lead(g.withSlip(0.01))
        assertTrue(before < -10.0, "a Gaussian of width 0.2 puts the neighbour's centre 12.5 nats down: $before")
        assertTrue(after > -7.0 && after < -4.0, "with 1 % slips the cost is about ln(1 / (0.01 x share)): $after")
    }

    @Test fun theTapDecisionKeepsEveryCentreWithSlipsAndAnyPrior() {
        val codes = TapField.candidates(geo)
        val r = Random(3)
        for (trial in 0 until 60) {
            val prior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (r.nextInt(3) == 0) 1e-6 else r.nextDouble() }, 0.0, 1)
            for (mode in listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)) for (g in listOf(0.5, 1.0, 1.5, 2.0)) {
                if (mode == TapMode.FREE && g > 0.5) continue   // Free lets a sure key cover its neighbors above gamma ~0.65 (its definition)
                // any context weight the learner can apply (0.2 to 2): the cores keep the centers where the slip tail alone no longer can
                val f = TapField(geo, codes, { null }, 0.2, prior, TapFieldParams.of(mode, g)!!, slip = 0.05)
                assertEquals(TapField.MAX_SLIP, f.slip)
                for (a in letters) { val c = centre(a); assertEquals(a.code, f.decide(c[0], c[1], a.code), "centre of $a, trial $trial, $mode, gamma $g") }
            }
        }
    }

    @Test fun withoutContextTheMapBarelyMoves() {
        val codes = TapField.candidates(geo)
        val f0 = TapField(geo, codes, { null }, 0.2, null, TapFieldParams.free())
        val f1 = TapField(geo, codes, { null }, 0.2, null, TapFieldParams.free(), slip = TapField.MAX_SLIP)
        var n = 0; var diff = 0
        var x = 1.0; while (x < geo.widthPx) { var y = 1.0; while (y < 4 * geo.pitch) {
            val k = geo.printedKey(x, y)
            if (f0.isCandidate(k.code)) { n++; if (f0.decide(x, y, k.code) != f1.decide(x, y, k.code)) diff++ }
            y += 2.0 }; x += 2.0 }
        assertTrue(n > 1000)
        assertTrue(diff.toDouble() / n < 0.002, "$diff of $n points change their key")
    }
}
