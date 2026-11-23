// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.TuningCandidate
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.Purpose
import dev.vibeboard.llm.ShadowScorer
import java.io.File
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The model-time budget in the glue: the shadow scoring sampled one word in N (weights 1/p), the cascade's request first, model time per purpose. */
class ShadowSampleTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val tuning = TuningLog { 0L }
    private val timings = CopyOnWriteArrayList<Pair<String, Float>>()
    private val ctxs = CopyOnWriteArrayList<ModelCtx>()
    private val order = CopyOnWriteArrayList<String>()
    private var live = 0L

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) =
            tuning.attachLm(eventId, candidateIndex, firstTokenLogprob, wholeWordLogprob, tokenCount)
        override fun attachStage(eventId: Long, stage: String, ms: Float) = tuning.attachStage(eventId, stage, ms)
        override fun timing(stage: String, ms: Float, n: Int) { timings += stage to ms; if (stage == "llm_score") order += "shadow" }
        override fun overlay(line: String) {}
        override fun attachCtx(eventId: Long, ctx: ModelCtx): Boolean { ctxs += ctx; return true }
    }

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-sample", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
    }

    @AfterTest fun tearDown() { engine.shutdown(); model.delete() }

    private fun core(every: Int, seed: Long): LlmGlueCore {
        val rnd = Random(seed)
        return LlmGlueCore({ true }, { live }, { l -> ShadowScorer(engine, l) }, sink, maxPending = 10_000,
            busy = { engine.busyMs to engine.busyTokens }, busyBy = { engine.busyMsByPurpose() to engine.busyTokensByPurpose() },
            sampleEvery = { every }, random = { rnd.nextDouble() })
    }

    /** one word the way the keyboard hooks drive the glue: suggestions for [typed], then its commit after [before] */
    private fun commit(c: LlmGlueCore, typed: String, before: String) {
        val id = tuning.begin(1, typed.length, listOf(TuningCandidate(0, 0, 0, typed.length, 0, true), TuningCandidate(0, 0, 1, typed.length + 1, 1, false)))
        live = id
        c.onSuggestions(id, typed) { listOf(typed, typed + "s") }
        c.onCommit(typed) { n -> (before + typed).takeLast(n) }
        live = 0L
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(2)
        assertTrue(cond(), "timed out waiting for $what")
    }

    private fun sampled() = timings.filter { it.first == "llm_shadow_sampled" }
    private fun unsampled() = timings.count { it.first == "llm_shadow_unsampled" }

    @Test fun oneWordInFourIsScoredWithWeightFourOnceTheContextIsWarm() {
        val c = core(4, 11)
        c.warmForTest()
        repeat(800) { i -> commit(c, "w${i % 7}", "some text before ") }
        waitUntil("the queue to drain") { c.pendingCount == 0 }
        val n = sampled().size
        assertEquals(800, n + unsampled(), "every committed word is either drawn or not")
        assertTrue(n in 150..250, "about a quarter of 800 (mean 200, sd 12): $n")
        assertTrue(sampled().all { it.second == 4f }, "weight 4 = 1/p")
        assertEquals(n, backend.scored.size, "exactly the drawn words were scored, no other")
        val shadowCtx = ctxs.filter { it.kind == 1 }
        assertTrue(shadowCtx.isNotEmpty() && shadowCtx.all { it.sampleWeight == 4 }, "the export carries the weight")
    }

    @Test fun whileTheContextIsColdEveryWordIsScoredWithWeightOne() {
        val c = core(4, 3)   // a new field: no warm context
        commit(c, "one", "a b c "); waitUntil("1") { c.pendingCount == 0 }
        commit(c, "two", "a b c "); waitUntil("2") { c.pendingCount == 0 }
        assertEquals(listOf(1f, 1f), sampled().map { it.second }, "the first evaluation is a full one: still cold for the second word")
        assertTrue(ctxs.filter { it.kind == 1 }.all { it.sampleWeight == 1 })
        assertTrue(c.cascadeReady(), "warm after an answer that reused the context")
        repeat(400) { commit(c, "w", "a b c ") }
        waitUntil("the queue to drain") { c.pendingCount == 0 }
        assertTrue(unsampled() in 240..360, "about three quarters of 400 are not drawn: ${unsampled()}")
        assertTrue(sampled().drop(2).all { it.second == 4f })
    }

    @Test fun everyWordIsScoredWhenTheSamplingIsOff() {
        val c = core(1, 5)
        c.warmForTest()
        repeat(50) { commit(c, "word", "x y ") }
        waitUntil("the queue to drain") { c.pendingCount == 0 }
        assertEquals(0, sampled().size + unsampled(), "no sampling entries when every word is scored")
        assertEquals(50, backend.scored.size)
        assertTrue(ctxs.filter { it.kind == 1 }.all { it.sampleWeight == 1 })
    }

    @Test fun theDrawKnowsNothingOfTheWord() {
        val c = core(4, 99)
        c.warmForTest()
        val drawn = IntArray(7); val seen = IntArray(7)
        repeat(1400) { i ->
            val len = 1 + i % 6
            val before = sampled().size
            commit(c, "abcdef".take(len), "x y ")
            seen[len]++
            if (sampled().size > before) drawn[len]++
        }
        // about 233 words of each length, a quarter drawn: mean 58, sd 6.6
        for (len in 1..6) assertTrue(drawn[len] in 35..82, "length $len: ${drawn[len]} of ${seen[len]}")
        waitUntil("the queue to drain") { c.pendingCount == 0 }
    }

    @Test fun theCascadeRequestIsAnsweredBeforeTheShadowScoringThatWasRunning() {
        backend.stepDelayMs = 40
        val c = core(1, 1)
        commit(c, "hello", "we said ")
        waitUntil("the shadow scoring runs") { "we said " in backend.contexts }
        c.submitCascade("we said hello ", listOf("there", "then")) { s, _ -> order += if (s != null) "cascade" else "cascade-null" }
        waitUntil("both answers") { order.size == 2 }
        assertEquals(listOf("cascade", "shadow"), order.toList(), "the decision does not wait for log-only work")
        assertEquals(listOf("we said ", "we said hello ", "we said "), backend.contexts.toList(), "the shadow scoring ran again after it, and was answered")
    }

    @Test fun aCascadeRequestReplacedBeforeItRanGetsNoScoresAndTheNewestIsAnswered() {
        backend.stepDelayMs = 40
        val c = core(1, 1)
        val got = ConcurrentHashMap<String, Boolean>()
        c.submitCascade("a ", listOf("x")) { s, _ -> got["first"] = s != null }
        waitUntil("the first runs") { "a " in backend.contexts }
        c.submitCascade("b ", listOf("x")) { s, _ -> got["second"] = s != null }
        c.submitCascade("c ", listOf("x")) { s, _ -> got["third"] = s != null }
        waitUntil("three outcomes") { got.size == 3 }
        assertEquals(mapOf("first" to true, "second" to false, "third" to true), got.toMap())
        assertTrue("b " !in backend.contexts, "the replaced request never ran")
    }

    @Test fun modelTimePerWordIsLoggedByPurpose() {
        val c = core(1, 1)
        c.warmForTest()
        commit(c, "one", "x y "); waitUntil("1") { c.pendingCount == 0 }
        val d = java.util.concurrent.CountDownLatch(1)
        c.submitCascade("x y one ", listOf("two")) { _, _ -> d.countDown() }
        d.await(5, java.util.concurrent.TimeUnit.SECONDS)
        Thread.sleep(50)
        commit(c, "two", "x y one ")
        val names = timings.map { it.first }.toSet()
        for (p in Purpose.NAMES) assertTrue("llm_word_$p" in names, "llm_word_$p: $names")
        assertTrue(timings.filter { it.first == "llm_word_decision" }.sumOf { it.second.toDouble() } >= 0.0)
    }
}
