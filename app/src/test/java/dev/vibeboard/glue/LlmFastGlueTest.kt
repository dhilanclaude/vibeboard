// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.TimingLog
import dev.vibeboard.shadow.AdaptiveWait
import dev.vibeboard.shadow.CascadeLive
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The speed work of p2-llmfast on the glue side: the context prefetch (only with a model, lowest priority, never cancels or delays a question), the
 * per-word energy entries, and the cascade's answers that a caller may read (only for exactly the word and candidates they were asked for).
 */
class LlmFastGlueTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val stages = CopyOnWriteArrayList<Pair<String, Int>>()
    private var enabled = true

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) = false
        override fun attachStage(eventId: Long, stage: String, ms: Float) = false
        override fun timing(stage: String, ms: Float, n: Int) { stages += stage to n }
        override fun overlay(line: String) {}
    }

    private fun core() = LlmGlueCore({ enabled }, { 0L }, { l -> ShadowScorer(engine, l) }, sink,
        modelReady = { engine.state == LlmEngine.State.Ready || engine.state == LlmEngine.State.Unloaded },
        prefetcher = { c -> engine.prefetch(c) }, busy = { engine.busyMs to engine.busyTokens })

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-fast", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        waitFor { engine.state != LlmEngine.State.NoModel }   // setModel runs on the worker: the cascade asks only a model that is there
        CascadeLive.resetForTest(); CascadeLive.askEveryWord = false
    }

    @AfterTest fun tearDown() { engine.shutdown(); model.delete(); CascadeLive.resetForTest(); CascadeLive.askEveryWord = false; LlmGlue.setCoreForTest(null) }

    private fun waitFor(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 8000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(cond())
    }

    @Test fun prefetchEvaluatesTheContextOnlyWithAModelAndTheSwitchOn() {
        val c = core()
        enabled = false
        c.prefetch("hello there ")
        Thread.sleep(100)
        assertFalse("setContext" in backend.calls, "no model (switch off): no work at all")
        assertTrue(stages.none { it.first == "llm_prefetch" })
        enabled = true
        c.prefetch("hello there ")
        waitFor { "hello there " in backend.contexts }
        assertEquals(1, stages.count { it.first == "llm_prefetch" })
    }

    @Test fun aRunningPrefetchIsNotCancelledByAQuestionAndTheQuestionComesFirstWhenBothWait() {
        backend.stepDelayMs = 60
        val c = core()
        // the engine loads on the first job; let it be loaded and idle
        val loaded = CountDownLatch(1); engine.preload { _, _ -> loaded.countDown() }; assertTrue(loaded.await(8, TimeUnit.SECONDS))
        c.prefetch("first text ")                       // starts running at once
        waitFor { "first text " in backend.contexts }
        val cancelsBefore = backend.cancelCount.get()
        val done = CountDownLatch(1)
        c.submitCascade("first text ", listOf("cat", "cst")) { _, _ -> done.countDown() }
        assertTrue(done.await(8, TimeUnit.SECONDS))
        assertEquals(cancelsBefore, backend.cancelCount.get(), "a question does not cancel the running prefetch (it needs the same context)")
        // both waiting: a prefetch queued before a question still runs after it
        backend.stepDelayMs = 60
        val blocker = CountDownLatch(1)
        c.submitCascade("blocking text ", listOf("a")) { _, _ -> blocker.countDown() }   // occupies the worker
        engine.prefetch("later text ")
        val q = CountDownLatch(1)
        engine.score(dev.vibeboard.llm.ScoreRequest("question text ", listOf("x")), dev.vibeboard.llm.Purpose.DECISION) { q.countDown() }
        assertTrue(blocker.await(8, TimeUnit.SECONDS)); assertTrue(q.await(8, TimeUnit.SECONDS))
        waitFor { "later text " in backend.contexts }
        val order = backend.contexts.filter { it == "question text " || it == "later text " }
        assertEquals(listOf("question text ", "later text "), order.take(2), "a decision request goes before a prefetch: $order")
    }

    @Test fun aNewerPrefetchReplacesAWaitingOne() {
        backend.stepDelayMs = 60
        val c = core()
        val blocker = CountDownLatch(1)
        c.submitCascade("busy ", listOf("a")) { _, _ -> blocker.countDown() }
        val first = CopyOnWriteArrayList<Any?>()
        engine.prefetch("old text ") { first += it }
        engine.prefetch("new text ")
        assertTrue(blocker.await(8, TimeUnit.SECONDS))
        waitFor { "new text " in backend.contexts }
        waitFor { first.size == 1 }
        assertNull(first[0], "the replaced prefetch never ran")
        assertFalse("old text " in backend.contexts)
    }

    @Test fun everyCommittedWordRecordsTheModelTimeAndTokensSpentSinceThePreviousOne() {
        val c = core()
        c.onCommit("one") { "one" }                       // first word: the baseline, nothing recorded yet
        assertTrue(stages.none { it.first == "llm_word" })
        val done = CountDownLatch(1)
        c.submitCascade("some text here ", listOf("cat", "dog")) { _, _ -> done.countDown() }
        assertTrue(done.await(8, TimeUnit.SECONDS))
        waitFor { engine.busyTokens > 0 }
        c.onCommit("two") { "two" }
        val w = stages.filter { it.first == "llm_word" }
        assertEquals(1, w.size)
        assertTrue(w[0].second > 0, "tokens of the request counted: ${w[0]}")
        enabled = false
        c.onCommit("three") { "three" }
        assertEquals(1, stages.count { it.first == "llm_word" }, "switch off / no model: nothing recorded")
    }

    private fun result(literal: String, vararg hyp: Pair<String, Double>) = DecodeResult(
        literal, hyp.map { (t, s) -> Hypothesis(t, -1.0, -5.0, s, t == literal, 1) }, hyp.first().first)

    @Test fun cascadeScoresAreOnlyEverGivenForTheExactWordAndCandidatesTheyWereAskedForAndNotAfterAFieldChange() {
        val c = core(); c.warmForTest(); LlmGlue.setCoreForTest(c)
        val settings = CascadeLive.Settings(2.5, 40)
        val r = result("teh", "the" to -1.0, "teh" to -1.5, "tech" to -3.0)
        val e = CascadeLive.evaluate("teh", r, false, settings)
        assertEquals(-1, e.status, "unsure: a ticket waits for its request")
        assertTrue(CascadeLive.wantsRequest("teh"))
        CascadeLive.submitPending("teh") { "I saw " }
        waitFor { CascadeLive.scoresFor("teh", listOf("the", "teh", "tech")) != null }
        assertNull(CascadeLive.scoresFor("teh", listOf("the", "teh")), "another candidate set: no answer")
        assertNull(CascadeLive.scoresFor("tehh", listOf("the", "teh", "tech")), "another typed word: no answer")
        CascadeLive.reset()   // what a field change does (LlmGlue.fieldChanged)
        assertNull(CascadeLive.scoresFor("teh", listOf("the", "teh", "tech")), "after a field change nothing is reused")
    }

    @Test fun askEveryWordTreatsASureWordLikeAnUnsureOneAndIsOffByDefaultHere() {
        val c = core(); c.warmForTest(); LlmGlue.setCoreForTest(c)
        val settings = CascadeLive.Settings(2.5, 40)
        val sure = result("hello", "hello" to 0.0, "hells" to -20.0)
        val off = CascadeLive.evaluate("hello", sure, false, settings)
        assertEquals(CascadeLive.NOT_NEEDED, off.status); assertNull(off.ticket)
        assertFalse(CascadeLive.wantsRequest("hello"), "off: no request for a word the decoder is sure of")
        CascadeLive.askEveryWord = true
        val on = CascadeLive.evaluate("hello", sure, false, settings)
        assertEquals(-1, on.status, "on: the answer is awaited like an unsure word's"); assertNotNull(on.ticket)
        assertTrue(CascadeLive.wantsRequest("hello"))
        CascadeLive.submitPending("hello") { "I said " }
        waitFor { CascadeLive.scoresFor("hello", listOf("hello", "hells")) != null }
        val used = CascadeLive.evaluate("hello", sure, false, settings)
        assertEquals(CascadeLive.USED_READY, used.status, "the answer decides by the mixture")
        assertEquals("hello", used.output)
    }

    @Test fun theShadowAskTimesTheAnswerAgainstTheCommitAndNeverRefreshesTheSuggestions() {
        val c = core(); c.warmForTest(); LlmGlue.setCoreForTest(c)
        var refreshes = 0
        CascadeLive.refresh = Runnable { refreshes++ }
        try {
            val r = result("hello", "hello" to 0.0, "hells" to -20.0)
            assertTrue(CascadeLive.shadowEvaluate("hello", r, CascadeLive.Settings(2.5, 40)))
            CascadeLive.submitPending("hello") { "I said " }
            waitFor { CascadeLive.scoresFor("hello", listOf("hello", "hells")) != null }
            val t = CascadeLive.noteCommit("hello")!!
            assertEquals(0, refreshes, "a shadow answer changes nothing on screen")
            assertTrue(t.askedNs != 0L && t.answeredNs != 0L && t.committedNs >= t.answeredNs, "answered before the commit")
            assertNull(CascadeLive.noteCommit("other"), "another word: no ticket")
            assertFalse(CascadeLive.shadowEvaluate("a", result("a", "a" to 0.0), CascadeLive.Settings(2.5, 40)), "fewer than 2 letters (CascadeLive.MIN_LETTERS): not asked")
        } finally { CascadeLive.refresh = null }
    }

    /** the cascade's question for [w] at the key, queued at once; the answer takes [backend].stepDelayMs of real time per model call */
    private fun ask(w: String): CascadeLive.Eval {
        val e = CascadeLive.evaluate(w, result(w, w to 0.0, w + "s" to -20.0), false, CascadeLive.Settings(2.5, 40))
        CascadeLive.submitPending(w) { "I said " }
        return e
    }


    @Test fun theCommitDoesNotWaitForAnAnswerThatCannotComeInTimeAndTheLateAnswerIsKeptForTheLog() {
        val c = core(); c.warmForTest(); LlmGlue.setCoreForTest(c)
        CascadeLive.resetForTest(); CascadeLive.askEveryWord = true
        val log = TimingLog { 0L }
        Timing.log = log
        // fake clock: the test moves it; the model's answers (worker thread "vb-llm") arrive answerDelay after the test's "now"
        var fake = 1_000_000_000L
        var answerDelay = 3_000_000_000L
        CascadeLive.clockNs = { if (Thread.currentThread().name == "vb-llm") fake + answerDelay else fake }
        try {
            // no history yet: the commit waits the whole budget (as before the adaptive wait); the answer comes 3 s after the question
            backend.stepDelayMs = 150
            ask("first")
            fake += 10_000_000L
            var t0 = System.nanoTime()
            assertFalse(CascadeLive.beforeCommit("first", 40) { "I said " })
            assertTrue((System.nanoTime() - t0) / 1e6 >= 35, "no history: the full wait")
            waitFor { CascadeLive.scoresFor("first", listOf("first", "firsts")) != null }
            assertEquals(1, log.stages["cascade_wait_nohistory"]?.count)
            // three more answers of 3 s: on this device the answer comes long after any commit
            backend.stepDelayMs = 0
            for (w in listOf("second", "third", "fourth", "fourth2", "fourth3")) { ask(w); waitFor { CascadeLive.scoresFor(w, listOf(w, w + "s")) != null } }
            // the next word is committed 60 ms after its question: no wait at all
            backend.stepDelayMs = 150
            val e = ask("fifth")
            fake += 60_000_000L
            t0 = System.nanoTime()
            assertFalse(CascadeLive.beforeCommit("fifth", 40) { "I said " })
            val waited = (System.nanoTime() - t0) / 1e6
            assertTrue(waited < dev.vibeboard.testing.LoadScale.bound(20.0), "skipped: no wait ($waited ms)")
            assertEquals(1, log.stages["cascade_wait_skipped"]?.count)
            val ticket = e.ticket!!
            assertEquals(AdaptiveWait.Kind.SKIP, ticket.waitPlan)
            // the late answer still arrives and is kept: the log times it against the commit
            waitFor { ticket.answeredNs != 0L }
            assertTrue(ticket.scores != null && ticket.answeredNs > ticket.committedNs)
            val logged = CascadeLive.finalLog(-1, ticket, -1)
            assertEquals(CascadeLive.TIMED_OUT, logged.status); assertEquals(0f, logged.waitMs)
            // the device speeds up: answers within 20 ms push the slow ones out; a commit 5 ms after its question then waits, and only a little
            backend.stepDelayMs = 0; answerDelay = 20_000_000L
            repeat(AdaptiveWait.SIZE) { i -> val w = "fast$i"; ask(w); waitFor { CascadeLive.scoresFor(w, listOf(w, w + "s")) != null } }
            backend.stepDelayMs = 150
            val f = ask("sixth")
            fake += 5_000_000L
            assertFalse(CascadeLive.beforeCommit("sixth", 40) { "I said " })
            assertEquals(AdaptiveWait.Kind.WAIT, f.ticket!!.waitPlan)
            assertEquals(40L, f.ticket!!.plannedWaitMs, "the whole budget (p3-modelwait): the shortened plan is gone")
            assertEquals(1, log.stages["cascade_wait_taken"]?.count)
        } finally {
            Timing.log = null
            backend.stepDelayMs = 0
            CascadeLive.resetForTest()
        }
    }
}
