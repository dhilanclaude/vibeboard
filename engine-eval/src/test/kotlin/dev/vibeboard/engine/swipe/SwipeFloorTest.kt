// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.FloorLm
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import org.junit.Test
import java.util.Random
import kotlin.test.assertTrue

/** "lol" (out to o and back to l) against the n-gram's view of it: the language model's floor, not the path scoring, decides (docs/engine-decoder.md, swipe floor). */
class SwipeFloorTest {
    private val geo = KeyboardGeometry.standard()
    private val lex = Lexicon.of("lol" to 300, "look" to 400, "loop" to 300, "pop" to 300, "kill" to 200, "pool" to 200, "ok" to 500, "lot" to 300, "the" to 5000, "of" to 3000)

    /** the asset at the start of a message: every word at its unigram, except "lol", which it has no counts for (far below) */
    private val asset = object : LanguageModel {
        override val name = "asset"
        override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) {
            val i = lex.indexOf(candidates[it]); if (i < 0) -40.0 else if (candidates[it] == "lol") lex.lp[i] - 6.0 else lex.lp[i]
        }
    }

    private fun share(word: String, lm: LanguageModel, n: Int = 120): Double {
        val d = SwipeDecoder(lex, geo)
        val sw = SimSwiper().scaled(1.5).also { it.cutMax = 0.4 }
        val rnd = Random(7)
        var ok = 0
        for (i in 0 until n) { val t = sw.swipe(word, geo, rnd) ?: continue; if (d.decode(t, emptyList(), lm, 1).firstOrNull()?.word == word) ok++ }
        return ok.toDouble() / n
    }

    @Test fun theFloorLetsALolSwipeWin() {
        val before = share("lol", asset)
        val after = share("lol", FloorLm(asset, lex, null, FloorLm.SWIPE_MARGIN))
        assertTrue(after >= 0.85, "with the floor $after")
        assertTrue(after >= before + 0.3, "before $before, after $after")
    }

    @Test fun theFloorDoesNotCostTheOrdinaryWordsOfTheSameShapeFamily() {
        val floored = FloorLm(asset, lex, null, FloorLm.SWIPE_MARGIN)
        for (w in listOf("look", "loop", "pop", "ok")) assertTrue(share(w, floored) >= share(w, asset) - 0.05, w)
    }
}
