// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals

/** A candidate the caller adds with a prior (a learned correction of the typed string). Synthetic words. */
class DecoderExtraTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of("the" to 5000L, "and" to 2700L, "wont" to 300L, "won't" to 200L, "shell" to 400L, "she'll" to 300L, "cat" to 300L)
    private val chars = CharModel(lex.words)
    private fun decoder() = Decoder(lex, model, UnigramLm(lex, chars), DecoderParams(apostropheMargin = 2.0))
    private fun type(word: String): Pair<DoubleArray, DoubleArray> {
        val pts = word.map { c -> geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) } }
        return Pair(DoubleArray(pts.size) { pts[it][0] }, DoubleArray(pts.size) { pts[it][1] })
    }

    @Test fun aPriorTipsAnApostropheVariantOnlyWhenItIsLargeEnough() {
        val (x, y) = type("wont")
        assertEquals("wont", decoder().decode(x, y, emptyList()).output, "without the pair the literal stays (it is the more frequent word)")
        assertEquals("wont", decoder().decode(x, y, emptyList(), literalText = "wont", extra = "won't" to 0.0).output, "no preference: nothing changes")
        assertEquals("won't", decoder().decode(x, y, emptyList(), literalText = "wont", extra = "won't" to 2.9).output, "a clear share of corrections")
        assertEquals("wont", decoder().decode(x, y, emptyList(), literalText = "wont", extra = "won't" to -2.9).output)
    }

    @Test fun aCandidateOutsideTheLexiconIsAddedWhenItHasOneLetterPerTouch() {
        val (x, y) = type("cqt")
        val plain = decoder().decode(x, y, emptyList(), literalText = "cqt")
        assertEquals(false, plain.ranked.any { it.text == "cqz" })
        val r = decoder().decode(x, y, emptyList(), literalText = "cqt", extra = "cqz" to 1.0)
        assertEquals(true, r.ranked.any { it.text == "cqz" }, "added with its touch likelihood")
        // a candidate of another length is not added (no touch likelihood for it)
        val r2 = decoder().decode(x, y, emptyList(), literalText = "cqt", extra = "cqtzz" to 3.0)
        assertEquals(false, r2.ranked.any { it.text == "cqtzz" })
    }
}
