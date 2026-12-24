// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PersonalState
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
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The reported case: the suggestions sometimes switch from the appropriate ones to generic ones right after the central suggestion is picked, only the first time every
 * so often. The model's pass reads the personal store once; when the store is not read from its file yet (the first pick after the keyboard started), or a write holds
 * it, the pass has none of the user's words and ranks generic ones first. A pass without the store must never replace a strip that shows the user's words: they stay,
 * the pass is asked again when the store may be back, and the counters (numbers only) say how often. Synthetic words only.
 */
@RunWith(RobolectricTestRunner::class)
class PersonalAvailabilityStripTest {
    private class Env : PredictEnv {
        var now = 1000L
        val posted = ArrayList<Runnable>()
        class Job(val gather: (List<TokenScore>) -> List<String>, val done: (LlmOutcome<PredictResult>) -> Unit)
        val jobs = ArrayList<Job>()
        lateinit var predictor: Predictor
        /** what [whenPersonalMayBeBack] does: the runnables it was given (null: answer false, nothing to wait for) */
        var waiters: ArrayList<Runnable>? = ArrayList()
        val states = ArrayList<PersonalState>()
        override fun nowMs() = now
        override fun postMain(r: Runnable) { posted.add(r) }
        override fun modelReady() = true
        override fun predictor(lead: String, capitalize: Boolean): Predictor? = predictor
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { jobs.add(Job(gather, done)) }
        override fun whenPersonalMayBeBack(state: PersonalState, tries: Int, r: Runnable): Boolean { states.add(state); val w = waiters ?: return false; w.add(r); return true }
        fun runPosted() { val p = ArrayList(posted); posted.clear(); p.forEach { it.run() } }
    }

    private class Sink : PredictSink {
        val counts = ArrayList<String>()
        override fun attachPred(eventId: Long, pred: PredEvent) = true
        override fun attachCtx(eventId: Long, ctx: ModelCtx) = true
        override fun tapPred(slot: Int) = true
        override fun timing(stage: String, ms: Float, n: Int) {}
        override fun count(metric: String) { counts.add(metric) }
    }

    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }
    private val lex = Lexicon.of("the" to 5000L, "and" to 4000L, "you" to 3000L, "so" to 2000L, "purple" to 20L, "monkey" to 20L, "great" to 300L, "lmao" to 50L)
    private val hist = Dictionary.PhonyDictionary(Dictionary.TYPE_USER_HISTORY)
    private lateinit var env: Env
    private lateinit var sink: Sink
    private lateinit var c: PredictController
    private var shownSet: SuggestedWords? = null
    private var shownCount = 0
    private lateinit var m: PersonalModel
    /** the pipeline's view of the store: absent while "not loaded", and why */
    private var storeIn: PersonalModel? = null
    private var why: PersonalState? = null

    private fun store(): PersonalModel {
        val pm = PersonalModel()
        repeat(6) { val w = "that was great lmao purple monkey".split(' '); for (i in w.indices) pm.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), 480_000L) }
        return pm
    }

    private fun info(w: String, d: Dictionary) = SuggestedWordInfo(w, "", 100, SuggestedWordInfo.KIND_PREDICTION, d, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    @BeforeTest fun setUp() {
        env = Env(); sink = Sink(); c = PredictController(env, sink); shownSet = null; shownCount = 0
        m = store(); storeIn = m; why = null
        env.predictor = Predictor(PredictIndex(lex, IntArray(lex.size) { it }), flat, null, PredictConfig(personalWaitMs = 0L), { storeIn }, { PersonalPredict.WITH_MODEL }, personalState = { why }) { it }
    }

    /** the model's answer: generic words high, the user's follower 9 nats behind (as in the reported case) */
    private fun answer(ms: Long) {
        val lp = mapOf("the" to -2.0, "and" to -2.5, "you" to -3.0, "so" to -3.2, "purple" to -11.0, "great" to -6.0, "lmao" to -4.0)
        val job = env.jobs.removeAt(0)
        val ws = job.gather((0..7).map { TokenScore(it, -1f - it * 0.1f) })
        val scores = ws.map { WordScore(it, -1f, (lp[it.lowercase()] ?: -9.0).toFloat(), 1) }
        val res = PredictResult(ContextInfo(LlmStatus.OK, tokens = 20, tokensEvaluated = 3, prefixTokens = 0, words = 9), emptyList(), ws, ScoreInfo(LlmStatus.OK, words = scores), 5.0, 1.0, 20.0)
        job.done(LlmOutcome.Done(res))
        env.now += ms
        env.runPosted()
    }

    /** the keyboard's own strip after "so funny lmao ": the user's history word alone, in the middle */
    private fun keyboardStrip(): SuggestedWords = SuggestedWords(arrayListOf(info("purple", hist)), null, null, false, false, false, InputStyle.PREDICTION, 1)

    private fun request(strip: SuggestedWords) = c.onStripShown(StripRequest(strip, "so funny lmao ", false, null, { true }, { shownSet = it; shownCount++ }, 1L))

    private fun strip() = PredictController.slotWords(shownSet ?: keyboardStrip())

    /** the first pick after the keyboard started: the store is not read from its file yet. The pass must not replace the strip; when the store is loaded it is asked again. */
    @Test fun theFirstPickBeforeTheStoreIsLoadedKeepsTheUsersWordAndIsAskedAgainWhenItIs() {
        storeIn = null; why = PersonalState.LOADING
        assertTrue(request(keyboardStrip()))
        answer(90)
        assertNull(shownSet, "nothing was drawn: the pass had none of the user's words, the strip keeps its history word")
        assertEquals(listOf(PersonalState.LOADING), env.states)
        assertTrue("pred.evidence_loading" in sink.counts && "pred.hold_kept" in sink.counts && "pred.hold_retry" in sink.counts, sink.counts.toString())
        assertTrue(sink.counts.none { it == "pred.hold_final" })
        // the store is read: the waiting pass runs again, with the whole store, and keeps the personal follower in the middle
        storeIn = m; why = null
        env.waiters!!.single().run()
        env.runPosted()
        answer(70)
        val slots = strip()
        assertEquals("purple", slots[1], "the personal follower keeps the middle")
        assertEquals(setOf("the", "and"), setOf(slots[0], slots[2]), "generic words fill the free slots")
        assertTrue("pred.evidence_ready" in sink.counts && "pred.hold_retry_informed" in sink.counts, sink.counts.toString())
    }

    /** the same moment, and the store is still not there at the last try: the user's word stays where it is and the pass fills the free slots */
    @Test fun aStoreThatDoesNotComeBackKeepsTheUsersWordAndTheLastPassFillsTheRest() {
        storeIn = null; why = PersonalState.LOADING
        env.waiters = null   // nothing to wait for (the first read ended without a store)
        assertTrue(request(keyboardStrip()))
        answer(90)
        val slots = strip()
        assertEquals("purple", slots[1], "the history word stays in the middle although the pass ranks it far down")
        assertEquals(setOf("the", "and"), setOf(slots[0], slots[2]))
        assertEquals(1, shownCount)
        assertTrue("pred.hold_final" in sink.counts && "pred.hold_retry" !in sink.counts, sink.counts.toString())
    }

    /** a write holds the store (a compaction, the merge after the load) while the pass reads it: partial evidence, the strip is held and the pass repeated */
    @Test fun aWriteInProgressHoldsTheStripAndThePassIsRepeatedWhenItEnds() {
        val held = CountDownLatch(1); val release = CountDownLatch(1)
        val writer = thread { m.writeForTest { held.countDown(); release.await() } }
        held.await()
        try {
            assertTrue(request(keyboardStrip()))
            answer(90)
            assertNull(shownSet, "the busy pass drew nothing")
            assertEquals(listOf(PersonalState.BUSY), env.states)
            assertTrue("pred.evidence_busy" in sink.counts && "pred.hold_kept" in sink.counts, sink.counts.toString())
        } finally { release.countDown(); writer.join() }
        env.waiters!!.single().run(); env.runPosted()
        answer(60)
        assertEquals("purple", strip()[1])
        assertTrue("pred.evidence_ready" in sink.counts && "pred.hold_retry_informed" in sink.counts, sink.counts.toString())
    }

    /** the pass is repeated at most twice; the third has to draw, still with the history word in its slot */
    @Test fun theRepeatsAreBoundedAndTheLastOneDraws() {
        storeIn = null; why = PersonalState.LOADING
        assertTrue(request(keyboardStrip()))
        answer(80)                                  // held, try 1
        env.waiters!!.removeAt(0).run(); env.runPosted(); answer(80)   // held, try 2
        env.waiters!!.removeAt(0).run(); env.runPosted(); answer(80)   // the third: nothing more to wait for
        assertEquals("purple", strip()[1])
        assertEquals(2, sink.counts.count { it == "pred.hold_retry" })
        assertEquals(1, sink.counts.count { it == "pred.hold_final" })
        assertEquals(3, sink.counts.count { it == "pred.evidence_loading" })
        assertTrue(env.waiters!!.isEmpty() && env.jobs.isEmpty())
    }

    /** a later pass (the second one the neutral strip schedules) loses the race with a write: the strip an earlier, informed pass drew is not replaced by it */
    @Test fun aLatePassWithoutTheStoreNeverReplacesTheStripAnInformedPassDrew() {
        assertTrue(request(keyboardStrip()))
        answer(90)
        assertEquals("purple", strip()[1], "the first pass is informed")
        val drawn = assertNotNull(shownSet)
        val count = shownCount
        // the second pass reads the strip as it is now (made by the model stage: purple comes from the store); the store is busy for it
        why = PersonalState.LOADING; storeIn = null
        env.waiters = null
        assertTrue(request(drawn))
        answer(90)
        assertEquals("purple", strip()[1], "its generic ranking does not take the slot")
        assertEquals(count, shownCount, "and draws nothing")
    }

    /** where the store is not used on purpose (switched off here) nothing changes: the pass is not held and the counters say so */
    @Test fun aStoreThatIsOffByTheUsersChoiceIsNotAWaitedForState() {
        storeIn = null; why = PersonalState.OFF
        assertTrue(request(keyboardStrip()))
        answer(90)
        assertTrue(env.states.isEmpty(), "no hold, no repeat")
        assertTrue("pred.evidence_off" in sink.counts && sink.counts.none { it.startsWith("pred.hold_") }, sink.counts.toString())
        assertFalse(PredictController.slotWords(assertNotNull(shownSet)).contains("purple"), "as before: the history boost alone does not beat the model's generic words")
    }

    /** a touch or a typed key between the pass and its repeat voids the repeat */
    @Test fun aRepeatIsDroppedWhenSomethingWasTypedMeanwhile() {
        storeIn = null; why = PersonalState.LOADING
        var current = true
        assertTrue(c.onStripShown(StripRequest(keyboardStrip(), "so funny lmao ", false, null, { current }, { shownSet = it; shownCount++ }, 1L)))
        answer(90)
        current = false
        storeIn = m; why = null
        env.waiters!!.single().run(); env.runPosted()
        assertTrue(env.jobs.isEmpty(), "no new request for a strip that is gone")
        assertNull(shownSet)
    }
}
