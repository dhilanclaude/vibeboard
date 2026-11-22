// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import org.junit.Test
import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SwipeSimTest {
    private val geo = KeyboardGeometry.standard()
    private val lex = Lexicon.of("hello" to 50, "help" to 80, "world" to 60, "word" to 70, "the" to 1000, "they" to 300, "quiet" to 30,
        "keyboard" to 20, "typing" to 25, "swipe" to 15, "about" to 200, "abbot" to 2)

    @Test fun simulatedTracesLookLikeTouchInput() {
        val t = assertNotNull(SimSwiper().swipe("keyboard", geo, Random(1)))
        assertTrue(t.size > 20)
        for (i in 1 until t.size) assertTrue(t.times[i] >= t.times[i - 1])
        assertTrue(t.durationMs in 300..3000, "duration ${t.durationMs}")
        val k = geo.byCode['k'.code]!!
        assertTrue(Math.hypot(t.xs[0] - k.cx, t.ys[0] - k.cy) < 108, "starts near k")
        assertEquals(null, SimSwiper().swipe("a", geo, Random(1)))
    }

    @Test fun decoderReadsLowNoiseSimulatedSwipes() {
        val d = SwipeDecoder(lex, geo)
        val sw = SimSwiper().scaled(0.5)
        val rnd = Random(2)
        var ok = 0; var n = 0
        for (rep in 0 until 5) for (w in lex.words) {
            val t = sw.swipe(w, geo, rnd) ?: continue
            n++
            if (d.decode(t, emptyList(), dev.vibeboard.engine.decode.UnigramLm(lex, dev.vibeboard.engine.decode.CharModel(lex.words)), 1).firstOrNull()?.word == w) ok++
        }
        assertTrue(ok >= n * 0.9, "$ok of $n")
    }

    @Test fun glideBaselineFindsTheWord() {
        val g = GlideBaseline(lex, geo)
        val t = assertNotNull(SimSwiper().scaled(0.3).swipe("hello", geo, Random(3)))
        val c = assertNotNull(g.candidates(t))
        val best = c.idx.indices.minByOrNull { c.dist[it] }!!
        assertEquals("hello", lex.words[c.idx[best]])
    }
}
