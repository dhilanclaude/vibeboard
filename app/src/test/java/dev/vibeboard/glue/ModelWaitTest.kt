// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import dev.vibeboard.shadow.AdaptiveWait
import dev.vibeboard.shadow.AdaptiveWait.Kind
import dev.vibeboard.shadow.CascadeLive
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The commit's wait for the model (docs/engine-decoder.md section 144): the wait is always the whole budget while the answer is not there (the old adaptive rule skipped or
 * shortened it for many words, to no gain), never longer than the budget, ends as soon as the answer is there, and the keys pressed during it are neither lost nor reordered.
 */
class ModelWaitTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) = false
        override fun attachStage(eventId: Long, stage: String, ms: Float) = false
        override fun timing(stage: String, ms: Float, n: Int) {}
        override fun overlay(line: String) {}
    }

    private fun core() = LlmGlueCore({ true }, { 0L }, { l -> ShadowScorer(engine, l) }, sink,
        modelReady = { engine.state == LlmEngine.State.Ready || engine.state == LlmEngine.State.Unloaded },
        prefetcher = { c -> engine.prefetch(c) }, busy = { engine.busyMs to engine.busyTokens })

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-wait", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        val end = System.currentTimeMillis() + 8000
        while (engine.state == LlmEngine.State.NoModel && System.currentTimeMillis() < end) Thread.sleep(5)
        CascadeLive.resetForTest(); CascadeLive.askEveryWord = true
        val c = core(); c.warmForTest(); LlmGlue.setCoreForTest(c)
    }

    @AfterTest fun tearDown() { backend.stepDelayMs = 0; engine.shutdown(); model.delete(); CascadeLive.resetForTest(); CascadeLive.askEveryWord = false; LlmGlue.setCoreForTest(null) }

    private fun result(literal: String, vararg hyp: Pair<String, Double>) = DecodeResult(
        literal, hyp.map { (t, s) -> Hypothesis(t, -1.0, -5.0, s, t == literal, 1) }, hyp.first().first)

    /** the cascade's question for [w] at the key, queued at once; the answer takes [backend].stepDelayMs of real time per model call */
    private fun ask(w: String): CascadeLive.Eval {
        val e = CascadeLive.evaluate(w, result(w, w to 0.0, w + "s" to -20.0), false, CascadeLive.Settings(2.5, 60))
        CascadeLive.submitPending(w) { "I said " }
        return e
    }

    // ---- the plan ----

    @Test fun theOldRuleSkippedOrShortenedTheWaitAndThePlanNowAlwaysTakesTheWholeBudget() {
        // requests replaced by the next key's request after 400 ms: the old rule counted each as "the answer would have taken longer" and skipped the wait
        val replaced = AdaptiveWait().apply { repeat(5) { noAnswer(400f) } }
        assertEquals(Kind.SKIP, replaced.plan(50f, 60).kind, "the old rule")
        val p = replaced.planAlways(50f, 60)
        assertEquals(Kind.WAIT, p.kind); assertEquals(60L, p.waitMs)
        // a mixed history with few hits: the old rule waited only a grace of 10 ms
        val few = AdaptiveWait().apply { answered(100f); answered(30f); answered(120f); answered(28f); noAnswer(20f) }
        assertEquals(Kind.GRACE, AdaptiveWait().apply { repeat(5) { noAnswer(70f) } }.plan(50f, 40).kind)
        assertEquals(60L, few.planAlways(10f, 60).waitMs)
        // a fast device: the old rule waited until the latest recent answer plus 4 ms
        val fast = AdaptiveWait().apply { repeat(AdaptiveWait.SIZE) { answered(20f) } }
        assertEquals(19L, fast.plan(5f, 40).waitMs, "the old rule: shortened")
        assertEquals(60L, fast.planAlways(5f, 60).waitMs)
        assertEquals(40L, fast.planAlways(5f, 40).waitMs)
        // no history: the whole budget as before
        assertEquals(Kind.NO_HISTORY, AdaptiveWait().planAlways(0f, 60).kind)
    }

    @Test fun theOnlyWaitsLeftOutAreABudgetOfZeroAndADeviceThatHardlyEverAnswersInTime() {
        assertEquals(0L, AdaptiveWait().apply { repeat(8) { answered(20f) } }.planAlways(5f, 0).waitMs, "budget 0: never wait")
        val slow = AdaptiveWait().apply { repeat(6) { answered(2500f) } }
        assertEquals(Kind.SKIP, slow.planAlways(20f, 60).kind, "six answers, none within the budget")
        val fewSlow = AdaptiveWait().apply { repeat(5) { answered(2500f) } }
        assertEquals(Kind.WAIT, fewSlow.planAlways(20f, 60).kind, "too few answers to say")
        val mixed = AdaptiveWait().apply { repeat(5) { answered(2500f) }; repeat(2) { answered(40f) } }
        assertEquals(Kind.WAIT, mixed.planAlways(20f, 60).kind, "two of seven came in time: wait")
        // answers that took less than the request's age say nothing about a request that is still out; at age 5 the ten fast answers are informative and hit
        val bimodal = AdaptiveWait().apply { repeat(10) { answered(10f) }; repeat(6) { answered(2500f) } }
        assertEquals(Kind.WAIT, bimodal.planAlways(5f, 60).kind)
        // requests that ended without an answer never make a device hopeless
        val replaced = AdaptiveWait().apply { repeat(40) { noAnswer(900f) } ; answered(20f) }
        assertEquals(Kind.WAIT, replaced.planAlways(10f, 60).kind)
    }

    // ---- through the commit ----

    @Test fun anAnswerThatComesWithinTheBudgetIsWaitedForAndUsed() {
        backend.stepDelayMs = 10                       // the answer takes about 20 ms
        ask("alpha")
        // history that made the old rule skip: requests replaced after 400 ms
        repeat(5) { CascadeLive.answerTimes.noAnswer(400f) }
        // The wait is the ticket's latch, asked for the planned budget. The test records that budget and gives the latch a deadline far beyond any load, so that how long the model's thread needs
        // on a busy machine decides nothing (the 150 ms of the real call raced the 20 ms answer under load): the wait ends when the answer is there (the latch opens, well before 60 s), not at its deadline.
        val asked = AtomicLong(-1)
        CascadeLive.awaitAnswer = { l, ms -> asked.set(ms); l.await(60, TimeUnit.SECONDS) }
        val used = CascadeLive.beforeCommit("alpha", 150) { "I said " }
        assertTrue(used, "the answer arrived during the wait: the text uses it")
        assertEquals(150L, asked.get(), "where the old rule skipped, the wait was planned at the whole budget")
        assertTrue(CascadeLive.scoresFor("alpha", listOf("alpha", "alphas")) != null)
    }

    @Test fun theWaitIsNeverLongerThanTheBudgetAndItIsTheWholeBudgetEvenWhereTheOldRuleSkipped() {
        backend.stepDelayMs = 400                      // the answer takes about 800 ms
        val e = ask("beta")
        repeat(5) { CascadeLive.answerTimes.noAnswer(400f) }
        // the wait runs out (the fake wait returns at once with "no answer"): what is checked is the time the product asked to wait, which is exact; a stopwatch around a real 60 ms wait was only as good as the machine's scheduling
        val asked = AtomicLong(-1)
        CascadeLive.awaitAnswer = { _, ms -> asked.set(ms); false }
        val used = CascadeLive.beforeCommit("beta", 60) { "I said " }
        assertFalse(used, "no answer in time: the decoder's own decision")
        assertEquals(60L, asked.get(), "the whole budget was waited for, not skipped, and never more than the budget")
        assertEquals(Kind.WAIT, e.ticket!!.waitPlan)
        assertEquals(60L, e.ticket!!.plannedWaitMs)
    }

    @Test fun aBudgetOfZeroDoesNotWait() {
        backend.stepDelayMs = 400
        ask("gamma")
        val waits = AtomicLong(0)
        CascadeLive.awaitAnswer = { _, _ -> waits.incrementAndGet(); false }
        assertFalse(CascadeLive.beforeCommit("gamma", 0) { "I said " })
        assertEquals(0L, waits.get(), "no wait at all")
    }

    @Test fun keysPressedWhileTheCommitWaitsAreNeitherLostNorReordered() {
        // the main thread is one queue that handles one event at a time in the order they came: the Space handler blocks it for at most the budget, the keys behind it wait, and none is dropped
        backend.stepDelayMs = 400
        ask("delta")
        val main = Executors.newSingleThreadExecutor()
        val seen = CopyOnWriteArrayList<String>()
        // the Space handler's wait is held open by a latch of the test (a real 60 ms wait and a 10 ms sleep before the keys raced each other on a loaded machine): the keys are queued while the handler
        // is certainly inside its wait, then the wait runs out with no answer
        val asked = AtomicLong(-1)
        val inWait = CountDownLatch(1)
        val runOut = CountDownLatch(1)
        CascadeLive.awaitAnswer = { _, ms -> asked.set(ms); inWait.countDown(); runOut.await(30, TimeUnit.SECONDS); false }
        main.execute { seen += "d"; seen += "e" }
        main.execute {
            CascadeLive.beforeCommit("delta", 60) { "I said " }
            seen += "space"
        }
        assertTrue(inWait.await(30, TimeUnit.SECONDS), "the Space handler is waiting")
        val keys = (0 until 8).map { "k$it" }
        keys.forEach { k -> main.execute { seen += k } }
        assertEquals(listOf("d", "e"), seen.toList(), "the keys behind the waiting handler wait their turn")
        runOut.countDown()
        main.shutdown()
        assertTrue(main.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(listOf("d", "e", "space") + keys, seen.toList(), "every key, in order")
        assertEquals(60L, asked.get(), "the Space handler blocked the queue for at most the budget")
    }
}
