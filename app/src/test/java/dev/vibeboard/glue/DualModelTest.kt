// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.collect.DualLog
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.Quiet
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ScoreRequest
import dev.vibeboard.llm.ShadowScorer
import dev.vibeboard.predict.DualPredict
import dev.vibeboard.shadow.CascadeLive
import dev.vibeboard.shadow.DualModel
import java.io.File
import java.util.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two models at once on the glue side: the comparison model never changes a decision (a large random sample, comparison on and off), it is skipped and counted as skipped
 * while the live model has work, and a private field or quiet mode asks and records nothing.
 */
class DualModelTest {
    private lateinit var model: File
    private lateinit var cmpModel: File
    private lateinit var live: LlmEngine
    private lateinit var cmp: LlmEngine
    private val liveBackend = FakeBackend()
    private val cmpBackend = FakeBackend()
    // the wait budget is a wall-clock bound, and an answer that misses it starts the comparison's 3-second back-off (DualModel.noteLiveLate); these tests are about the comparison, not about the budget,
    // so it is generous: a loaded machine (a test run next to others) must not time the live answer out and skip the comparison (otherwise the first assertion saw the comparison skipped)
    private val settings = CascadeLive.Settings(2.5, 5000)

    private fun waitFor(why: () -> String = { "" }, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000   // the deadline only decides how long a real failure takes to show
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(3)
        assertTrue(cond(), "gave up waiting: " + why())
    }

    /** what a stuck comparison looked like (a failure of this test is rare and only shows under load, so the message has to explain it) */
    private fun diag(t: CascadeLive.Ticket) = "cmpStatus=${t.cmpStatus} liveScores=${t.lm != null} finished=${t.finished} live=${live.state} cmp=${cmp.state} liveIdle=${live.idleNow()} cmpIdle=${cmp.idleNow()} " +
        "liveCalls=${liveBackend.calls.joinToString(",")} cmpCalls=${cmpBackend.calls.joinToString(",")} cancels live=${liveBackend.cancelCount.get()} cmp=${cmpBackend.cancelCount.get()}"

    private fun core() = LlmGlueCore({ true }, { 0L }, { l -> ShadowScorer(live, l) }, object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) = false
        override fun attachStage(eventId: Long, stage: String, ms: Float) = false
        override fun timing(stage: String, ms: Float, n: Int) {}
        override fun overlay(line: String) {}
    }, modelReady = { live.state == LlmEngine.State.Ready || live.state == LlmEngine.State.Unloaded })

    @BeforeTest fun setUp() {
        Keep.resetForTest(); Quiet.on = false
        DualModel.resetLoadForTest()   // a back-off that an earlier test class left (a late live answer) must not skip this one's comparisons
        // A live call that a loaded machine delays past the 80 ms slow-call limit starts the 3-second back-off (the call listener that an earlier test class in the same JVM installed reports every
        // real call's wall time), and the comparison is skipped: the "idle live engine: the comparison runs" assertion failed under load. The tests here are about the comparison and the engine-busy
        // gate, so the limit is off; afterALateOrSlowLiveAnswerTheComparisonSkipsItsTurnForAWhile restores it (resetLoadForTest) because it is about the back-off.
        DualModel.slowLiveCallMs = Long.MAX_VALUE
        DualModel.gateMs = 60_000L   // the start gate's 25 ms grace for the live engine is wall-clock: wide here, the busy test narrows it (resetLoadForTest restores 25 ms)
        // one file per engine: an engine marks the file of its model while it loads it ("unfinished load" marker next to the file), and a second engine that starts loading the same
        // file at the same moment (both are preloaded together below) finds the marker, takes the load for an interrupted one and backs off for a minute: the engine that lost was
        // never loaded (seen under load as "not ready" for the comparison, or as a live decision that was never answered). The two models of the app are two files.
        model = File.createTempFile("vb-dualglue", ".gguf").apply { writeText("GGUF") }
        cmpModel = File.createTempFile("vb-dualglue-cmp", ".gguf").apply { writeText("GGUF") }
        live = LlmEngine(liveBackend).also { it.setModel(model.path) }
        cmp = LlmEngine(cmpBackend, threadName = "vb-llm2").also { it.setModel(cmpModel.path) }
        live.peer = cmp
        waitFor { live.state != LlmEngine.State.NoModel && cmp.state != LlmEngine.State.NoModel }
        val a = java.util.concurrent.CountDownLatch(2)
        val loadedOk = java.util.concurrent.atomic.AtomicInteger(0)
        live.preload { ok, _ -> if (ok) loadedOk.incrementAndGet(); a.countDown() }; cmp.preload { ok, _ -> if (ok) loadedOk.incrementAndGet(); a.countDown() }
        assertTrue(a.await(30, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(2, loadedOk.get(), "both models loaded")
        CascadeLive.resetForTest(); CascadeLive.askEveryWord = true
        DualModel.onForTest = true; DualModel.comparisonEngineForTest = cmp; DualModel.liveEngineForTest = live
        LlmGlue.setCoreForTest(core().also { it.warmForTest() })
    }

    @AfterTest fun tearDown() {
        live.shutdown(); cmp.shutdown(); model.delete(); cmpModel.delete()
        CascadeLive.resetForTest(); CascadeLive.askEveryWord = false; LlmGlue.setCoreForTest(null)
        DualModel.onForTest = null; DualModel.comparisonEngineForTest = null; DualModel.liveEngineForTest = null; DualModel.resetLoadForTest()
        Keep.resetForTest(); Quiet.on = false; DualPredict.reset()
    }

    private fun result(literal: String, vararg hyp: Pair<String, Double>) = DecodeResult(
        literal, hyp.map { (t, s) -> Hypothesis(t, -1.0, -5.0, s, t == literal, 1) }, hyp.first().first)

    /** one word through the live path: the decoder's decision, the request, the model's answer, the decision again; returns the final output and the ticket */
    private fun decide(word: String, vararg alts: String): Pair<String?, CascadeLive.Ticket?> {
        val r = result(word, *(listOf(word to -1.0) + alts.mapIndexed { i, a -> a to -1.5 - i }).toTypedArray())
        val first = CascadeLive.evaluate(word, r, false, settings)
        val t = first.ticket ?: return first.output to null
        CascadeLive.submitPending(word) { "I wrote " }
        waitFor { t.finished }
        val e = CascadeLive.evaluate(word, r, false, settings)
        return e.output to t
    }

    @Test fun theComparisonNeverChangesADecisionOverARandomSample() {
        val rnd = Random(11)
        val words = List(300) { i -> "w" + rnd.nextInt(100000) + "x".repeat(rnd.nextInt(3)) + i }
        val alts = words.map { w -> Array(1 + rnd.nextInt(3)) { k -> w + "abc".substring(0, k + 1) } }
        val off = ArrayList<String?>(); val on = ArrayList<String?>()
        DualModel.onForTest = false
        for ((i, w) in words.withIndex()) off += decide(w, *alts[i]).first
        CascadeLive.resetForTest(); CascadeLive.askEveryWord = true
        DualModel.onForTest = true
        // the comparison model answers differently (its fake scores are scrambled), so a change of a decision could not hide
        cmpBackend.scoreOf = { _, w -> -1f - (w.reversed().hashCode() and 0xff) / 20f }
        var compared = 0
        for ((i, w) in words.withIndex()) {
            val (out, t) = decide(w, *alts[i]); on += out
            if (t != null) { val end = System.currentTimeMillis() + 2000; while (t.cmpStatus == DualLog.NO_ANSWER && System.currentTimeMillis() < end) Thread.sleep(2); if (t.cmpStatus == DualLog.COMPARED) compared++ }
        }
        assertEquals(off, on, "300 words: the live decisions are the same with the comparison on and off")
        assertTrue(compared > 100, "the comparison really ran on the sample: $compared")
    }

    @Test fun whileTheLiveModelHasWorkTheComparisonIsSkippedAndCounted() {
        // The comparison's start gate waits GATE_MS (25 ms of wall clock) for the live engine to finish what it has just answered; on a starved machine the live worker needs longer than that to
        // return from its job, so the first comparison was skipped as busy, and the busy phase below depended on a second thread (enqueueing every 10 ms) keeping the engine busy: both are
        // timing. The idle phase gets a gate wide enough to outlast any delay (the live engine does become idle), the busy phase holds a live call open on a latch (busy for exactly as long as the
        // test says) with a short gate.
        // 2026-12-24 (gateflake): the idle phase asks the comparison ITSELF, not through the decision's own request. LlmEngine.enqueue ends with peer.abortLow() on the thread that enqueued the live
        // request (here this thread); when that thread is starved between releasing the queue lock and that call, the live worker has already answered, the answer has started the comparison, and
        // the late abort cancels it ("preempted": no answer, the status stays NO_ANSWER): measured about 1 in 400-600 cold JVMs with 16 busy loops, cmpCalls ended at setContext and the cancel count of the
        // comparison engine was 1. The decision below therefore runs with the comparison off; once it has returned (the abort has run) and the live engine is idle, nothing can cancel the comparison.
        DualModel.onForTest = false
        val (_, t) = decide("tehx", "thex")
        assertNotNull(t)
        waitFor({ diag(t!!) }) { t!!.finished && live.idleNow() }
        DualModel.onForTest = true
        val ticket = CascadeLive.Ticket("k1", "tehx", listOf("thex", "tehx"), 40, true)
        DualModel.afterLive(ticket, "I wrote ")
        waitFor({ diag(ticket) }) { ticket.cmpStatus != DualLog.NO_ANSWER && ticket.cmpStatus != 0 }
        assertEquals(DualLog.COMPARED, ticket.cmpStatus, "idle live engine: the comparison runs: " + diag(ticket))
        // a live engine that has work: one request is held inside the backend until the test opens the latch
        DualModel.gateMs = DualModel.GATE_MS
        val hold = java.util.concurrent.CountDownLatch(1)
        liveBackend.stepHold = hold
        val t2 = CascadeLive.Ticket("k", "teh", listOf("the", "teh"), 40, true)
        live.score(ScoreRequest("busy ", listOf("w"), 0L)) {}
        waitFor { !live.idleNow() }
        DualModel.afterLive(t2, "I wrote ")
        waitFor({ diag(t2) }) { t2.cmpStatus != DualLog.NO_ANSWER && t2.cmpStatus != 0 }
        assertEquals(DualLog.SKIPPED_BUSY, t2.cmpStatus, "busy live engine: " + diag(t2))
        assertEquals(null, t2.cmpScores)
        liveBackend.stepHold = null
        hold.countDown()
    }

    @Test fun afterALateOrSlowLiveAnswerTheComparisonSkipsItsTurnForAWhile() {
        DualModel.resetLoadForTest()
        val n = cmpBackend.contexts.size
        DualModel.noteLiveLate()
        assertTrue(DualModel.underLoad())
        val t = CascadeLive.Ticket("k", "teh", listOf("the", "teh"), 40, true)
        DualModel.afterLive(t, "I wrote ")
        assertEquals(DualLog.SKIPPED_BUSY, t.cmpStatus, "a late live answer: the comparison model is not asked")
        Thread.sleep(100)
        assertEquals(n, cmpBackend.contexts.size, "the comparison model was not even asked")
        // a live call that took longer than the slow-call limit starts the same back-off
        DualModel.resetLoadForTest()
        DualModel.liveCall(DualModel.SLOW_LIVE_CALL_MS * 2 * 1_000_000L, 0L)
        assertTrue(DualModel.underLoad())
        DualModel.resetLoadForTest()
        DualModel.liveCall(10 * 1_000_000L, 0L)
        assertTrue(!DualModel.underLoad(), "a quick call does not")
        // and the back-off ends: the comparison runs again
        val t2 = CascadeLive.Ticket("k2", "teh", listOf("the", "teh"), 40, true)
        DualModel.afterLive(t2, "I wrote ")
        waitFor { t2.cmpStatus == DualLog.COMPARED }
    }

    @Test fun aPrivateFieldOrQuietModeAsksNothingAndRecordsNothing() {
        val t = CascadeLive.Ticket("k", "teh", listOf("the", "teh"), 40, true)
        Keep.setPrivate(true)
        val n = cmpBackend.contexts.size
        DualModel.afterLive(t, "secret words ")
        Thread.sleep(150)
        assertEquals(0, t.cmpStatus, "private field: no record")
        assertEquals(n, cmpBackend.contexts.size, "private field: the comparison model was not even asked")
        Keep.setPrivate(false)
        val t2 = CascadeLive.Ticket("k2", "teh", listOf("the", "teh"), 40, true)
        Quiet.on = true
        DualModel.afterLive(t2, "quiet words ")
        Thread.sleep(150)
        assertEquals(0, t2.cmpStatus, "quiet mode: no record"); assertEquals(n, cmpBackend.contexts.size)
        Quiet.on = false
        DualModel.onForTest = false
        val t3 = CascadeLive.Ticket("k3", "teh", listOf("the", "teh"), 40, true)
        DualModel.afterLive(t3, "off words ")
        Thread.sleep(150)
        assertEquals(0, t3.cmpStatus, "switch off: nothing"); assertEquals(n, cmpBackend.contexts.size)
    }

    @Test fun anUnloadedComparisonModelIsSkippedAsNotReady() {
        val un = java.util.concurrent.CountDownLatch(1)
        cmp.unloadNow("test"); Thread.sleep(100)
        val t = CascadeLive.Ticket("k", "teh", listOf("the", "teh"), 40, true)
        DualModel.afterLive(t, "hello ")
        assertEquals(DualLog.SKIPPED_NOT_READY, t.cmpStatus)
        un.countDown()
    }
}
