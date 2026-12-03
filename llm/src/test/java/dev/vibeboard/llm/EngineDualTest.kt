// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Two models at once: the comparison engine never delays or shares the CPU with the live engine's work, and skips its turn when the live engine has some. */
class EngineDualTest {
    private lateinit var model: File
    private lateinit var modelCmp: File
    private val engines = ArrayList<LlmEngine>()
    private val liveBackend = FakeBackend(); private val cmpBackend = FakeBackend()
    private lateinit var live: LlmEngine
    private lateinit var cmp: LlmEngine

    @BeforeTest fun setUp() {
        // one file per engine: an engine marks the file of its model while it loads it ("unfinished load" marker next to the file), and a second engine that starts loading the same
        // file at the same moment finds the marker, takes the load for an interrupted one and backs off for a minute (the two models of the app are two files)
        model = File.createTempFile("vb-dual", ".gguf").apply { writeText("GGUF") }
        modelCmp = File.createTempFile("vb-dual-cmp", ".gguf").apply { writeText("GGUF") }
        live = LlmEngine(liveBackend, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it; it.setModel(model.path) }
        cmp = LlmEngine(cmpBackend, "", LlmEngine.Settings(), System::currentTimeMillis, ThreadCpu.NAME2).also { engines += it; it.setModel(modelCmp.path) }
        live.peer = cmp
        val a = Box<ScoreResult>(); val b = Box<ScoreResult>()
        live.score(ScoreRequest("hello ", listOf("world"), 1)) { a.cb(it) }; cmp.score(ScoreRequest("hello ", listOf("world"), 1)) { b.cb(it) }
        a.get(); b.get()   // both loaded
    }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete(); modelCmp.delete() }

    private class Box<T> { val latch = CountDownLatch(1); val ref = AtomicReference<LlmOutcome<T>>()
        fun cb(o: LlmOutcome<T>) { ref.set(o); latch.countDown() }
        fun get(): LlmOutcome<T> { assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome"); return ref.get() } }

    private fun untilRunning(b: FakeBackend, n0: Int) { val end = System.currentTimeMillis() + 5000; while (b.contexts.size <= n0 && System.currentTimeMillis() < end) Thread.sleep(2); assertTrue(b.contexts.size > n0, "the request never started") }

    @Test fun aLiveRequestAbortsTheComparisonsRunningCallAndIsAnsweredAtOnce() {
        cmpBackend.stepDelayMs = 400
        val low = Box<ScoreResult>()
        val n0 = cmpBackend.contexts.size
        cmp.scoreLow(ScoreRequest("good ", listOf("morning"), 0)) { low.cb(it) }
        untilRunning(cmpBackend, n0)
        cmpBackend.stepDelayMs = 0
        val t0 = System.nanoTime()
        val d = Box<ScoreResult>()
        live.score(ScoreRequest("good ", listOf("night"), 2), Purpose.DECISION) { d.cb(it) }
        assertIs<LlmOutcome.Done<ScoreResult>>(d.get())
        assertTrue((System.nanoTime() - t0) / 1e6 < 250, "the live decision did not wait for the comparison")
        assertIs<LlmOutcome.Superseded>(low.get(), "the comparison's call was aborted by the live work")
    }

    @Test fun aLowRequestOfTheLiveEngineDoesNotAbortTheComparison() {
        cmpBackend.stepDelayMs = 80
        val low = Box<ScoreResult>()
        val n0 = cmpBackend.contexts.size
        cmp.scoreLow(ScoreRequest("good ", listOf("morning"), 0)) { low.cb(it) }
        untilRunning(cmpBackend, n0)
        cmpBackend.stepDelayMs = 0
        val l = Box<ScoreResult>()
        live.scoreLow(ScoreRequest("good ", listOf("evening"), 0)) { l.cb(it) }
        assertIs<LlmOutcome.Done<ScoreResult>>(low.get())
        assertIs<LlmOutcome.Done<ScoreResult>>(l.get())
    }

    @Test fun theStartGateSkipsTheComparisonsTurnAndOnlyForTheLowestPriority() {
        var open = false
        cmp.startGate = { open }
        val a = Box<ScoreResult>()
        cmp.scoreLow(ScoreRequest("a ", listOf("b"), 0)) { a.cb(it) }
        val r = a.get()
        assertIs<LlmOutcome.Failed>(r); assertEquals("busy", r.reason)
        val n = Box<ScoreResult>()
        cmp.score(ScoreRequest("a ", listOf("b"), 0)) { n.cb(it) }
        assertIs<LlmOutcome.Done<ScoreResult>>(n.get(), "the gate is for the lowest priority only")
        open = true
        val c = Box<ScoreResult>()
        cmp.scoreLow(ScoreRequest("a ", listOf("c"), 0)) { c.cb(it) }
        assertIs<LlmOutcome.Done<ScoreResult>>(c.get())
    }

    /** a job's callback runs inside the job: the engine is idle a moment after the answer */
    private fun untilIdle(e: LlmEngine) { val end = System.currentTimeMillis() + 5000; while (!e.idleNow() && System.currentTimeMillis() < end) Thread.sleep(2); assertTrue(e.idleNow()) }

    @Test fun idleNowIsFalseWhileAJobRunsOrWaitsAndTrueOtherwise() {
        untilIdle(live)
        liveBackend.stepDelayMs = 150
        val a = Box<ScoreResult>(); val n0 = liveBackend.contexts.size
        live.score(ScoreRequest("x ", listOf("y"), 0)) { a.cb(it) }
        untilRunning(liveBackend, n0)
        assertFalse(live.idleNow())
        liveBackend.stepDelayMs = 0
        a.get()
        untilIdle(live)
    }

    @Test fun nextWordsAtTheLowestPriorityRunWhenAloneAndAreAbortedByLiveWork() {
        val a = Box<NextWordsResult>()
        cmp.nextWordsLow("we met at the ", "", 3) { a.cb(it) }
        assertIs<LlmOutcome.Done<NextWordsResult>>(a.get())
        cmpBackend.stepDelayMs = 400
        val b = Box<NextWordsResult>(); val n0 = cmpBackend.contexts.size
        cmp.nextWordsLow("we met at the ", "", 3) { b.cb(it) }
        untilRunning(cmpBackend, n0)
        cmpBackend.stepDelayMs = 0
        live.prefetch("hello ")
        assertIs<LlmOutcome.Superseded>(b.get())
    }
}
