// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.TokenLp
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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The rule that decides what the strip shows (PredictController) with a fake model: nothing here touches native code. */
@RunWith(RobolectricTestRunner::class)
class PredictControllerTest {
    private class Env : PredictEnv {
        var now = 1000L
        var ready = true
        val posted = ArrayList<Runnable>()
        class Job(val text: String, val gather: (List<TokenScore>) -> List<String>, val done: (LlmOutcome<PredictResult>) -> Unit, val callerThread: Thread)
        val jobs = ArrayList<Job>()
        lateinit var predictor: Predictor
        /** the predictor for capitalized forms, when a test sets one; the leads and capitalisations asked for */
        var capPredictor: Predictor? = null
        val asked = ArrayList<Pair<String, Boolean>>()
        var table: PersonalTable? = null
        var startTableValue: PersonalTable? = null
        override fun nowMs() = now
        override fun postMain(r: Runnable) { posted.add(r) }
        override fun modelReady() = ready
        override fun predictor(lead: String, capitalize: Boolean): Predictor? { asked.add(lead to capitalize); return if (capitalize) capPredictor ?: predictor else predictor }
        override fun personalTable(): PersonalTable? = table
        override fun startTable(): PersonalTable? = startTableValue ?: table
        var shippedStartersValue: List<String>? = null
        override fun shippedStarters(): List<String>? = shippedStartersValue
        var sampled = true
        val lowJobs = ArrayList<Job>()
        override fun shadowSampled() = sampled
        override fun submitLow(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { lowJobs.add(Job(text, gather, done, Thread.currentThread())) }
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { jobs.add(Job(text, gather, done, Thread.currentThread())) }
        val keyTables = ArrayList<String>()
        override fun submitKeyTable(text: String) { keyTables.add(text) }
        fun runPosted() { val p = ArrayList(posted); posted.clear(); p.forEach { it.run() } }
    }

    private class Sink : PredictSink {
        val preds = ArrayList<Pair<Long, PredEvent>>(); val ctxs = ArrayList<ModelCtx>(); val taps = ArrayList<Int>(); val timings = ArrayList<String>()
        override fun attachPred(eventId: Long, pred: PredEvent): Boolean { preds.add(eventId to pred); return true }
        override fun attachCtx(eventId: Long, ctx: ModelCtx): Boolean { ctxs.add(ctx); return true }
        override fun tapPred(slot: Int): Boolean { taps.add(slot); return true }
        override fun timing(stage: String, ms: Float, n: Int) { timings.add(stage) }
        val prev = ArrayList<String>()
        override fun countPrev(name: String) { prev.add(name) }
        val counts = ArrayList<String>(); val startsShown = ArrayList<Int>()
        override fun count(metric: String) { counts.add(metric) }
        override fun startsShown(source: Int) { startsShown.add(source) }
    }

    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }
    private val dict = Dictionary.PhonyDictionary("null")
    private val hist = Dictionary.PhonyDictionary(Dictionary.TYPE_USER_HISTORY)
    private lateinit var env: Env
    private lateinit var sink: Sink
    private lateinit var c: PredictController
    private var shownSet: SuggestedWords? = null
    private var current = true

    private fun info(w: String, d: Dictionary = dict) = SuggestedWordInfo(w, "", 100, SuggestedWordInfo.KIND_PREDICTION, d, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
    private fun words(vararg w: String, style: InputStyle = InputStyle.PREDICTION) = SuggestedWords(ArrayList(w.map { info(it) }), null, null, false, false, false, style, SuggestedWords.NOT_A_SEQUENCE_NUMBER)

    @BeforeTest fun setUp() {
        env = Env(); sink = Sink(); c = PredictController(env, sink); shownSet = null; current = true
        val lex = Lexicon.of("lol" to 500L, "lmao" to 400L, "haha" to 300L, "ok" to 200L, "yes" to 100L)
        // all five words start with the model's token 3
        env.predictor = Predictor(PredictIndex(lex, IntArray(lex.size) { 3 }), flat, null, PredictConfig())
    }

    private fun start(shown: SuggestedWords, text: String = "That was funny ", blocked: ((String) -> Boolean)? = null): Boolean =
        c.onStripShown(StripRequest(shown, text, false, blocked, { current }, { shownSet = it }, 77L))

    /** the model's answer: the worker runs the gather step and the scoring; [lp] gives each word's whole-word log-probability; the main thread gets it [ms] later */
    private fun answer(lp: Map<String, Double>, ms: Long) {
        val job = env.jobs.removeAt(0)
        val ws = job.gather(listOf(TokenScore(3, -1f)))
        val scores = ws.map { WordScore(it, -1f, (lp[it.lowercase()] ?: -9.0).toFloat(), 1) }
        val res = PredictResult(ContextInfo(LlmStatus.OK, tokens = 20, tokensEvaluated = 3, prefixTokens = 6, words = 9), listOf(TokenScore(3, -1f)), ws, ScoreInfo(LlmStatus.OK, words = scores), 5.0, 1.0, 20.0)
        job.done(LlmOutcome.Done(res))
        env.now += ms
        env.runPosted()
    }

    private fun slots(w: SuggestedWords?): List<String?> = PredictController.slotWords(assertNotNull(w))

    @Test fun threeSlotsAreFilledAndTheBestIsInTheMiddleWhenTheStripHadNothingThere() {
        assertTrue(start(words()))
        answer(mapOf("haha" to -1.0, "lol" to -2.0, "lmao" to -3.0, "ok" to -4.0), 60)
        assertEquals(listOf("lol", "haha", "lmao"), slots(shownSet))
        assertEquals(1, sink.preds.last().second.arrival)
        assertEquals(listOf(1, 1, 1).size, sink.preds.last().second.slots.size)
        assertTrue(sink.preds.last().second.slots.all { it != null && it.source == 2 }, "all three come from the model's tokens")
        assertEquals(0f, sink.preds.last().second.slots[1]!!.score, "the best reads 0 (relative scores)")
    }

    @Test fun aWordHeliBoardShowedKeepsItsSlot() {
        // HeliBoard: "lmao" in the middle only. The model likes haha > lmao > lol: lmao stays in the middle, the others go left and right
        start(words("lmao"))
        answer(mapOf("haha" to -1.0, "lmao" to -2.0, "lol" to -3.0), 80)
        assertEquals(listOf("haha", "lmao", "lol"), slots(shownSet))
        assertEquals(3, shownSet!!.size)
    }

    @Test fun theBestTakesTheMiddleWhenTheMiddleWordIsGone() {
        start(words("yes", "ok", "lol"))   // middle yes, left ok, right lol
        answer(mapOf("haha" to -1.0, "lmao" to -2.0, "lol" to -3.0), 80)
        // lol was on the right and stays there; the best (haha) takes the free middle; lmao goes left
        assertEquals(listOf("lmao", "haha", "lol"), slots(shownSet))
    }

    @Test fun anAnswerThatEqualsTheStripChangesNothing() {
        start(words("lol", "haha", "lmao"))   // middle lol, left haha, right lmao
        answer(mapOf("lol" to -1.0, "haha" to -2.0, "lmao" to -3.0), 40)
        assertEquals(null, shownSet, "no new strip, no flicker")
        assertEquals(2, sink.preds.last().second.arrival)
    }

    @Test fun aLateAnswerIsDropped() {
        start(words("lol"))
        answer(mapOf("haha" to -1.0), 251)
        assertEquals(null, shownSet)
        val p = sink.preds.last().second
        assertEquals(3, p.arrival)   // the arrival time is logged rounded to 5 ms
        assertEquals(250f, p.ms)
    }

    @Test fun anAnswerInsideTheLimitIsShownAndItsTimeIsLogged() {
        start(words("lol"))
        answer(mapOf("haha" to -1.0, "lol" to -2.0), 249)
        assertNotNull(shownSet)
        assertEquals(250f, sink.preds.last().second.ms)   // 249 ms rounded to 5
        assertEquals(1, sink.preds.last().second.arrival)
    }

    @Test fun nothingIsReplacedAfterAnythingWasTypedSince() {
        start(words("lol"))
        current = false   // a key was typed: the strip no longer is what the request started from
        answer(mapOf("haha" to -1.0), 50)
        assertEquals(null, shownSet)
        assertEquals(4, sink.preds.last().second.arrival)
    }

    @Test fun theModelIsAskedAtOnce() {
        assertTrue(start(words("lol")))
        assertEquals(1, env.jobs.size)
    }

    // ---- sentence, line and field starts (all text synthetic; the name is made up)

    private fun startAt(shown: SuggestedWords, text: String, capitalize: Boolean = false, prefix: String = ""): Boolean =
        c.onStripShown(StripRequest(shown, text, capitalize, null, { current }, { shownSet = it }, 77L, prefix = prefix))

    @Test fun theModelIsAskedAtEverySentenceAndLineStartWithTheTextBeforeIt() {
        for (t in listOf("That was funny. ", "Really? ", "Wow! ", "See you then\n", "Best,\nThanks,\n", "Hi.\n\n")) {
            env.jobs.clear(); env.asked.clear()
            assertTrue(startAt(words(), t), "asked after <$t>")
            assertEquals(t, env.jobs.single().text, "the model reads the punctuation and the line break")
            // the model's text capitalizes the word after a boundary: the capitalized index is asked for (lead "" after a line break)
            assertEquals((if (t.endsWith("\n")) "" else " ") to true, env.asked.single())
        }
        assertTrue(PredictController.STAGE_START in sink.timings)
        // mid-sentence: the lower-case index, as before
        env.asked.clear(); startAt(words(), "That was "); assertEquals(" " to false, env.asked.single())
    }

    @Test fun atASentenceStartTheStripFollowsTheKeyboardsCapitalisation() {
        val lex = Lexicon.of("lol" to 500L, "haha" to 300L, "ok" to 200L)
        env.capPredictor = Predictor(PredictIndex(lex, IntArray(lex.size) { 3 }), flat, null, PredictConfig()) { it.replaceFirstChar { c -> c.uppercaseChar() } }
        // auto-capitalization off (the keyboard does not capitalize now): the model scored "Haha", the strip shows "haha"
        startAt(words(), "That was funny. ", capitalize = false)
        answer(mapOf("haha" to -1.0, "lol" to -2.0, "ok" to -3.0), 40)
        assertEquals(listOf("lol", "haha", "ok"), slots(shownSet))
        // the keyboard capitalizes (auto-capitalization on): shown capitalized, as before
        shownSet = null
        startAt(words(), "That was funny. ", capitalize = true)
        answer(mapOf("haha" to -1.0, "lol" to -2.0, "ok" to -3.0), 40)
        assertEquals(listOf("Lol", "Haha", "Ok"), slots(shownSet))
    }

    @Test fun aMessageStartWithThePreviousMessageAsksTheModelWithItBeforeALineBreak() {
        // no word in the field and no previous message: no request (the table is better there)
        assertFalse(startAt(words(), ""))
        assertTrue(env.jobs.isEmpty())
        // nor with the previous message (the table is better for the first word, offline)
        assertFalse(startAt(words(), "", prefix = "See you at noon\n"))
        assertTrue(env.jobs.isEmpty())
        // from the second word on the previous message is the context, separated by a line break
        assertTrue(startAt(words(), "Ok ", prefix = "See you at noon\n"))
        assertEquals("See you at noon\nOk ", env.jobs.single().text)
        // and at a sentence start inside the new message
        env.jobs.clear()
        assertTrue(startAt(words(), "Ok. ", prefix = "See you at noon\n"))
        assertEquals("See you at noon\nOk. ", env.jobs.single().text)
        assertTrue(PredictController.STAGE_PREV_MESSAGE in sink.timings)
    }

    private fun startTable(store: dev.vibeboard.engine.personal.PersonalModel?): PersonalTable {
        val lex = Lexicon.of("the" to 900L, "i" to 800L, "so" to 300L, "lol" to 200L)
        val asset = dev.vibeboard.engine.decode.NgramAssetFromCounts.build(listOf("the", "i", "so", "lol"), mapOf(Pair("<s>", "i") to 30, Pair("<s>", "the") to 20, Pair("<s>", "so") to 5))
        val starts = object : LanguageModel { override val name = "t"; override fun score(context: List<String>, candidates: List<String>) =
            DoubleArray(candidates.size) { if (context.isEmpty()) when (candidates[it]) { "i" -> -1.2; "the" -> -1.6; "so" -> -3.0; else -> -9.0 } else -9.0 } }
        return PersonalTable(store, dev.vibeboard.engine.predict.PersonalPredict.WITHOUT_MODEL, starts, lex,
            dev.vibeboard.engine.predict.AssetFollowers(dev.vibeboard.engine.decode.NgramAsset.read(asset)))
    }

    @Test fun withoutTheModelTheTablesSentenceStartsFillTheEmptySlotsAtABoundaryOnly() {
        env.ready = false
        env.startTableValue = startTable(null)
        val histLol = SuggestedWords(arrayListOf(info("lol", hist)), null, null, false, false, false, InputStyle.BEGINNING_OF_SENTENCE_PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
        startAt(histLol, "That was funny. ")
        env.runPosted()
        assertEquals(listOf("i", "lol", "the"), slots(shownSet), "a word of the user's history keeps the middle, the table's starts fill the rest")
        // a word of the keyboard's dictionary (no useful sentence starts there) gives way
        shownSet = null
        startAt(words("lol"), "That was funny. ")
        env.runPosted()
        assertEquals(listOf("the", "i", "so"), slots(shownSet))
        // mid-sentence nothing is filled without the store
        shownSet = null
        startAt(words("lol"), "That was ")
        env.runPosted()
        assertEquals(null, shownSet)
        // a strip full of the user's history words is left alone
        val hist3 = SuggestedWords(arrayListOf(info("lol", hist), info("ok", hist), info("yes", hist)), null, null, false, false, false, InputStyle.BEGINNING_OF_SENTENCE_PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
        startAt(hist3, "That was funny. ")
        env.runPosted()
        assertEquals(null, shownSet)
    }

    @Test fun theFirstFieldShowsTheShippedStartersWhileTheTablesAreNotReady() {
        env.ready = false
        env.startTableValue = null; env.table = null     // the n-gram tables are not ready (the process just started)
        env.shippedStartersValue = listOf("i", "the", "what", "how", "this")
        startAt(words(), "")
        env.runPosted()
        assertEquals(listOf("the", "i", "what"), slots(shownSet), "the n-gram's best sentence starts, from the shipped list")
        assertEquals(listOf(1), sink.startsShown, "reported once as the shipped list")
        assertTrue("pred.start_no_table" in sink.counts && "pred.start_shipped" in sink.counts)
        // a word of the user's history keeps its slot
        shownSet = null
        val histLol = SuggestedWords(arrayListOf(info("lol", hist)), null, null, false, false, false, InputStyle.BEGINNING_OF_SENTENCE_PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
        startAt(histLol, "That was funny. ")
        env.runPosted()
        assertEquals(listOf("i", "lol", "the"), slots(shownSet))
        // not mid-sentence, and not when there is no list (not English, personal predictions off)
        shownSet = null
        startAt(words("lol"), "That was ")
        env.runPosted()
        assertEquals(null, shownSet)
        env.shippedStartersValue = null
        startAt(words(), "That was funny. ")
        env.runPosted()
        assertEquals(null, shownSet)
        // once the tables are ready their ranking is used, as before
        env.startTableValue = startTable(null); sink.startsShown.clear()
        startAt(words(), "That was funny. ")
        env.runPosted()
        assertEquals(listOf("the", "i", "so"), slots(shownSet))
        assertEquals(listOf(2), sink.startsShown)
    }

    @Test fun atAStartALateOrMissingModelAnswerGivesWayToTheTablesStarts() {
        env.startTableValue = startTable(null)
        assertTrue(startAt(words(), "That was funny. "))
        answer(mapOf("haha" to -1.0), 300)   // late
        env.runPosted()
        assertEquals(listOf("the", "i", "so"), slots(shownSet))
        assertTrue(PredictController.STAGE_START_FALLBACK in sink.timings)
        // not after something was typed since
        shownSet = null; sink.timings.clear()
        startAt(words(), "That was funny. ")
        current = false
        answer(mapOf("haha" to -1.0), 300)
        env.runPosted()
        assertEquals(null, shownSet)
        // mid-sentence a late answer stays dropped (HeliBoard's strip is good there)
        current = true
        startAt(words("lol"), "That was ")
        answer(mapOf("haha" to -1.0), 300)
        env.runPosted()
        assertEquals(null, shownSet)
        assertTrue(PredictController.STAGE_START_FALLBACK !in sink.timings)
    }

    @Test fun theStoresLineStartsComeThroughTheStripWithoutTheModel() {
        env.ready = false
        val m = dev.vibeboard.engine.personal.PersonalModel()
        for (pre in listOf("ok", "so")) {
            m.observe(pre, null, null, 480_000L, dev.vibeboard.engine.personal.Boundary.FIELD)
            m.observe("thanks", null, null, 480_000L, dev.vibeboard.engine.personal.Boundary.LINE, pre)
            m.observe("zorvan", null, null, 480_000L, dev.vibeboard.engine.personal.Boundary.LINE, "thanks")
        }
        env.table = startTable(m)
        startAt(words(), "See you then.\nThanks,\n")
        env.runPosted()
        assertTrue("zorvan" in slots(shownSet), "the made-up name follows \"Thanks,\" and a line break: ${slots(shownSet)}")
    }

    @Test fun theStartSuggestionsHintGivesWayTheUsersOwnStartSuggestionsStay() {
        val hint = dev.vibeboard.start.StartSuggestions(listOf(info("Tap to set")), true)
        env.startTableValue = startTable(null)
        startAt(hint, "", prefix = "See you at noon\n")
        env.runPosted()
        assertTrue(shownSet is PredictedWords, "the hint counts as an empty strip; the table's starts are kept by the start suggestions (VbStart.apply)")
        assertEquals(listOf("the", "i", "so"), slots(shownSet))
        val own = dev.vibeboard.start.StartSuggestions(listOf(info("hey"), info("hi"), info("yo")), false)
        env.jobs.clear()
        assertFalse(startAt(own, "", prefix = "See you at noon\n"))
        assertTrue(env.jobs.isEmpty())
    }

    @Test fun aTouchDownSinceTheRequestVoidsItEvenAfterTheFingerWentUp() {
        start(words("lol"))
        c.onTouch(PredictController.ACTION_DOWN, 1)
        c.onTouch(PredictController.ACTION_UP, 1)
        answer(mapOf("haha" to -1.0), 50)
        assertEquals(null, shownSet)
        assertEquals(4, sink.preds.last().second.arrival)
    }

    @Test fun nothingIsReplacedWhileAPointerIsDownOnTheKeyboardOrTheStrip() {
        c.onTouch(PredictController.ACTION_DOWN, 1)      // the finger is down before the request: the strip must not change under it
        start(words("lol"))
        answer(mapOf("haha" to -1.0), 50)
        assertEquals(null, shownSet)
        c.onTouch(PredictController.ACTION_UP, 1)
        // a second finger: pointer 1 goes down while pointer 0 is still down, then 1 goes up: still one down
        start(words("lol"))
        c.onTouch(PredictController.ACTION_POINTER_DOWN, 2)
        c.onTouch(PredictController.ACTION_POINTER_UP, 2)
        answer(mapOf("haha" to -1.0), 50)
        assertEquals(null, shownSet, "a touch-down since the request voided it")
        // after everything is up, a fresh request works
        c.onTouch(PredictController.ACTION_UP, 1)
        start(words("lol"))
        answer(mapOf("haha" to -1.0, "lol" to -2.0), 50)
        assertNotNull(shownSet)
    }

    @Test fun aNewRequestVoidsTheOlderOne() {
        start(words("lol")); start(words("ok"))
        val first = env.jobs.removeAt(0)   // the older request answers late, after the newer one was made
        val ws = first.gather(listOf(TokenScore(3, -1f)))
        first.done(LlmOutcome.Done(PredictResult(ContextInfo(LlmStatus.OK, tokens = 9, prefixTokens = 6), emptyList(), ws,
            ScoreInfo(LlmStatus.OK, words = ws.map { WordScore(it, -1f, -2f, 1) }), 1.0, 1.0, 1.0)))
        env.runPosted()
        assertEquals(null, shownSet)
    }


    @Test fun noModelWorkRunsOnTheCallingThread() {
        var displayCalls = 0
        val lex = Lexicon.of("lol" to 500L, "haha" to 300L)
        env.predictor = Predictor(PredictIndex(lex, IntArray(lex.size) { 3 }), flat, null, PredictConfig()) { displayCalls++; it }
        start(words("lol"))
        // the request is only queued: the candidate gathering (which calls the display rule for every candidate) and the scoring run when the model's worker takes the job
        assertEquals(1, env.jobs.size)
        assertEquals(0, displayCalls, "no candidate work inside onStripShown")
        assertTrue(sink.ctxs.isEmpty() && shownSet == null && sink.timings.isEmpty())
        env.jobs[0].gather(listOf(TokenScore(3, -1f)))
        assertTrue(displayCalls > 0, "the worker's gather step does the work")
    }
    @Test fun noRequestWithoutALoadedModelOrForOtherStrips() {
        env.ready = false
        assertFalse(start(words("lol")))
        env.ready = true
        assertFalse(start(words("lol", style = InputStyle.TYPING)), "only predictions (nothing composing) are replaced")
        assertFalse(start(words("lol"), text = "That was fun"), "a word is open at the cursor")
        assertTrue(env.jobs.isEmpty())
    }

    @Test fun offensiveWordsAreFiltered() {
        start(words("lol"), blocked = { it == "haha" })
        answer(mapOf("haha" to -0.1, "lol" to -2.0, "lmao" to -3.0, "ok" to -4.0), 50)
        assertTrue(slots(shownSet).none { it == "haha" })
    }

    @Test fun historyWordsAreBoostedWithinTheBoundOnly() {
        val shown = SuggestedWords(arrayListOf(info("ok", hist), info("yes")), null, null, false, false, false, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
        start(shown)
        // the history word "ok" is 3 nats behind the model's favorite: the boost (up to 64x = 4.2 nats) puts it first, so it takes the middle
        answer(mapOf("haha" to -1.0, "ok" to -4.0, "lol" to -2.0, "yes" to -6.0), 50)
        assertEquals("ok", slots(shownSet)[1])
        assertEquals(0, sink.preds.last().second.slots[1]!!.source)
    }

    @Test fun theLogCarriesSourceScoreArrivalTimeAndTheTappedSlot() {
        start(words("lol"))
        answer(mapOf("haha" to -1.0, "lol" to -2.0, "lmao" to -3.0), 60)
        val shown = shownSet!!
        c.onPick(shown, shown.getInfo(0))   // list entry 0 is the middle slot
        assertEquals(listOf(1), sink.taps)
        c.onPick(shown, shown.getInfo(1)); c.onPick(shown, shown.getInfo(2))
        assertEquals(listOf(1, 0, 2), sink.taps)
        assertEquals(1, sink.ctxs.size)
        val m = sink.ctxs.first()
        assertEquals(4, m.kind); assertEquals(3, m.tokens)     // 20 tokens - 6 prefix = 14 -> bucket 8-15
        assertEquals(4, m.words); assertEquals(0, m.warmth); assertEquals(2, m.fieldPos); assertEquals(2, m.sentencePos)
    }

    @Test fun noRequestWithoutAWordOfContextAndTheEventSaysSo() {
        // the start of a field: the model is worse than the table there (offline), so nothing is asked and HeliBoard's strip stays
        assertFalse(start(words("lol"), text = ""))
        assertFalse(start(words("lol"), text = "\n"))
        assertFalse(start(words("lol"), text = "... - "), "punctuation is no word")
        assertTrue(env.jobs.isEmpty() && env.posted.isEmpty())
        assertEquals(null, shownSet)
        assertEquals(listOf("", "\n", "... - "), env.keyTables, "the key targets still read the model at a field start")
        val (event, p) = sink.preds.last()
        assertEquals(77L, event)
        assertEquals(PredictController.ARRIVAL_SKIPPED_NO_CONTEXT, p.arrival)
        assertEquals(0f, p.ms)
        assertEquals(listOf(false, true, false), p.slots.map { it != null }, "the slots are HeliBoard's own")
        assertTrue(sink.ctxs.isEmpty(), "no model context was used")
        // one word of context is enough to ask
        assertTrue(start(words("lol"), text = "Hi "))
        assertEquals(1, env.jobs.size)
    }

    // ---- Shift and Caps Lock set the case of the strip, never its words or their order (what InputLogic passes as "capitalize" is the TEXT's capital)

    private fun inCase(w: SuggestedWords?, mode: helium314.keyboard.latin.CapsMode): List<String> =
        dev.vibeboard.typing.VbTyping.predictionsInCase(assertNotNull(w), mode, java.util.Locale.ENGLISH).suggestedWordInfoList.map { it.word }

    private fun stripUnder(mode: helium314.keyboard.latin.CapsMode, text: String, autoCapsState: Int): List<String> {
        env.jobs.clear(); env.asked.clear(); shownSet = null
        assertTrue(c.onStripShown(StripRequest(words(), text, dev.vibeboard.typing.VbTyping.textAsksCapital(autoCapsState), null, { current }, { shownSet = it }, 77L)))
        answer(mapOf("looks" to -1.0, "should" to -2.0, "seems" to -3.0, "does" to -1.0, "doesn't" to -3.0), 40)
        return inCase(shownSet, mode)
    }

    @Test fun shiftAndCapsLockChangeOnlyTheCaseOfTheModelsWordsInTheMiddleOfASentence() {
        // the capitalized index (the model's sentence-start words) would answer with other words than the lower-case one
        val low = Lexicon.of("looks" to 500L, "should" to 400L, "seems" to 300L)
        env.predictor = Predictor(PredictIndex(low, IntArray(low.size) { 3 }), flat, null, PredictConfig())
        val cap = Lexicon.of("does" to 500L, "should" to 400L, "doesn't" to 300L)
        env.capPredictor = Predictor(PredictIndex(cap, IntArray(cap.size) { 3 }), flat, null, PredictConfig()) { it.replaceFirstChar { c -> c.uppercaseChar() } }
        val off = stripUnder(helium314.keyboard.latin.CapsMode.OFF, "yes, it ", 0)
        assertEquals(" " to false, env.asked.single(), "the lower-case index is asked: nothing in the text asks for a capital")
        assertEquals(setOf("looks", "should", "seems"), off.toSet())
        val shift = stripUnder(helium314.keyboard.latin.CapsMode.MANUAL, "yes, it ", 0)
        assertEquals(" " to false, env.asked.single(), "Shift does not choose the index")
        assertEquals(off.map { it.replaceFirstChar { c -> c.uppercaseChar() } }, shift)
        val locked = stripUnder(helium314.keyboard.latin.CapsMode.MANUAL_LOCKED, "yes, it ", 0)
        assertEquals(" " to false, env.asked.single())
        assertEquals(off.map { it.uppercase() }, locked, "every word in capitals, same order")
    }

    @Test fun aRealSentenceStartStillGetsSentenceStartWordsWhateverTheShiftState() {
        val low = Lexicon.of("looks" to 500L, "should" to 400L, "seems" to 300L)
        env.predictor = Predictor(PredictIndex(low, IntArray(low.size) { 3 }), flat, null, PredictConfig())
        val cap = Lexicon.of("does" to 500L, "should" to 400L, "doesn't" to 300L)
        env.capPredictor = Predictor(PredictIndex(cap, IntArray(cap.size) { 3 }), flat, null, PredictConfig()) { it.replaceFirstChar { c -> c.uppercaseChar() } }
        // auto-capitalization on (the text asks: state 1) or off (0): the start is the text's, the capitalized index is asked either way
        val on = stripUnder(helium314.keyboard.latin.CapsMode.AUTO, "Yes it is. ", 1)
        assertEquals(" " to true, env.asked.single())
        val offCase = stripUnder(helium314.keyboard.latin.CapsMode.OFF, "Yes it is. ", 0)
        assertEquals(" " to true, env.asked.single(), "auto-capitalisation off: still the sentence-start index")
        val shift = stripUnder(helium314.keyboard.latin.CapsMode.MANUAL, "Yes it is. ", 0)
        assertEquals(" " to true, env.asked.single())
        assertEquals(setOf("does", "should", "doesn't"), on.map { it.lowercase() }.toSet())
        assertEquals(offCase.map { it.lowercase() }, on.map { it.lowercase() })
        assertEquals(offCase.map { it.replaceFirstChar { c -> c.uppercaseChar() } }, shift, "Shift only sets the case")
    }

    // ---- the previous message as context: the shadow comparison (numbers only)

    private fun answerLow(lp: Map<String, Double>) {
        val job = env.lowJobs.removeAt(0)
        val ws = job.gather(listOf(TokenScore(3, -1f)))
        val scores = ws.map { WordScore(it, -1f, (lp[it.lowercase()] ?: -9.0).toFloat(), 1) }
        val res = PredictResult(ContextInfo(LlmStatus.OK, tokens = 20, tokensEvaluated = 3, prefixTokens = 6, words = 9), listOf(TokenScore(3, -1f)), ws, ScoreInfo(LlmStatus.OK, words = scores), 5.0, 1.0, 20.0)
        job.done(LlmOutcome.Done(res)); env.runPosted()
    }

    private fun shadowReq(text: String, prefix: String, id: Long = 5L): Boolean =
        c.onStripShown(StripRequest(words(), text, false, null, { current }, { shownSet = it }, 77L, prefix = prefix, messageId = id))

    @Test fun theShadowComparisonCountsTopOneAndTopThreeWithAndWithoutThePreviousMessage() {
        assertTrue(shadowReq("so ", "See you at noon.\n"))
        assertEquals("See you at noon.\nso ", env.lowJobs.single().text, "first the model with the previous message")
        answerLow(mapOf("lol" to -1.0, "haha" to -2.0, "ok" to -3.0))
        assertEquals("so ", env.lowJobs.single().text, "then without it")
        answerLow(mapOf("haha" to -1.0, "lol" to -2.0, "ok" to -3.0))
        assertTrue("sampled" in sink.prev && "answered" in sink.prev, sink.prev.toString())
        c.shadow.onCommitted("Lol")
        for (cell in listOf("all", "pos2", "punct")) {
            for (n in listOf("n", "w1", "w3", "o3", "b1")) assertEquals(1, sink.prev.count { it == "$cell.$n" }, "$cell.$n in ${sink.prev}")
            for (n in listOf("o1", "b3", "c1", "c3")) assertEquals(0, sink.prev.count { it == "$cell.$n" }, "$cell.$n in ${sink.prev}")
        }
        assertEquals(0, sink.prev.count { it.startsWith("pos3") || it.startsWith("pos4") || it.startsWith("nopunct") })
        // nothing of the text is in the counters
        assertTrue(sink.prev.none { it.contains("lol") || it.contains("noon") }, sink.prev.toString())
    }

    @Test fun aCommitBeforeTheLowPriorityAnswersIsCountedLateAndAnUnsampledRequestCostsNothing() {
        assertTrue(shadowReq("a b c ", "Hello there\n"))
        answerLow(mapOf("lol" to -1.0))
        c.shadow.onCommitted("lol")   // the second answer is not in yet
        assertEquals(listOf("sampled", "late"), sink.prev.filter { it == "sampled" || it == "late" })
        assertTrue(sink.prev.none { it.endsWith(".n") }, sink.prev.toString())
        env.lowJobs.clear(); sink.prev.clear(); env.sampled = false
        assertTrue(shadowReq("so ", "Hello there\n", 6L))
        assertTrue(env.lowJobs.isEmpty(), "not drawn: no low-priority request")
        assertEquals(listOf("msgs", "msgs_with_prev"), sink.prev, "a message with a previous one available is counted once")
        // no previous message: no sample, the message is counted
        sink.prev.clear(); env.sampled = true
        assertTrue(shadowReq("so ", "", 7L))
        assertTrue(env.lowJobs.isEmpty()); assertEquals(listOf("msgs"), sink.prev)
    }

    @Test fun aDroppedOrVoidSampleIsNeverCompared() {
        assertTrue(shadowReq("so ", "Hello there.\n"))
        env.lowJobs.removeAt(0).done(LlmOutcome.Superseded); env.runPosted()
        assertTrue("dropped" in sink.prev, sink.prev.toString())
        c.shadow.onCommitted("lol"); assertTrue(sink.prev.none { it.endsWith(".n") })
        env.lowJobs.clear(); sink.prev.clear()
        assertTrue(shadowReq("so ", "Hello there.\n", 5L)); answerLow(mapOf("lol" to -1.0)); answerLow(mapOf("lol" to -1.0))
        c.shadow.reset()                                      // a field change
        c.shadow.onCommitted("lol"); assertTrue(sink.prev.none { it.endsWith(".n") }, sink.prev.toString())
    }

    @Test fun thePositionAndThePunctuationSplits() {
        assertEquals(2, PrevMessageShadow.position("so ", true)); assertEquals(3, PrevMessageShadow.position("so what ", true))
        assertEquals(4, PrevMessageShadow.position("so what is ", true)); assertEquals(4, PrevMessageShadow.position("so what is going on ", true))
        assertEquals(4, PrevMessageShadow.position("anything ", false), "text longer than what was read: later")
        assertTrue(PrevMessageShadow.endsWithMark("See you.\n")); assertTrue(PrevMessageShadow.endsWithMark("Really?\nok\nWow!\n"))
        assertFalse(PrevMessageShadow.endsWithMark("See you\n")); assertFalse(PrevMessageShadow.endsWithMark("lol :)\n"))
    }

    @Test fun aNeutralStripIsFilledFromTheSentenceStartsAfterASignOrAMarkAndAnOrdinaryEmptyOneIsNot() {
        env.ready = false
        env.startTableValue = startTable(null)
        // HeliBoard had nothing and the strip is neutral: after "/" or "://" no sentence boundary stands, the table's sentence starts are the fallback
        for (t in listOf("see https://", "and/")) {
            shownSet = null
            c.onStripShown(StripRequest(words(), t, false, null, { current }, { shownSet = it }, 77L, neutral = true))
            env.runPosted()
            assertEquals(listOf("the", "i", "so"), slots(shownSet), "filled after <$t>")
        }
        // not neutral (an empty prediction list from the dictionary): the old rule, nothing mid-sentence without the store
        shownSet = null
        startAt(words(), "see https://")
        env.runPosted()
        assertEquals(null, shownSet)
        // typed since: nothing
        current = false
        c.onStripShown(StripRequest(words(), "and/", false, null, { current }, { shownSet = it }, 77L, neutral = true))
        env.runPosted()
        assertEquals(null, shownSet)
    }

    @Test fun underAHeldBackspaceTheNeutralStripIsFilledThoughAFingerIsDownOtherwiseNot() {
        env.ready = false
        env.startTableValue = startTable(null)
        c.onTouch(PredictController.ACTION_DOWN, 1)   // the Backspace finger
        shownSet = null
        c.onStripShown(StripRequest(words(), "and/", false, null, { current }, { shownSet = it }, 77L, neutral = true))
        env.runPosted()
        assertEquals(null, shownSet, "a finger is down: the strip does not change under it")
        c.onStripShown(StripRequest(words(), "and/", false, null, { current }, { shownSet = it }, 77L, neutral = true, held = true))
        env.runPosted()
        assertEquals(listOf("the", "i", "so"), slots(shownSet), "the held Backspace's refresh is shown")
    }
}
