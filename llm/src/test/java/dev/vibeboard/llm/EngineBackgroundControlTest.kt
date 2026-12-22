// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A long chain of model-worker tasks (the prediction index build hands the lexicon to the tokenizer in chunks, one task after the other) used to hold every
 * decision request back until the whole chain was done: seconds of no model answers for the words typed meanwhile. A background task waits behind the decision,
 * context and prediction jobs, so a decision waits for the chunk that runs, not for the chain.
 */
class EngineBackgroundControlTest {
    private lateinit var model: File
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(b: FakeBackend): LlmEngine {
        val e = LlmEngine(b, "", LlmEngine.Settings()).also { engines += it }
        e.setModel(model.path)
        val l = CountDownLatch(1)
        e.score(ScoreRequest("warm up ", listOf("a"))) { l.countDown() }
        assertTrue(l.await(5, TimeUnit.SECONDS), "the model loads")
        // the callback runs inside the job: the worker still counts the warm-up as running ("shadow") for a moment after it, so wait until it has really finished
        val end = System.currentTimeMillis() + 5000
        while (e.workState() != "idle" && System.currentTimeMillis() < end) Thread.sleep(1)
        assertEquals("idle", e.workState(), "the warm-up job has finished")
        return e
    }

    /** a chain of [chunks] tasks of [chunkMs] each, every one queued by the one before it (as the index build does); the decision request comes while the first one runs */
    private fun run(background: Boolean): List<String> {
        val e = engine(FakeBackend(stepDelayMs = 1))
        val order = Collections.synchronizedList(ArrayList<String>())
        val chainDone = CountDownLatch(1)
        val chunks = 10
        fun step(i: Int) {
            if (i >= chunks) { order += "chain done"; chainDone.countDown(); return }
            e.exclusive({ Thread.sleep(30); i }, background = background) { order += "chunk $i"; step(i + 1) }
        }
        step(0)
        Thread.sleep(10)
        val answered = CountDownLatch(1)
        e.score(ScoreRequest("decision ", listOf("x")), Purpose.DECISION) { o -> if (o is LlmOutcome.Done<*>) order += "decision"; answered.countDown() }
        assertTrue(answered.await(10, TimeUnit.SECONDS), "the decision is answered")
        assertTrue(chainDone.await(10, TimeUnit.SECONDS), "the chain finishes")
        assertEquals(chunks + 2, order.size, "every chunk ran once, the decision once: $order")
        return order.toList()
    }

    @Test fun aDecisionRunsBetweenTheChunksOfABackgroundChain() {
        val order = run(background = true)
        assertTrue(order.indexOf("decision") < order.indexOf("chunk 2"), "the decision does not wait for the chain: $order")
        assertEquals((0 until 10).map { "chunk $it" } + "chain done", order.filter { it != "decision" }, "the chain itself runs in order")
    }

    @Test fun aBackgroundChainStillFinishesWhileDecisionsKeepArriving() {
        // the model is slow and a decision is always waiting (typing without a pause on a slow phone): the chain must still get its turns, or no prediction index is ever built
        val e = engine(FakeBackend(stepDelayMs = 8))
        val chainDone = CountDownLatch(1)
        val chunks = 10
        fun step(i: Int) {
            if (i >= chunks) { chainDone.countDown(); return }
            e.exclusive({ Thread.sleep(10); i }, background = true) { step(i + 1) }
        }
        step(0)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val feeder = Thread { var n = 0; while (!stop.get()) { e.score(ScoreRequest("d${n++} ", listOf("x")), Purpose.DECISION) { }; Thread.sleep(2) } }
        feeder.start()
        try { assertTrue(chainDone.await(8, TimeUnit.SECONDS), "the background chain finishes although decisions keep arriving") } finally { stop.set(true); feeder.join(2000) }
    }

    @Test fun theWorkStateNamesWhatTheWorkerIsDoing() {
        val e = engine(FakeBackend(stepDelayMs = 1))
        assertEquals("idle", e.workState())
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        e.exclusive({ inside.countDown(); release.await(5, TimeUnit.SECONDS) }) { }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertEquals("control", e.workState(), "a control task runs")
        release.countDown()
        val end = System.currentTimeMillis() + 5000
        while (e.workState() != "idle" && System.currentTimeMillis() < end) Thread.sleep(2)
        assertEquals("idle", e.workState())
    }

    @Test fun anOrdinaryControlChainStillRunsToTheEndFirst() {
        val order = run(background = false)
        assertTrue(order.indexOf("decision") > order.indexOf("chunk 9"), "ordinary control tasks keep their absolute priority: $order")
    }
}
