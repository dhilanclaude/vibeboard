// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.CharModel
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.UnigramLm
import org.junit.Test
import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Performance guard: a 10-letter word against a 60,000-word lexicon with the app's beam (400), well under a generous bound on the JVM. */
class SwipeSpeedTest {
    @Test fun aTenLetterWordDecodesUnderAGenerousBound() {
        val rnd = Random(5)
        val words = LinkedHashSet<String>()
        words += "definitely"
        while (words.size < 60_000) { val n = 2 + rnd.nextInt(9); words += String(CharArray(n) { 'a' + rnd.nextInt(26) }) }
        val list = words.toList()
        val lex = Lexicon(list.toTypedArray(), LongArray(list.size) { if (it == 0) 5000L else 1L + rnd.nextInt(1000) })
        val geo = KeyboardGeometry.standard()
        val d = SwipeDecoder(lex, geo, SwipeParams().also { it.beam = 400 })
        val lm = UnigramLm(lex, CharModel(lex.words))
        val ks = SwipeKeys.pathKeys("definitely")!!
        val xs = ArrayList<Int>(); val ys = ArrayList<Int>()
        for (i in 0 until ks.size - 1) {
            val a = geo.byCode['a'.code + ks[i]]!!; val b = geo.byCode['a'.code + ks[i + 1]]!!
            val steps = maxOf(2, (Math.hypot(b.cx - a.cx, b.cy - a.cy) / 12).toInt())
            for (s in 0 until steps) {
                val f = s.toDouble() / steps
                xs += Math.round(a.cx + f * (b.cx - a.cx) + 4 * rnd.nextGaussian()).toInt(); ys += Math.round(a.cy + f * (b.cy - a.cy) + 4 * rnd.nextGaussian()).toInt()
            }
        }
        val e = geo.byCode['a'.code + ks.last()]!!
        xs += e.cx.toInt(); ys += e.cy.toInt()
        val t = SwipeTrace(xs.toIntArray(), ys.toIntArray(), IntArray(xs.size) { it * 8 })
        repeat(5) { d.decode(t, emptyList(), lm, 3) }
        val scale = dev.vibeboard.testing.LoadScale.span()
        var top = ""
        val t0 = System.nanoTime()
        repeat(10) { top = d.decode(t, emptyList(), lm, 3).first().word }
        val ms = (System.nanoTime() - t0) / 1e6 / 10
        assertEquals("definitely", top)
        assertTrue(ms < scale.bound(100.0), "$ms ms per decode (bound ${scale.bound(100.0)} ms)")
    }
}
