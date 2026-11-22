// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.llm.ContextInfo
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.LlmStatus
import dev.vibeboard.llm.PredictResult
import dev.vibeboard.llm.ScoreInfo
import dev.vibeboard.llm.TokenScore
import dev.vibeboard.llm.WordScore
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The personal weight in the next-word pipeline (PredictController with a fake model): it replaces the history boost, and the log gets its code, never the word. */
@RunWith(RobolectricTestRunner::class)
class PersonalPredictTest {
    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }
    private val dict = Dictionary.PhonyDictionary("null")
    private val hist = Dictionary.PhonyDictionary(Dictionary.TYPE_USER_HISTORY)
    private val lex = Lexicon.of("lol" to 500L, "lmao" to 400L, "haha" to 300L, "ok" to 200L, "yes" to 100L)

    private class Run(predictor: Predictor) {
        var job: Triple<String, (List<TokenScore>) -> List<String>, (LlmOutcome<PredictResult>) -> Unit>? = null
        val posted = ArrayList<Runnable>()
        val preds = ArrayList<PredEvent>()
        var shown: SuggestedWords? = null
        val env = object : PredictEnv {
            override fun nowMs() = 1000L
            override fun postMain(r: Runnable) { posted.add(r) }
            override fun modelReady() = true
            override fun predictor(lead: String, capitalize: Boolean): Predictor = predictor
            override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { job = Triple(text, gather, done) }
        }
        val sink = object : PredictSink {
            override fun attachPred(eventId: Long, pred: PredEvent): Boolean { preds.add(pred); return true }
            override fun attachCtx(eventId: Long, ctx: ModelCtx) = true
            override fun tapPred(slot: Int) = true
            override fun timing(stage: String, ms: Float, n: Int) {}
        }
        val c = PredictController(env, sink)
    }

    private fun info(w: String, d: Dictionary) = SuggestedWordInfo(w, "", 100, SuggestedWordInfo.KIND_PREDICTION, d, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    /** the strip after the model answered (every word the same model score), middle slot first */
    private fun strip(personal: PersonalModel?): Pair<List<String?>, PredEvent> {
        val p = Predictor(PredictIndex(lex, IntArray(lex.size) { 3 }), flat, null, PredictConfig(), { personal })
        val r = Run(p)
        val shown = SuggestedWords(arrayListOf(info("lol", hist), info("ok", dict), info("yes", dict)), null, null, false, false, false, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
        assertTrue(r.c.onStripShown(StripRequest(shown, "That was funny ", false, null, { true }, { r.shown = it }, 5L)))
        val (_, gather, done) = assertNotNull(r.job)
        val ws = gather(listOf(TokenScore(3, -1f)))
        val res = PredictResult(ContextInfo(LlmStatus.OK, tokens = 20, tokensEvaluated = 3, prefixTokens = 6, words = 9), listOf(TokenScore(3, -1f)), ws,
            ScoreInfo(LlmStatus.OK, words = ws.map { WordScore(it, -1f, -3f, 1) }), 5.0, 1.0, 20.0)
        done(LlmOutcome.Done(res))
        r.posted.forEach { it.run() }
        return PredictController.slotWords(assertNotNull(r.shown)) to r.preds.last()
    }

    @Test fun theUsersOwnContinuationWinsByItsWeightAndTheLogHasOnlyNumbers() {
        val m = PersonalModel()
        repeat(4) { m.observe("was", null, null, 1); m.observe("funny", "was", null, 1); m.observe("haha", "funny", "was", 1) }
        val (slots, ev) = strip(m)
        val i = slots.indexOf("haha")
        assertTrue(i >= 0, "the user's continuation is shown: $slots")
        val s = assertNotNull(ev.slots[i])
        assertEquals(3, s.source)                         // a continuation of the personal store
        assertTrue(s.personal > 10, "capped weight above 1: ${s.personal}")
        assertTrue(ev.slots.filterNotNull().filter { it !== s }.all { it.personal == 0 }, "words the store has no counts for log 0")
    }

    @Test fun withoutTheStoreTheHistoryBoostDecidesAsBefore() {
        val (slots, ev) = strip(null)
        assertEquals("lol", slots[1], "the history prediction keeps the middle: $slots")
        assertTrue("haha" !in slots || ev.slots.filterNotNull().none { it.source == 3 })
        assertTrue(ev.slots.filterNotNull().all { it.personal == 0 })
    }
}
