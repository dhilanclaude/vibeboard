// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.collect.CommitKind
import dev.vibeboard.collect.TuningCandidate
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.collect.TuningOutcome
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The cascade's request in the glue: one request at the engine at a time, in front of the queued shadow scoring, warm-context rule, answers on the worker. */
class CascadeGlueTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val tuning = TuningLog { 0L }
    private var live = 0L
    private val stages = CopyOnWriteArrayList<String>()
    private var now = 1_000L
    private lateinit var core: LlmGlueCore

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) =
            tuning.attachLm(eventId, candidateIndex, firstTokenLogprob, wholeWordLogprob, tokenCount)
        override fun attachStage(eventId: Long, stage: String, ms: Float) = tuning.attachStage(eventId, stage, ms)
        override fun timing(stage: String, ms: Float, n: Int) { stages += stage }
        override fun overlay(line: String) {}
    }

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-cglue", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        core = LlmGlueCore({ true }, { live }, { l -> ShadowScorer(engine, l) }, sink, nowMs = { now })
    }

    @AfterTest fun tearDown() { engine.shutdown(); model.delete() }

    private fun commitWord(typed: String, candidates: List<String>) {
        val id = tuning.begin(1, typed.length, candidates.map { TuningCandidate(0, 0, 0, it.length, 0, it == typed) }, typed, candidates)
        if (live != 0L) tuning.discard(live)
        live = id
        core.onSuggestions(id, typed) { candidates }
        core.onCommit(typed) { n -> ("hello " + typed).takeLast(n) }
        live = 0L
    }

    private fun waitIdle() {
        val end = System.currentTimeMillis() + 8000
        while (core.pendingCount != 0 && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals(0, core.pendingCount)
    }

    @Test fun theContextIsWarmAfterAnAnswerInThisFieldAndColdAfterAFieldChangeOrAWhile() {
        assertFalse(core.cascadeReady(), "nothing answered yet: cold")
        commitWord("hello", listOf("hello", "hullo")); waitIdle()           // the first answer after the model was loaded evaluates the whole text: still cold
        commitWord("hello", listOf("hello", "hullo")); waitIdle()
        assertTrue(core.cascadeReady(), "a request of this field was answered without a full re-evaluation")
        now += LlmGlueCore.WARM_MS + 1
        assertFalse(core.cascadeReady(), "long ago")
        commitWord("world", listOf("world", "word")); waitIdle()
        assertTrue(core.cascadeReady())
        core.clearSeen()
        assertFalse(core.cascadeReady(), "a new field: cold")
    }

    @Test fun theAnswerCarriesTheWordEndOddsOfEveryString() {
        backend.emojiAfter = { if (it == "cat") 0.125f else -1f }
        commitWord("one", listOf("one", "ones")); waitIdle()
        val done = CountDownLatch(1)
        var odds: FloatArray? = null
        core.submitCascade("ctx ", listOf("cat", "cst"), { odds = it }) { _, _ -> done.countDown() }
        assertTrue(done.await(8, TimeUnit.SECONDS))
        assertEquals(listOf(-1f, -1f, -1f, 0.125f, -1f, -1f, -1f, -1f), odds!!.toList())
    }

    /** the model-time budget (dev.vibeboard.llm.Purpose): the cascade's request is the decision request, first; log-only shadow scoring is last */
    @Test fun theCascadeRequestGoesBeforeShadowRequestsAndTheScoresComeBackOnTheWorkerThread() {
        backend.stepDelayMs = 40
        commitWord("one", listOf("one", "ones"))        // in flight
        val end = System.currentTimeMillis() + 8000
        while (backend.contexts.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(2)   // "one" is running (after the model loaded)
        commitWord("two", listOf("two", "twos"))        // queued
        val done = CountDownLatch(1)
        var scores: DoubleArray? = null; var thread = ""
        core.submitCascade("ctx ", listOf("cat", "cst")) { s, _ -> scores = s; thread = Thread.currentThread().name; done.countDown() }
        assertTrue(done.await(8, TimeUnit.SECONDS))
        waitIdle()
        val order = backend.scored.map { it.first() }
        val cat = order.indexOf("cat")
        assertTrue(cat >= 0 && order.indexOf("two") > cat, "the cascade goes before the queued shadow request: $order")
        assertTrue(order.lastIndexOf("one") >= 0 && order.count { it == "two" } == 1, "the running shadow request is answered (put back if it was aborted): $order")
        assertEquals(2, scores!!.size); assertTrue(scores!!.all { it.isFinite() })
        assertTrue(thread != Thread.currentThread().name, "answered on the model's worker, not on the caller")
        assertEquals(1, stages.count { it == "llm_cascade_score" })
        assertEquals(0, backend.callsWithoutModel.get())
    }

    @Test fun aNewerCascadeRequestReplacesAWaitingOneWhichGetsNoAnswer() {
        backend.stepDelayMs = 40
        core.submitCascade("z ", listOf("w")) { _, _ -> }   // a running decision request is never interrupted: the next one waits behind it
        val end = System.currentTimeMillis() + 8000
        while ("z " !in backend.contexts && System.currentTimeMillis() < end) Thread.sleep(2)
        val first = CopyOnWriteArrayList<DoubleArray?>(); val second = CountDownLatch(1)
        core.submitCascade("a ", listOf("x", "y")) { s, _ -> first += s }
        core.submitCascade("b ", listOf("p", "q")) { _, _ -> second.countDown() }
        assertTrue(second.await(8, TimeUnit.SECONDS)); waitIdle()
        assertEquals(1, first.size); assertEquals(null, first[0], "superseded while waiting: no scores")
    }
}
