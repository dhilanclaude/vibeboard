// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.predict

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import kotlin.math.exp
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The one ranking of the next word with the model: the mixture of the pipeline's own probabilities and the user's words ([PersonalPredictParams.mix]). */
class OneRankingTest {
    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }
    private val lex = Lexicon.of("the" to 5000L, "and" to 4000L, "you" to 3000L, "purple" to 20L, "monkey" to 20L, "great" to 300L, "lmao" to 50L)
    private val index = PredictIndex(lex, IntArray(lex.size) { it })

    private fun store(vararg sentences: String): PersonalModel {
        val m = PersonalModel()
        for (s in sentences) { val w = s.split(' '); for (i in w.indices) m.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), 480_000L) }
        return m
    }

    /** the model's whole-word log-probabilities: generic words high, the user's follower very low */
    private val modelLp = mapOf("the" to -2.0, "and" to -2.5, "you" to -3.0, "purple" to -11.0, "monkey" to -12.0, "great" to -6.0, "lmao" to -9.0)

    private fun ranked(p: Predictor, hb: List<HbCand>, lp: Map<String, Double> = modelLp): List<Ranked> {
        val c = p.gather(listOf("lmao"), hb, listOf(TokenLp(0, -2f)))
        return p.rank(c, DoubleArray(c.size) { lp[c[it].key] ?: Double.NEGATIVE_INFINITY }, 10)
    }

    @Test fun aFollowerTheUserTypedOftenStaysFirstAndGenericWordsFillTheOtherSlots() {
        val m = store(*Array(6) { "that was great lmao purple monkey" })
        val hb = listOf(HbCand("purple", true), HbCand("the", false), HbCand("and", false), HbCand("you", false), HbCand("great", false))
        val on = Predictor(index, flat, null, PredictConfig(), { m }, { PersonalPredict.WITH_MODEL }) { it }
        val top = ranked(on, hb).map { it.display }
        assertEquals("purple", top[0], "six times after lmao: the user's word leads")
        assertEquals(listOf("the", "and"), top.subList(1, 3), "the model's generic words fill the other slots")
        // the old rule (the store's weight, capped at 50x, as a factor on the model's probability): the generic words win
        val old = Predictor(index, flat, null, PredictConfig(), { m }, { PersonalPredictParams(blend = false) }) { it }
        assertTrue(ranked(old, hb).take(3).none { it.display == "purple" }, "the capped weight cannot lift a word 9 nats behind")
    }

    @Test fun theStoresShareGrowsWithItsEvidenceForTheContext() {
        val hb = listOf(HbCand("purple", true), HbCand("the", false))
        fun lambdaAfter(n: Int): Double {
            val m = store(*Array(n) { "lmao purple" }, "so great", "so great")
            val p = Predictor(index, flat, null, PredictConfig(), { m }, { PersonalPredict.WITH_MODEL }) { it }
            return ranked(p, hb).first().lambda
        }
        val l1 = lambdaAfter(1); val l3 = lambdaAfter(3); val l12 = lambdaAfter(12)
        assertTrue(l1 > 0 && l1 < l3 && l3 < l12 && l12 < PersonalPredict.MIX_LAMBDA_MAX, "lambda = max c / (c + k): $l1 $l3 $l12")
        assertEquals(PersonalPredict.MIX_LAMBDA_MAX * 3 / (3 + PersonalPredict.MIX_K), l3, 0.02)
    }

    @Test fun withoutEvidenceForTheContextTheRankingIsTheOldOne() {
        val m = store("so great", "so great", "we met", "we met")
        val hb = listOf(HbCand("the", false), HbCand("you", false))
        val mix = Predictor(index, flat, null, PredictConfig(), { m }, { PersonalPredict.WITH_MODEL }) { it }
        val old = Predictor(index, flat, null, PredictConfig(), { m }, { PersonalPredictParams(blend = false) }) { it }
        assertEquals(ranked(old, hb).map { it.display }, ranked(mix, hb).map { it.display })
        assertTrue(ranked(mix, hb).all { it.lambda == 0.0 && it.bgP.isNaN() })
    }

    @Test fun theMixtureIsAProbabilityWithTheModelsMassOnTheCandidates() {
        val m = store(*Array(4) { "lmao purple" }, "so great", "so great")
        val p = Predictor(index, flat, null, PredictConfig(), { m }, { PersonalPredict.WITH_MODEL }) { it }
        val r = ranked(p, listOf(HbCand("purple", true), HbCand("the", false)))
        val lam = r.first().lambda
        for (x in r) assertEquals(ln((1 - lam) * x.bgP + lam * x.userP), x.score, 1e-9)
        val mass = r.filter { it.modelLp.isFinite() }.sumOf { exp(it.modelLp) }
        assertEquals(mass, r.sumOf { it.bgP }, 1e-9, "the background keeps the model's mass on the candidates")
    }

    @Test fun aWordOfTheUserThatTheModelCannotScoreIsKept() {
        val m = store(*Array(5) { "lmao purple" }, "so great", "so great")
        val p = Predictor(index, flat, null, PredictConfig(), { m }, { PersonalPredict.WITH_MODEL }) { it }
        val r = ranked(p, listOf(HbCand("purple", true), HbCand("the", false)), modelLp - "purple")
        assertEquals("purple", r.first().display, "lambda P_user alone")
        assertTrue(!r.first().modelLp.isFinite())
    }
}
