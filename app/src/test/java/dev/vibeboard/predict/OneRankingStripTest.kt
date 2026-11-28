// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.Ranked
import dev.vibeboard.engine.predict.TableRanked
import dev.vibeboard.inspect.SuggestInspector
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
import kotlin.test.AfterTest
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
 * The reported case: a word the user typed several times after "lmao" is on the keyboard's own strip (its history); the model's answer comes a moment
 * later. With one ranking it keeps that word (no visible flip of its slot), the hold draws the strip once, and the inspector's page and counters see it.
 */
@RunWith(RobolectricTestRunner::class)
class OneRankingStripTest {
    private class Env : PredictEnv {
        var now = 1000L
        val posted = ArrayList<Runnable>()
        class Job(val gather: (List<TokenScore>) -> List<String>, val done: (LlmOutcome<PredictResult>) -> Unit)
        val jobs = ArrayList<Job>()
        lateinit var predictor: Predictor
        var releases = 0
        override fun nowMs() = now
        override fun postMain(r: Runnable) { posted.add(r) }
        override fun modelReady() = true
        override fun predictor(lead: String, capitalize: Boolean): Predictor? = predictor
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { jobs.add(Job(gather, done)) }
        override fun released() { releases++ }
        fun runPosted() { val p = ArrayList(posted); posted.clear(); p.forEach { it.run() } }
    }

    private class Sink : PredictSink {
        val stages = ArrayList<String>()
        val counts = ArrayList<String>()
        override fun attachPred(eventId: Long, pred: PredEvent) = true
        override fun attachCtx(eventId: Long, ctx: ModelCtx) = true
        override fun tapPred(slot: Int) = true
        override fun timing(stage: String, ms: Float, n: Int) {}
        override fun count(metric: String) { counts.add(metric) }
        override fun inspectOn() = true
        override fun inspect(stage: String, outcome: String, ms: Float, ranked: List<Ranked>?, table: List<TableRanked>?, arranged: List<String?>?) {
            stages.add("$stage:$outcome")
            SuggestInspector.stage(SuggestInspector.StageResult(stage, outcome, ms, ranked, table, arranged))
        }
    }

    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }
    private val lex = Lexicon.of("the" to 5000L, "and" to 4000L, "you" to 3000L, "so" to 2000L, "purple" to 20L, "monkey" to 20L, "great" to 300L, "lmao" to 50L)
    private val hist = Dictionary.PhonyDictionary(Dictionary.TYPE_USER_HISTORY)
    private val dict = Dictionary.PhonyDictionary("main")
    private lateinit var env: Env
    private lateinit var sink: Sink
    private lateinit var c: PredictController
    private var shownSet: SuggestedWords? = null
    private val counted = ArrayList<String>()
    private var clock = 0L

    private fun store(vararg sentences: String): PersonalModel {
        val m = PersonalModel()
        for (s in sentences) { val w = s.split(' '); for (i in w.indices) m.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), 480_000L) }
        return m
    }

    private fun info(w: String, d: Dictionary) = SuggestedWordInfo(w, "", 100, SuggestedWordInfo.KIND_PREDICTION, d, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    @BeforeTest fun setUp() {
        env = Env(); sink = Sink(); c = PredictController(env, sink); shownSet = null
        // every word its own first token: the model's top token 0 proposes "the"
        val m = store(*Array(6) { "that was great lmao purple monkey" })
        env.predictor = Predictor(PredictIndex(lex, IntArray(lex.size) { it }), flat, null, PredictConfig(), { m }, { PersonalPredict.WITH_MODEL })
        SuggestInspector.resetForTest(); SuggestInspector.enabled = true
        counted.clear(); clock = 5000L
        SuggestInspector.count = { counted.add(it) }; SuggestInspector.clock = { clock }
    }

    @AfterTest fun tearDown() { SuggestInspector.enabled = false; SuggestInspector.resetForTest() }

    /** the model's answer after [ms]: generic words high, the user's follower 9 nats behind */
    private fun answer(ms: Long) {
        val lp = mapOf("the" to -2.0, "and" to -2.5, "you" to -3.0, "so" to -3.2, "purple" to -11.0, "great" to -6.0, "lmao" to -4.0)
        val job = env.jobs.removeAt(0)
        val ws = job.gather((0..7).map { TokenScore(it, -1f - it * 0.1f) })
        val scores = ws.map { WordScore(it, -1f, (lp[it.lowercase()] ?: -9.0).toFloat(), 1) }
        val res = PredictResult(ContextInfo(LlmStatus.OK, tokens = 20, tokensEvaluated = 3, prefixTokens = 0, words = 9), emptyList(), ws, ScoreInfo(LlmStatus.OK, words = scores), 5.0, 1.0, 20.0)
        job.done(LlmOutcome.Done(res))
        env.now += ms; clock += ms
        env.runPosted()
    }

    /** the keyboard's own strip after "so funny lmao ": its history word alone, in the middle */
    private fun keyboardStrip(): SuggestedWords = SuggestedWords(arrayListOf(info("purple", hist)), null, null, false, false, false, InputStyle.PREDICTION, 1)

    private fun picture(stage: String, w: SuggestedWords) {
        SuggestInspector.picture(stage, PredictController.slotWords(w), true, BooleanArray(3) { i -> i == 1 && w.size > 0 && w.getInfo(0).sourceDict === hist }, w)
    }

    @Test fun theModelsAnswerKeepsThePersonalWordInItsSlot() {
        SuggestInspector.onKey()
        val kb = keyboardStrip()
        picture("keyboard", kb)
        assertTrue(c.onStripShown(StripRequest(kb, "so funny lmao ", false, null, { true }, { shownSet = it; picture("model", it) }, 1L)))
        answer(90)
        val slots = PredictController.slotWords(assertNotNull(shownSet))
        assertEquals("purple", slots[1], "the personal follower keeps the middle")
        assertEquals(setOf("the", "and"), setOf(slots[0], slots[2]), "generic words fill the free slots")
        assertEquals(1, env.releases, "a waiting picture is released once the answer is handled")
        // the counters: one redraw within 500 ms, but no history word was pushed out
        assertEquals(listOf("pred.strip_first", "pred.strip_replaced_500"), counted)
        // the page: two pictures, the model's stage shown, purple first with the store's numbers
        val pics = SuggestInspector.pictures()
        assertEquals(listOf("keyboard", "model"), pics.map { it.stage }); assertEquals(90L, pics[1].ms)
        assertEquals(listOf("model:shown"), sink.stages)
        val rows = SuggestInspector.rows()
        assertEquals("purple", rows.first { it.slot == 1 }.word)
        assertEquals(1, rows.first { it.word == "purple" }.rank)
        assertTrue(rows.first { it.word == "purple" }.sources.any { it.startsWith("your words: P") })
        assertTrue(rows.first { it.word == "purple" }.sources.any { it.startsWith("keyboard #1: your history") })
        assertTrue(rows.filter { it.slot < 0 }.all { it.why != null && it.rank > 3 }, "every word not shown says why")
    }

    @Test fun withoutOneRankingThePersonalWordWasReplacedAndTheCounterSaysSo() {
        val m = store(*Array(6) { "that was great lmao purple monkey" })
        env.predictor = Predictor(PredictIndex(lex, IntArray(lex.size) { it }), flat, null, PredictConfig(), { m }, { dev.vibeboard.engine.predict.PersonalPredictParams(blend = false) })
        SuggestInspector.onKey()
        val kb = keyboardStrip()
        picture("keyboard", kb)
        c.onStripShown(StripRequest(kb, "so funny lmao ", false, null, { true }, { shownSet = it; picture("model", it) }, 1L))
        answer(90)
        assertFalse(PredictController.slotWords(assertNotNull(shownSet)).contains("purple"), "the old rule: the capped weight loses to generic words")
        assertEquals(listOf("pred.strip_first", "pred.strip_replaced_500", "pred.strip_hist_out_500"), counted)
    }

    @Test fun theHoldDrawsTheStripOnceWhenTheModelAnswersInTime() {
        val delayed = ArrayList<Pair<Runnable, Long>>()
        StripHold.postDelayed = { r, ms -> delayed.add(r to ms) }
        StripHold.holdMs = { 80L }
        try {
            val drawn = ArrayList<String>()
            val kb = keyboardStrip()
            assertTrue(StripHold.hold(kb) { drawn.add("keyboard") }, "a next-word strip of the keyboard's own waits")
            assertEquals(80L, delayed.single().second)
            // the model's strip comes within the wait: it replaces the waiting one, which is never drawn
            val model = PredictedWords(arrayListOf(info("purple", dict)), null, InputStyle.PREDICTION, 1)
            assertFalse(StripHold.hold(model) { drawn.add("model") }); drawn.add("model")
            delayed.single().first.run()
            assertEquals(listOf("model"), drawn, "drawn once")
            // the answer equals the strip (no new picture): the release draws the waiting one at once, the deadline does nothing more
            delayed.clear(); drawn.clear()
            StripHold.hold(kb) { drawn.add("keyboard") }
            StripHold.release()
            delayed.single().first.run()
            assertEquals(listOf("keyboard"), drawn)
            // typing suggestions and a cold model: drawn at once
            assertFalse(StripHold.hold(SuggestedWords(arrayListOf(info("purp", dict)), null, null, false, false, false, InputStyle.TYPING, 2)) {})
            StripHold.holdMs = { 0L }
            assertFalse(StripHold.hold(kb) {})
            assertFalse(StripHold.waiting())
        } finally {
            StripHold.holdMs = { VbPredict.holdMs() }
        }
    }

    @Test fun theHoldIsOnlyEstimatedFromRecentQuickAnswers() {
        assertEquals(0L, c.holdMs(), "no answers yet")
        val kb = keyboardStrip()
        repeat(6) {
            c.onStripShown(StripRequest(kb, "so funny lmao ", false, null, { true }, { shownSet = it }, 1L))
            answer(40)
        }
        assertEquals(40L + PredictController.HOLD_SLACK_MS, c.holdMs())
        env.now += PredictController.HOLD_WARM_MS + 1
        assertEquals(0L, c.holdMs(), "not warm any more")
        repeat(8) {
            c.onStripShown(StripRequest(kb, "so funny lmao ", false, null, { true }, { shownSet = it }, 1L))
            answer(200)
        }
        assertEquals(0L, c.holdMs(), "a slow model is never waited for")
    }

    @Test fun nothingIsHeldForThePageWhileTheInspectorIsOff() {
        SuggestInspector.enabled = false
        SuggestInspector.onKey()
        picture("keyboard", keyboardStrip())
        assertTrue(SuggestInspector.pictures().isEmpty())
        assertEquals(listOf("pred.strip_first"), counted, "the counters still run")
        assertNull(SuggestInspector.rows().firstOrNull())
    }
}
