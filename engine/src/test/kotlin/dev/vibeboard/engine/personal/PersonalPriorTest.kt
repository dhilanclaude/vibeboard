// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import dev.vibeboard.engine.decode.CharModel
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.SubtreeMass
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.engine.decode.UnigramLm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The key prior on a decoder whose language model carries the personal weight (synthetic counts). */
class PersonalPriorTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of("the" to 5000L, "cat" to 300L, "car" to 250L, "zebra" to 20L, "dog" to 280L, "is" to 1900L, "a" to 2600L, "big" to 400L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)

    private fun prior(lm: dev.vibeboard.engine.decode.LanguageModel, ctx: List<String>) =
        Decoder(lex, model, lm).keyPrior(DoubleArray(0), DoubleArray(0), ctx, SubtreeMass.of(lm, lex, chars), KeyPriorParams())

    @Test fun aPersonalContinuationRaisesItsFirstLettersPrior() {
        val store = PersonalModel()
        repeat(40) { store.observe("the", null, null, 1000L); store.observe("zebra", "the", null, 1000L) }   // this user often follows "the" with "zebra"
        val plm = PersonalLm(uni, { w -> uni.lp(w) }, lex) { store }
        val off = PersonalLm(uni, { w -> uni.lp(w) }, lex) { null }     // the store switched off
        val z = 'z'.code
        val withStore = prior(plm, listOf("the")).prob(z)
        val without = prior(off, listOf("the")).prob(z)
        assertTrue(withStore > 2 * without, "P(z | the) with the store $withStore, without $without")
        // the store off is the background exactly
        assertEquals(prior(uni, listOf("the")).prob(z), without, 1e-12)
        // another context: nothing personal, nothing changes
        assertEquals(prior(uni, listOf("is")).prob(z), prior(plm, listOf("is")).prob(z), 1e-9)
    }
}
