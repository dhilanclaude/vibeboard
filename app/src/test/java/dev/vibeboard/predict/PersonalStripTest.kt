// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.NgramAssetFromCounts
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.PredictResult
import dev.vibeboard.llm.TokenScore
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.ln
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The personal predictions on the strip without the model (PredictController with fakes): when the strip changes, and when it must not. */
@RunWith(RobolectricTestRunner::class)
class PersonalStripTest {
    private class Env : PredictEnv {
        var ready = false
        var table: PersonalTable? = null
        var predictor: Predictor? = null
        val jobs = ArrayList<String>()
        override fun nowMs() = 1000L
        override fun postMain(r: Runnable) { r.run() }
        override fun modelReady() = ready
        override fun predictor(lead: String, capitalize: Boolean): Predictor? = predictor
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { jobs.add(text) }
        override fun personalTable(): PersonalTable? = table
        var defer = false
        val personalJobs = ArrayList<Runnable>()
        val personalThreads = ArrayList<Thread>()
        override fun runPersonal(job: Runnable) { if (defer) personalJobs.add(job) else { personalThreads.add(Thread.currentThread()); job.run() } }
    }

    private class Sink : PredictSink {
        val preds = ArrayList<PredEvent>()
        override fun attachPred(eventId: Long, pred: PredEvent): Boolean { preds.add(pred); return true }
        override fun attachCtx(eventId: Long, ctx: ModelCtx): Boolean = true
        override fun tapPred(slot: Int): Boolean = true
        val timings = ArrayList<Pair<String, Int>>()
        override fun timing(stage: String, ms: Float, n: Int) { timings.add(stage to n) }
    }

    private val dict = Dictionary.PhonyDictionary("null")
    private val lex = Lexicon.of("lmao" to 400L, "you" to 800L, "yes" to 100L, "ok" to 90L, "no" to 80L, "xd" to 5L, "zzq" to 5L)
    private val followers = AssetFollowers(NgramAsset.read(NgramAssetFromCounts.build(listOf("lmao", "you", "yes", "ok", "no", "xd", "zzq"),
        mapOf(Pair("lmao", "you") to 10, Pair("lmao", "yes") to 4, Pair("lmao", "ok") to 3, Pair("lmao", "no") to 2))))
    private val tableLm = object : LanguageModel { override val name = "t"; override fun score(context: List<String>, candidates: List<String>) =
        DoubleArray(candidates.size) { when (candidates[it]) { "you" -> ln(0.5); "yes" -> ln(0.2); "ok" -> ln(0.1); "no" -> ln(0.05); else -> ln(0.001) } } }
    private lateinit var env: Env
    private lateinit var sink: Sink
    private lateinit var c: PredictController
    private var shownSet: SuggestedWords? = null
    private var current = true

    private fun store(vararg sentences: String): PersonalModel {
        val m = PersonalModel()
        for (s in sentences) { val w = s.split(' '); for (i in w.indices) m.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), 480_000L) }
        return m
    }
    private fun info(w: String) = SuggestedWordInfo(w, "", 100, SuggestedWordInfo.KIND_PREDICTION, dict, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
    private fun words(vararg w: String) = SuggestedWords(ArrayList(w.map { info(it) }), null, null, false, false, false, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
    private fun table(m: PersonalModel) = PersonalTable(m, PersonalPredict.WITHOUT_MODEL, tableLm, lex, followers)
    private fun start(text: String = "lmao ", blocked: ((String) -> Boolean)? = null, modelAllowed: Boolean = true) =
        c.onStripShown(StripRequest(words("you", "yes", "ok"), text, false, blocked, { current }, { shownSet = it }, 77L), modelAllowed)

    @BeforeTest fun setUp() { env = Env(); sink = Sink(); c = PredictController(env, sink); shownSet = null; current = true }

    @Test fun withoutTheModelTheUsersRepeatedWordJoinsTheStrip() {
        env.table = table(store("lmao xd", "lmao xd", "lmao xd"))
        assertFalse(start(), "no model request")
        // HeliBoard: you (middle), yes (left), ok (right); the store puts xd first: you and yes keep their slots, xd takes the free one
        assertEquals(listOf("yes", "you", "xd"), PredictController.slotWords(assertNotNull(shownSet)))
        val ev = sink.preds.last()
        assertEquals(1, ev.arrival)
        assertEquals(3, ev.slots[2]!!.source, "the personal store")
        assertTrue(ev.slots[2]!!.personal > 10)
        assertNull(ev.slots[2]!!.score, "no model scores")
    }

    @Test fun theRankingRunsOnTheWorkerIsTimedAndALateResultIsDropped() {
        env.table = table(store("lmao xd", "lmao xd", "lmao xd"))
        env.defer = true
        start()
        assertNull(shownSet, "HeliBoard's strip stays until the ranking is in")
        assertTrue(env.personalThreads.isEmpty(), "nothing ranked on the calling (main) thread")
        env.personalJobs.removeAt(0).run()
        assertEquals("xd", PredictController.slotWords(assertNotNull(shownSet))[2])
        val t = sink.timings.single { it.first == PredictController.STAGE_PERSONAL }
        assertTrue(t.second >= 5, "n = candidates scored (HeliBoard's three, the store's one, the n-gram's followers)")
        // something was typed before the ranking came back: the strip is not touched, the cost is still timed
        shownSet = null
        start(); current = false
        env.personalJobs.removeAt(0).run()
        assertNull(shownSet)
        assertEquals(2, sink.timings.count { it.first == PredictController.STAGE_PERSONAL })
        // a newer request voids the older one; a touch that went down voids it too
        current = true
        start(); start()
        env.personalJobs.removeAt(0).run(); assertNull(shownSet, "an older ranking never replaces the strip")
        env.personalJobs.removeAt(0).run(); assertNotNull(shownSet)
        shownSet = null
        start(); c.onTouch(PredictController.ACTION_DOWN, 1)
        env.personalJobs.removeAt(0).run(); assertNull(shownSet)
    }

    @Test fun nothingChangesWhenTheStoreHasNothingOnTheContext() {
        env.table = table(store("so ok", "so ok", "so ok"))
        start()
        assertNull(shownSet); assertTrue(sink.preds.isEmpty())
        // a sentence start or the start of a field: the store holds no sentence starts
        start("Hi. ")
        assertNull(shownSet)
    }

    @Test fun aWordTypedOnceIsNeverShown() {
        env.table = table(store("lmao zzq", "so ok", "so ok"))
        start()
        assertNull(shownSet)
        env.table = table(store("lmao zzq", "lmao xd", "lmao xd", "lmao zzq2"))
        start()
        val shown = PredictController.slotWords(assertNotNull(shownSet))
        assertTrue("xd" in shown); assertFalse("zzq" in shown); assertFalse("zzq2" in shown)
    }

    @Test fun switchedOffOrNoStoreOrBlocked() {
        env.table = null   // the switch is off, or the store is not usable in this field (password, incognito, no learning, e-mail), or no n-gram
        start(); assertNull(shownSet)
        env.table = table(store("lmao xd", "lmao xd", "lmao xd"))
        start(blocked = { it == "xd" }); assertNull(shownSet, "the offensive-word filter applies to the store's words")
        start("lmao xd"); assertNull(shownSet, "a word is being typed: not a next-word position")
    }

    @Test fun theModelPathIsUsedWhenTheModelIsReady() {
        env.table = table(store("lmao xd", "lmao xd", "lmao xd"))
        env.ready = true
        env.predictor = Predictor(PredictIndex(lex, IntArray(lex.size) { 3 }), tableLm, null, PredictConfig())
        assertTrue(start(), "the model request is made")
        assertNull(shownSet, "the strip waits for the model's answer")
        assertEquals(1, env.jobs.size)
        // the model's switch off: the strip without the model
        assertFalse(start(modelAllowed = false))
        assertEquals(1, env.jobs.size)
        assertTrue("xd" in PredictController.slotWords(assertNotNull(shownSet)))
        // the model ready but its index not built yet: the strip without the model
        shownSet = null; env.predictor = null
        assertFalse(start())
        assertTrue("xd" in PredictController.slotWords(assertNotNull(shownSet)))
    }
}
