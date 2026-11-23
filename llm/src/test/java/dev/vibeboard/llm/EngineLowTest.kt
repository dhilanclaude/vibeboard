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
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The lowest-priority score request (the right-context check of the previous word): never loads the model, runs last, is cancelled by anything else. */
class EngineLowTest {
    private lateinit var model: File
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(b: FakeBackend) = LlmEngine(b, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it; it.setModel(model.path) }

    private class Box<T> { val latch = CountDownLatch(1); val ref = AtomicReference<LlmOutcome<T>>()
        fun cb(o: LlmOutcome<T>) { ref.set(o); latch.countDown() }
        fun get(): LlmOutcome<T> { assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome"); return ref.get() } }

    /** waits until the backend was given a new context: the low request runs (it sleeps in its steps from then on) */
    private fun untilRunning(b: FakeBackend, n0: Int) { val end = System.currentTimeMillis() + 5000; while (b.contexts.size <= n0 && System.currentTimeMillis() < end) Thread.sleep(2); assertTrue(b.contexts.size > n0, "the low request did not start") }

    @Test fun withoutALoadedModelItIsDroppedAndNothingIsLoaded() {
        val b = FakeBackend(); val e = engine(b)
        val box = Box<ScoreResult>()
        e.scoreLow(ScoreRequest("hello ", listOf("world"), 0)) { box.cb(it) }
        assertIs<LlmOutcome.NoModel>(box.get())
        assertEquals(0, b.loadCount.get(), "the lowest-priority request never loads the model")
    }

    @Test fun itRunsWhenNothingElseWaitsAndAnotherRequestCancelsIt() {
        val b = FakeBackend(); val e = engine(b)
        val first = Box<ScoreResult>()
        e.score(ScoreRequest("hello ", listOf("world"), 1)) { first.cb(it) }
        assertIs<LlmOutcome.Done<ScoreResult>>(first.get())          // loaded now
        // answered when alone
        val low = Box<ScoreResult>()
        e.scoreLow(ScoreRequest("hello ", listOf("world", "world peace"), 0)) { low.cb(it) }
        val r = low.get()
        assertIs<LlmOutcome.Done<ScoreResult>>(r)
        assertEquals(2, r.value.score.words.size)
        // a slow low request is cancelled by a score request that arrives while it runs; the score request is answered
        b.stepDelayMs = 300
        val low2 = Box<ScoreResult>()
        val n0 = b.contexts.size; e.scoreLow(ScoreRequest("good ", listOf("morning"), 0)) { low2.cb(it) }
        untilRunning(b, n0)
        b.stepDelayMs = 0
        val other = Box<ScoreResult>()
        val t0 = System.nanoTime()
        e.score(ScoreRequest("good ", listOf("night"), 2)) { other.cb(it) }
        assertIs<LlmOutcome.Done<ScoreResult>>(other.get())
        assertTrue((System.nanoTime() - t0) / 1e6 < 250, "the score request did not wait for the low one")
        assertIs<LlmOutcome.Superseded>(low2.get())
        // a waiting low request is replaced by a newer one
        b.stepDelayMs = 200
        val busy = Box<ScoreResult>()
        e.score(ScoreRequest("a ", listOf("b"), 3)) { busy.cb(it) }
        Thread.sleep(30)
        val old = Box<ScoreResult>(); val new = Box<ScoreResult>()
        e.scoreLow(ScoreRequest("a ", listOf("c"), 0)) { old.cb(it) }
        e.scoreLow(ScoreRequest("a ", listOf("d"), 0)) { new.cb(it) }
        assertIs<LlmOutcome.Superseded>(old.get())
        b.stepDelayMs = 0
        assertIs<LlmOutcome.Done<ScoreResult>>(busy.get())
        assertIs<LlmOutcome.Done<ScoreResult>>(new.get(), "runs after the score request")
    }

    @Test fun aPredictionOrPrefetchCancelsARunningLowRequest() {
        val b = FakeBackend(); val e = engine(b)
        val first = Box<ScoreResult>()
        e.score(ScoreRequest("hello ", listOf("world"), 1)) { first.cb(it) }
        first.get()
        b.stepDelayMs = 300
        val low = Box<ScoreResult>()
        val n0 = b.contexts.size; e.scoreLow(ScoreRequest("good ", listOf("morning"), 0)) { low.cb(it) }
        untilRunning(b, n0)
        b.stepDelayMs = 0
        e.prefetch("good ")
        assertIs<LlmOutcome.Superseded>(low.get())
        b.stepDelayMs = 300
        val low2 = Box<ScoreResult>()
        val n1 = b.contexts.size; e.scoreLow(ScoreRequest("good ", listOf("evening"), 0)) { low2.cb(it) }
        untilRunning(b, n1)
        b.stepDelayMs = 0
        val p = Box<PredictResult>()
        e.predict("good ", 4, { emptyList() }) { p.cb(it) }
        assertIs<LlmOutcome.Superseded>(low2.get())
        p.get()
    }
}
