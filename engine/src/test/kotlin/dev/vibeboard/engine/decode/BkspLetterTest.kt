// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A Backspace tap read as a missed letter (docs/engine-decoder.md, section "A Backspace tap read as a missed letter"). Synthetic words and taps. */
class BkspLetterTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of("hello" to 3000L, "help" to 900L, "hero" to 400L, "he" to 6000L, "the" to 9000L, "they" to 2000L, "them" to 1500L,
        "small" to 500L, "smart" to 300L, "film" to 300L, "calm" to 200L, "come" to 800L, "home" to 900L)
    private val chars = CharModel(lex.words)
    private val p = geo.pitch
    private fun decoder(prior: Double = 0.9, live: Boolean = true) =
        Decoder(lex, model, UnigramLm(lex, chars), DecoderParams(pBkspLetter = prior, bkspLive = live))
    private fun at(c: Char) = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun taps(word: String): Pair<DoubleArray, DoubleArray> {
        val pts = word.map { at(it) }
        return Pair(DoubleArray(pts.size) { pts[it][0] }, DoubleArray(pts.size) { pts[it][1] })
    }
    private val bk = geo.byCode[BkspTap.CODE]!!
    /** a tap inside Backspace's cell just below its top edge, under l */
    private val edgeUnderL = doubleArrayOf(9.0 * p, bk.cy - 0.45 * bk.h)
    /** a tap inside Backspace's cell just right of its left edge, beside m */
    private val edgeBesideM = doubleArrayOf(bk.cx - bk.w / 2 + 0.05 * p, bk.cy)

    @Test fun aBackspaceUnderLThatDeletedAnLReadsAsTheMissingL() {
        // aimed h e l l o; the second l landed on Backspace and deleted the first: the word shows "heo"
        val (x, y) = taps("heo")
        val l = at('l')
        val b = listOf(BkspTap(2, l[0], l[1], 'l'.code, edgeUnderL[0], edgeUnderL[1]))
        val live = decoder().decode(x, y, emptyList(), literalText = "heo", bksp = b)
        assertEquals("hello", live.output)
        assertTrue(live.ranked.first { it.text == "hello" }.bksp, "the reading is marked as one with a Backspace tap read as a letter")
        assertNotNull(live.bksp); assertTrue(live.bksp!!.wins); assertEquals(1, live.bksp!!.inReach)
        // shadow: the decision and the ranking are those without the hypothesis, the info says what it would have done
        val plain = decoder().decode(x, y, emptyList(), literalText = "heo")
        val shadow = decoder(live = false).decode(x, y, emptyList(), literalText = "heo", bksp = b)
        assertEquals(plain.output, shadow.output)
        assertEquals(plain.ranked.map { it.text }, shadow.ranked.map { it.text })
        assertFalse(shadow.ranked.any { it.bksp })
        assertEquals("hello", shadow.bksp!!.wouldOutput); assertTrue(shadow.bksp!!.wins)
    }

    @Test fun offMeansNothingIsSearched() {
        val (x, y) = taps("heo")
        val l = at('l')
        val b = listOf(BkspTap(2, l[0], l[1], 'l'.code, edgeUnderL[0], edgeUnderL[1]))
        val r = decoder(prior = 0.0).decode(x, y, emptyList(), literalText = "heo", bksp = b)
        assertNull(r.bksp)
        assertEquals(decoder(prior = 0.0).decode(x, y, emptyList(), literalText = "heo").output, r.output)
    }

    @Test fun wrongLetterBackspaceRightLetterKeepsTheTypedWord() {
        // the common deliberate pattern: t h w, Backspace (anywhere on the key, even at its edge), e: the word shows "the" and stays "the"
        val (x, y) = taps("the")
        val w = at('w')
        for (bt in listOf(doubleArrayOf(bk.cx, bk.cy), edgeUnderL, edgeBesideM)) {
            val r = decoder().decode(x, y, emptyList(), literalText = "the", bksp = listOf(BkspTap(2, w[0], w[1], 'w'.code, bt[0], bt[1])))
            assertEquals("the", r.output)
            assertFalse(r.bksp!!.wins)
        }
        // h o m, n (wrong), Backspace beside m, e: "home" stays although "m" is Backspace's neighbor
        val (x2, y2) = taps("home")
        val n = at('n')
        val r2 = decoder().decode(x2, y2, emptyList(), literalText = "home", bksp = listOf(BkspTap(3, n[0], n[1], 'n'.code, edgeBesideM[0], edgeBesideM[1])))
        assertEquals("home", r2.output)
    }

    @Test fun aTapDeepInsideBackspaceDoesNotRestoreAKnownWord() {
        // "he" typed, then l, then a Backspace in the middle of the key: the user meant to delete the l; "he" is a word and stays
        val (x, y) = taps("he")
        val l = at('l')
        val r = decoder().decode(x, y, emptyList(), literalText = "he", bksp = listOf(BkspTap(2, l[0], l[1], 'l'.code, bk.cx, bk.cy)))
        assertEquals("he", r.output)
    }

    @Test fun outOfReachTapsAreNotSearched() {
        val (x, y) = taps("heo")
        val l = at('l')
        val far = doubleArrayOf(bk.cx + bk.w / 2 - 0.02 * p, bk.cy + bk.h / 2 - 2.0)
        val d = decoder()
        assertFalse(d.bkspInReach(far[0], far[1]))
        assertTrue(d.bkspInReach(edgeUnderL[0], edgeUnderL[1]))
        val r = d.decode(x, y, emptyList(), literalText = "heo", bksp = listOf(BkspTap(2, l[0], l[1], 'l'.code, far[0], far[1])))
        assertEquals(1, r.bksp!!.considered); assertEquals(0, r.bksp!!.inReach)
        assertFalse(r.bksp!!.wins)
    }

    @Test fun atMostTwoBackspacesAreReadAndEachRestoresOneLetter() {
        val (x, y) = taps("heo")
        val l = at('l'); val q = at('q')
        val b = listOf(BkspTap(1, q[0], q[1], 'q'.code, bk.cx, bk.cy), BkspTap(1, q[0], q[1], 'q'.code, bk.cx, bk.cy),
            BkspTap(2, l[0], l[1], 'l'.code, edgeUnderL[0], edgeUnderL[1]))
        val r = decoder().decode(x, y, emptyList(), literalText = "heo", bksp = b)
        assertEquals(BkspTap.MAX, r.bksp!!.considered)
        assertEquals("hello", r.output)
    }
}
