// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.Quiet
import dev.vibeboard.collect.TuningCandidate
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "Only what typing needs" in the glue: the model still gets a request for each word (its context stays warm, which the cascade needs), for the typed word only. */
class QuietGlueTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val tuning = TuningLog { 0L }
    private val attached = CopyOnWriteArrayList<Int>()
    private var live = 0L

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?): Boolean { attached += candidateIndex; return tuning.attachLm(eventId, candidateIndex, firstTokenLogprob, wholeWordLogprob, tokenCount) }
        override fun attachStage(eventId: Long, stage: String, ms: Float) = tuning.attachStage(eventId, stage, ms)
        override fun timing(stage: String, ms: Float, n: Int) {}
        override fun overlay(line: String) {}
        override fun attachCtx(eventId: Long, ctx: ModelCtx): Boolean = true
    }

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-quiet", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
    }

    @AfterTest fun tearDown() { Quiet.on = false; engine.shutdown(); model.delete() }

    private fun core() = LlmGlueCore({ true }, { live }, { l -> ShadowScorer(engine, l) }, sink, maxPending = 100,
        busy = { engine.busyMs to engine.busyTokens }, busyBy = { engine.busyMsByPurpose() to engine.busyTokensByPurpose() })

    private fun commit(c: LlmGlueCore, typed: String) {
        val id = tuning.begin(1, typed.length, listOf(TuningCandidate(0, 0, 0, typed.length, 0, true), TuningCandidate(0, 0, 1, typed.length + 1, 1, false)))
        live = id
        c.onSuggestions(id, typed) { listOf(typed, typed + "s") }
        c.onCommit(typed) { n -> ("a b c " + typed).takeLast(n) }
        live = 0L
    }

    private fun drained(c: LlmGlueCore) { val end = System.currentTimeMillis() + 10_000; while (c.pendingCount != 0 && System.currentTimeMillis() < end) Thread.sleep(2); assertEquals(0, c.pendingCount) }

    @Test fun withoutTheSwitchEveryCandidateIsScored() {
        val c = core()
        commit(c, "one"); drained(c); commit(c, "two"); drained(c)
        Thread.sleep(50)
        assertTrue(attached.toSet() == setOf(0, 1), "$attached")
    }

    @Test fun withTheSwitchOnlyTheTypedWordIsScoredAndTheContextStaysWarm() {
        Quiet.on = true
        val c = core()
        commit(c, "one"); drained(c); commit(c, "two"); drained(c)
        Thread.sleep(50)
        assertTrue(attached.isNotEmpty() && attached.all { it == 0 }, "only candidate 0: $attached")
        assertTrue(c.cascadeReady(), "a request answered without evaluating the whole text again: the context is warm, as without the switch")
    }
}
