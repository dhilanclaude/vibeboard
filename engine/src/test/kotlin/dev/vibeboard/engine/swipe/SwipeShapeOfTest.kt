// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.UnigramLm
import dev.vibeboard.engine.decode.CharModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [SwipeDecoder.shapeOf]: the shape score of any word for a trace, the same number the search's rescoring gives a listed word. */
class SwipeShapeOfTest {
    private val geo = KeyboardGeometry.standard()
    private val lex = Lexicon.of("hello" to 20000L, "help" to 9000L, "world" to 20000L, "paris" to 3000L, "jello" to 500L)

    private fun trace(word: String): SwipeTrace {
        val ks = SwipeKeys.pathKeys(word)!!
        val xs = ArrayList<Int>(); val ys = ArrayList<Int>(); val ts = ArrayList<Int>()
        var t = 0
        for (i in 0 until ks.size - 1) {
            val a = geo.byCode['a'.code + ks[i]]!!; val b = geo.byCode['a'.code + ks[i + 1]]!!
            val steps = maxOf(2, (Math.hypot(b.cx - a.cx, b.cy - a.cy) / 12).toInt())
            for (s in 0 until steps) { val f = s.toDouble() / steps; xs += Math.round(a.cx + f * (b.cx - a.cx)).toInt(); ys += Math.round(a.cy + f * (b.cy - a.cy)).toInt(); ts += t; t += 8 }
        }
        val e = geo.byCode['a'.code + ks.last()]!!
        xs += Math.round(e.cx).toInt(); ys += Math.round(e.cy).toInt(); ts += t
        return SwipeTrace(xs.toIntArray(), ys.toIntArray(), ts.toIntArray())
    }

    @Test fun theSameNumberAsTheRescoringOfAListedWord() {
        val dec = SwipeDecoder(lex, geo)
        val tr = trace("hello")
        val sl = assertNotNull(dec.shortlist(tr))
        val ll = dec.rescore(sl)
        val i = sl.words.indexOf("hello")
        assertTrue(i >= 0, "${sl.words}")
        assertEquals(ll[i], dec.shapeOf(tr, "hello")!!, 1e-9)
        val cands = dec.decode(tr, emptyList(), UnigramLm(lex, CharModel(lex.words)), 5)
        assertEquals("hello", cands[0].word)
        assertEquals(cands[0].logLik, dec.shapeOf(tr, "hello")!!, 1e-9)
    }

    @Test fun aWordFarFromTheTraceScoresFarLowerAndAWordWithoutAPathHasNone() {
        val dec = SwipeDecoder(lex, geo)
        val tr = trace("hello")
        val near = dec.shapeOf(tr, "hello")!!
        val far = dec.shapeOf(tr, "paris")!!
        assertTrue(far < near - 10, "near $near far $far")
        assertNull(dec.shapeOf(tr, "x2y"))
        assertNull(dec.shapeOf(SwipeTrace(intArrayOf(100, 101), intArrayOf(200, 200), intArrayOf(0, 8)), "hello"))   // a tap, not a swipe
    }
}
