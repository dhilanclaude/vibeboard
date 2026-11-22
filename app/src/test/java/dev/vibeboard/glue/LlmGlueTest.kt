// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.collect.CommitKind
import dev.vibeboard.collect.RelativeScores
import dev.vibeboard.collect.TuningCandidate
import dev.vibeboard.collect.TuningEvent
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.collect.TuningOutcome
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The glue between the suggestion events of the collect package and the language model, with a fake model backend. */
class LlmGlueTest {
    private class Timed(val stage: String, val ms: Float, val n: Int)

    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val tuning = TuningLog { 0L }
    private val timings = CopyOnWriteArrayList<Timed>()
    private val overlay = CopyOnWriteArrayList<String>()
    private val factoryCalls = AtomicInteger()
    private var live = 0L              // what VbCollect.currentEventId() would answer
    private var enabled = true
    private lateinit var core: LlmGlueCore

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) =
            tuning.attachLm(eventId, candidateIndex, firstTokenLogprob, wholeWordLogprob, tokenCount)
        override fun attachStage(eventId: Long, stage: String, ms: Float) = tuning.attachStage(eventId, stage, ms)
        override fun timing(stage: String, ms: Float, n: Int) { timings += Timed(stage, ms, n) }
        override fun overlay(line: String) { overlay += line }
    }

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-glue", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        core = LlmGlueCore({ enabled }, { live }, { l -> factoryCalls.incrementAndGet(); ShadowScorer(engine, l) }, sink, maxPending = 3)
    }

    @AfterTest fun tearDown() { engine.shutdown(); model.delete() }

    // ---- helpers that play the part of the collect package and of InputLogic

    /** suggestions for the composing word: a new tuning event, the previous open one is dropped like VbCollect does */
    private fun suggest(typed: String, words: List<String>, excluded: Boolean = false): Long {
        val id = if (excluded) 0L else tuning.begin(1, typed.length, words.map { TuningCandidate(0, 0, 0, it.length, 0, it == typed) })
        if (live != 0L && id != 0L) tuning.discard(live)
        live = id
        core.onSuggestions(id, typed) { words }
        return id
    }

    private fun commit(typed: String, textWithComposing: String) {
        core.onCommit(typed) { n -> textWithComposing.takeLast(n) }
        live = 0L   // VbCollect.onCommit clears its latest event
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 8000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(cond(), "timed out waiting for $what")
    }

    private fun waitIdle() = waitUntil("the queue to drain") { core.pendingCount == 0 }

    /** the same fake model, shown [context], scoring [word]: what a correct attribution must have been given */
    private fun expected(context: String, word: String) = FakeBackend().let {
        it.load("m", 512, 1); it.setContext(context); it.score(word)
    }

    private fun finish(id: Long, chosen: Int = 0): TuningEvent {
        val before = tuning.ring.size()
        tuning.finish(id, TuningOutcome(chosen, CommitKind.SPACE, false))
        assertEquals(before + 1, tuning.ring.size(), "event $id was not open")
        return tuning.ring.toList().last()
    }

    // ---- tests

    @Test fun theContextTransformIsAppliedToTheTextTheModelReads() {
        val seen = CopyOnWriteArrayList<Pair<String, Boolean>>()
        core = LlmGlueCore({ enabled }, { live }, { l -> ShadowScorer(engine, l) }, sink, maxPending = 3,
            contextTransform = { t, whole -> seen += t to whole; t.uppercase() })
        val id = suggest("the", listOf("the", "then"))
        commit("the", "i am going to the")
        waitIdle()
        assertEquals(listOf("I AM GOING TO "), backend.contexts.toList())
        assertEquals(listOf("i am going to " to true), seen.toList()) // shorter than the window: the text starts at the field's start
        finish(id)
    }

    @Test fun typingAWordAndCommittingItScoresOnceWithTheRightContextAndCandidates() {
        val text = "I am going to "
        for (typed in listOf("t", "th", "the")) {
            suggest(typed, listOf(typed, "the", "this", "that"))
            assertTrue(backend.calls.isEmpty() && factoryCalls.get() == 0, "nothing may run while typing")
        }
        val id = suggest("the", listOf("the", "then", "they", "them"))
        commit("the", text + "the")
        waitIdle()
        assertEquals(listOf(text), backend.contexts.toList(), "context = text before the composing word")
        assertEquals(listOf(listOf("the", "then", "they", "them")), backend.scored.toList(), "candidates in tuning-log order")
        val e = finish(id)
        val typedRef = expected(text, "the")      // schema 10: stored relative to the typed string's own value, in 0.25 nat steps
        for ((i, w) in listOf("the", "then", "they", "them").withIndex()) {
            val c = e.candidates[i]
            val exp = expected(text, w)
            assertEquals(RelativeScores.round((exp.firstLogProb - typedRef.firstLogProb).toFloat()), c.lmFirstTokenLogprob, "first-token logprob of $w, relative")
            assertEquals(RelativeScores.round((exp.logProb - typedRef.logProb).toFloat()), c.lmWholeWordLogprob, "whole-word logprob of $w, relative")
            assertEquals(exp.tokenCount, c.lmTokenCount)
        }
        val stages = e.outcome.stageMs.map { it.first }
        assertTrue("llm_context" in stages && "llm_score" in stages, stages.toString())
        assertEquals(1, timings.count { it.stage == "llm_context" })
        assertEquals(4, timings.single { it.stage == "llm_score" }.n, "n = number of candidates")
        assertTrue(timings.single { it.stage == "llm_context" }.n > 0, "n = tokens evaluated")
        assertTrue(overlay.single().startsWith("LM  the "), overlay.toString())
        assertEquals(1, backend.loadCount.get())
    }

    @Test fun nothingNativeIsLoadedAndNoScorerExistsBeforeTheFirstCommit() {
        suggest("hel", listOf("hel", "help", "hello"))
        suggest("hell", listOf("hell", "hello"))
        assertEquals(0, factoryCalls.get())
        assertTrue(!core.scorerCreated)
        assertTrue(backend.calls.isEmpty(), backend.calls.toString())
    }

    @Test fun excludedFieldsAndMissingModelProduceNoRequest() {
        // the collect package gave no event (password field, incognito, collection off ...)
        suggest("secret", listOf("secret", "secrets"), excluded = true)
        commit("secret", "my secret")
        // the model is off or not installed
        enabled = false
        suggest("hello", listOf("hello", "help"))
        commit("hello", "say hello")
        enabled = true
        // empty candidate list
        val id = suggest("x", emptyList())
        commit("x", "x")
        Thread.sleep(50)
        assertEquals(0, factoryCalls.get())
        assertTrue(backend.calls.isEmpty())
        assertEquals(0, core.pendingCount)
        assertEquals(0, timings.size)
        assertNotNull(id)
    }

    @Test fun clearingWhatIsSeenAtAFieldChangeStopsTheRequest() {
        suggest("hel", listOf("hel", "help"))
        core.clearSeen()
        commit("hel", "hel")
        assertEquals(0, factoryCalls.get())
        assertEquals(0, backend.calls.size)
    }

    @Test fun theContextReadIsTimedAndSaysWhetherTheConnectionAnsweredFromItsCache() {
        suggest("hel", listOf("hel", "help"))
        ContextProbe.fromCache = true
        commit("hel", "I said hel")
        waitIdle()
        assertEquals(1, timings.count { it.stage == "llm_context_cache" }); assertEquals(0, timings.count { it.stage == "llm_context_ipc" })
        assertEquals(LlmGlueCore.READ_CHARS + 3, timings.single { it.stage == "llm_context_cache" }.n, "n = characters asked for")
        suggest("wor", listOf("wor", "world"))
        ContextProbe.fromCache = false
        commit("wor", "I said hel wor")
        waitIdle()
        assertEquals(1, timings.count { it.stage == "llm_context_ipc" })
    }

    @Test fun disablingBetweenSuggestionsAndCommitStopsTheRequest() {
        suggest("hel", listOf("hel", "help"))
        enabled = false
        commit("hel", "hel")
        assertEquals(0, factoryCalls.get())
    }

    @Test fun anEventThatIsNoLongerTheLiveOneIsNotScored() {
        val id = suggest("wor", listOf("wor", "word"))
        live = 0L   // cursor moved or field ended: the collect package forgot the event
        core.onCommit("wor") { "wor" }
        assertEquals(0, factoryCalls.get())
        // the committed word is not the word the event was for
        suggest("wor", listOf("wor", "word"))
        core.onCommit("wo") { "wo" }
        assertEquals(0, factoryCalls.get())
        assertNotNull(id)
    }

    @Test fun aSecondCommitWithoutNewSuggestionsDoesNotScoreAgain() {
        suggest("go", listOf("go", "good"))
        commit("go", "go")
        waitIdle()
        commit("go", "go")
        waitIdle()
        assertEquals(1, backend.scored.size)
    }

    @Test fun picksOfPredictionsAreScoredWithoutTypedWord() {
        val text = "Thank you so much for "
        val id = suggest("", listOf("your", "the", "all"))
        commit("", text)
        waitIdle()
        assertEquals(listOf(text), backend.contexts.toList())
        val e = finish(id)
        assertTrue(e.candidates.all { it.lmWholeWordLogprob != null })
    }

    @Test fun predictionsLeftByTypingAreNotScoredBecauseTheCollectPackageDropsThem() {
        suggest("", listOf("your", "the"))
        val word = suggest("y", listOf("y", "you"))   // typing the first letter replaces the event
        commit("y", "Thank you y")
        waitIdle()
        assertEquals(1, backend.scored.size)
        assertEquals(listOf("y", "you"), backend.scored.single())
        assertNotNull(finish(word).candidates[0].lmWholeWordLogprob)
    }

    @Test fun longContextIsCutToTheBoundedReadAndTheTypedWordIsStrippedFromIt() {
        val long = "word ".repeat(400)
        var asked = -1
        val id = suggest("fin", listOf("fin", "fine"))
        core.onCommit("fin") { n -> asked = n; (long + "fin").takeLast(n) }
        live = 0L
        waitIdle()
        assertEquals(LlmGlueCore.READ_CHARS + 3, asked, "one bounded read")
        assertEquals(LlmGlueCore.READ_CHARS, backend.contexts.single().length)
        assertTrue(backend.contexts.single().endsWith("word "))
        assertNotNull(id)
    }

    @Test fun composingTextThatIsNotAtTheEndOfTheTextIsSkipped() {
        suggest("abc", listOf("abc", "abcd"))
        core.onCommit("abc") { "something else" }
        assertEquals(0, factoryCalls.get())
        assertEquals(1, timings.count { it.stage == "llm_skipped_context" })
    }

    @Test fun commitsWhileARequestIsPendingAreQueuedInOrderAndAttributedCorrectly() {
        backend.stepDelayMs = 60   // each request takes ~120 ms: the next commits arrive while it runs
        val texts = listOf("We should meet at ", "Please send me the ", "Thanks for all your ")
        val typed = listOf("noon", "report", "help")
        val ids = typed.indices.map { i ->
            val id = suggest(typed[i], listOf(typed[i], typed[i] + "s", "the"))
            commit(typed[i], texts[i] + typed[i])
            id
        }
        waitIdle()
        assertEquals(texts, backend.contexts.toList(), "served in order, none replaced")
        assertEquals(0, timings.count { it.stage == "llm_superseded" || it.stage == "llm_dropped" })
        for (i in ids.indices) {
            val e = finish(ids[i])
            for ((k, w) in listOf(typed[i], typed[i] + "s", "the").withIndex())
                assertEquals(RelativeScores.round((expected(texts[i], w).logProb - expected(texts[i], typed[i]).logProb).toFloat()), e.candidates[k].lmWholeWordLogprob, "event $i candidate $k (relative to the typed word)")
        }
    }

    @Test fun moreThanMaxPendingDropsTheOldestWaitingRequestAndCountsIt() {
        backend.stepDelayMs = 100
        val ids = (1..6).map { i ->
            val id = suggest("w$i", listOf("w$i", "the"))
            commit("w$i", "text $i w$i")
            id
        }
        waitIdle()
        // request 1 started at once, 2..6 queued behind it with room for 3: 2 and 3 are dropped
        assertEquals(2, timings.count { it.stage == "llm_dropped" })
        assertEquals(listOf("text 1 ", "text 4 ", "text 5 ", "text 6 "), backend.contexts.toList())
        for (i in listOf(0, 3, 4, 5)) assertNotNull(finish(ids[i]).candidates[0].lmWholeWordLogprob, "request ${i + 1}")
        for (i in listOf(1, 2)) assertNull(finish(ids[i]).candidates[0].lmWholeWordLogprob, "request ${i + 1} was dropped")
    }

    @Test fun failuresAreCountedAndTheQueueKeepsRunning() {
        backend.failScoring = true
        val a = suggest("one", listOf("one", "ones"))
        commit("one", "one")
        waitUntil("the failure") { timings.any { it.stage == "llm_failed" } }
        waitIdle()
        backend.failScoring = false
        val b = suggest("two", listOf("two", "twos"))
        commit("two", "two")
        waitIdle()
        assertNull(finish(a).candidates[0].lmWholeWordLogprob)
        assertNotNull(finish(b).candidates[0].lmWholeWordLogprob)
        assertEquals(1, timings.count { it.stage == "llm_failed" })
    }

    @Test fun unscorableCandidatesAttachNoNumbers() {
        val id = suggest("ab", listOf("ab", "", "abc"))
        commit("ab", "ab")
        waitIdle()
        val e = finish(id)
        assertNotNull(e.candidates[0].lmWholeWordLogprob)
        assertNull(e.candidates[1].lmWholeWordLogprob)
        assertNull(e.candidates[1].lmTokenCount)
        assertNotNull(e.candidates[2].lmWholeWordLogprob)
    }

    @Test fun noModelOutcomeIsCountedWithoutNumbers() {
        engine.setModel(null)
        val id = suggest("hi", listOf("hi", "hello"))
        commit("hi", "hi")
        waitUntil("the no-model outcome") { timings.any { it.stage == "llm_nomodel" } }
        waitIdle()
        assertNull(finish(id).candidates[0].lmWholeWordLogprob)
        assertEquals(1, timings.count { !it.stage.startsWith("llm_context") }, "the context read is timed too")
    }

    // ---- results that cannot be attached

    @Test fun aResultForAnEventThatWasClosedBeforeItArrivedIsCountedAsLate() {
        backend.stepDelayMs = 40
        val id = suggest("noon", listOf("noon", "noons"))
        commit("noon", "at noon")
        // the collect package finishes words without tracked taps at once, at commit time
        tuning.finish(id, TuningOutcome(0, CommitKind.SPACE, false))
        waitIdle()
        assertEquals(1, timings.count { it.stage == "llm_late" })
        assertTrue(timings.single { it.stage == "llm_late" }.ms >= 0f)
        assertEquals(1, timings.count { it.stage == "llm_score" }, "the model work is still timed")
        val e = tuning.ring.toList().single()
        assertNull(e.candidates[0].lmWholeWordLogprob)
        assertTrue(e.outcome.stageMs.none { it.first.startsWith("llm_") })
    }

    @Test fun aDiscardedEventIsLateToo() {
        backend.stepDelayMs = 40
        val id = suggest("noon", listOf("noon", "noons"))
        commit("noon", "at noon")
        tuning.discard(id)   // field left / tuning switched off / erased
        waitIdle()
        assertEquals(1, timings.count { it.stage == "llm_late" })
        assertEquals(0, timings.count { it.stage == "llm_unattached" })
    }

    @Test fun onlyTheLateResultOfAQueueIsCountedAndTheOthersStillAttach() {
        backend.stepDelayMs = 40
        val a = suggest("one", listOf("one", "ones")); commit("one", "x one")
        val b = suggest("two", listOf("two", "twos")); commit("two", "y two")
        tuning.finish(a, TuningOutcome(0, CommitKind.SPACE, false))   // closed while its request is running or waiting
        waitIdle()
        assertEquals(1, timings.count { it.stage == "llm_late" })
        assertNotNull(finish(b).candidates[0].lmWholeWordLogprob)
    }

    @Test fun aResultThatArrivesInTimeIsNeverCountedAsLate() {
        val id = suggest("fine", listOf("fine", "finer"))
        commit("fine", "all fine")
        waitIdle()
        assertEquals(0, timings.count { it.stage == "llm_late" || it.stage == "llm_unattached" })
        assertNotNull(finish(id).candidates[1].lmWholeWordLogprob)
    }

    @Test fun candidatesMissingFromAnOpenEventAreCountedSeparately() {
        // the tuning event was opened with one candidate but three were handed to the glue: a bug somewhere, not lateness
        val id = tuning.begin(1, 2, listOf(TuningCandidate(0, 0, 0, 2, 0, true)))
        live = id
        core.onSuggestions(id, "ab") { listOf("ab", "abc", "abd") }
        commit("ab", "ab")
        waitIdle()
        assertEquals(0, timings.count { it.stage == "llm_late" })
        assertEquals(2, timings.single { it.stage == "llm_unattached" }.n)
        assertNotNull(finish(id).candidates[0].lmWholeWordLogprob)
    }

    @Test fun contextCostIsRecordedAsTokensActuallyEvaluatedAndFullEvaluationsAreCounted() {
        // first word: nothing cached, all of it is evaluated; second word appends to the same text: only the new part
        val first = suggest("one", listOf("one", "ones")); commit("one", "Please send the report to him one")
        waitIdle()
        val second = suggest("two", listOf("two", "twos")); commit("two", "Please send the report to him one two")
        waitIdle()
        val ctx = timings.filter { it.stage == "llm_context" }
        assertEquals(2, ctx.size)
        assertTrue(ctx[0].n > ctx[1].n, "n is the tokens evaluated, so the appended word costs less: ${ctx.map { it.n }}")
        assertEquals(1, timings.count { it.stage == "llm_context_full" }, "only the first one re-evaluated everything")
        assertEquals(ctx[0].n, timings.single { it.stage == "llm_context_full" }.n)
        assertNotNull(finish(first)); assertNotNull(finish(second))
    }

    @Test fun scoreLineIsShortAndShowsUnscorableWords() {
        val line = LlmGlueCore.scoreLine(
            dev.vibeboard.llm.LlmResult(1, null, listOf(
                dev.vibeboard.llm.CandidateScore("the", -1f, -1.234f, 1),
                dev.vibeboard.llm.CandidateScore("", Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, 0),
            ), 12.0, 30.0, 5, 20, 4)
        )
        assertTrue(line.startsWith("LM  the -1.2  "), line)
        assertTrue(line.contains(" ?") && line.endsWith("12+30 ms"), line)
        assertTrue(line.length < 80)
    }
}
