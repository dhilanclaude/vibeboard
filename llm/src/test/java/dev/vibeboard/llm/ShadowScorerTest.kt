// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShadowScorerTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val results = java.util.Collections.synchronizedList(ArrayList<LlmResult>())

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
    }

    @AfterTest fun tearDown() { engine.shutdown(); model.delete() }

    private fun waitFor(n: Int) {
        val end = System.currentTimeMillis() + 5000
        while (results.size < n && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(results.size >= n, "expected $n results, got ${results.size}")
    }

    @Test fun reportsScoresPerCandidateInOrderAndTheTypedWord() {
        val scorer = ShadowScorer(engine, { results += it })
        scorer.onSuggestions("I am going to th", "th", listOf("the", "this", "that"), 42)
        waitFor(1)
        val r = results.single()
        assertEquals(42L, r.eventId)
        assertEquals(listOf("the", "this", "that"), r.candidates.map { it.word })
        assertNotNull(r.typedWord)
        assertEquals("th", r.typedWord!!.word)
        assertTrue(r.candidates.all { it.wholeWordLogProb.isFinite() && it.wholeWordLogProb <= it.firstTokenLogProb })
        assertTrue(r.contextTokens > 0 && r.tokensEvaluated > 0)
    }

    @Test fun typedWordIsNotPartOfTheContext() {
        val scorer = ShadowScorer(engine, { results += it })
        scorer.onSuggestions("I am going to th", "th", listOf("the"), 1)
        waitFor(1)
        // the fake scores depend on the end of the context it was given
        val direct = FakeBackend().apply { load("x", 512, 4); setContext("I am going to ") }
        assertEquals(direct.score("the").logProb, results.single().candidates.single().wholeWordLogProb)
    }

    @Test fun emptyTypedWordAndNoCandidates() {
        val scorer = ShadowScorer(engine, { results += it })
        scorer.onSuggestions("Hello ", "", listOf("world"), 1)
        waitFor(1)
        assertNull(results.single().typedWord)
        scorer.onSuggestions("Hello ", "", emptyList(), 2)   // nothing to score: no request
        Thread.sleep(100)
        assertEquals(1, results.size)
    }

    @Test fun disabledScorerDoesNothing() {
        val on = AtomicBoolean(false)
        val scorer = ShadowScorer(engine, { results += it }, { on.get() })
        scorer.onSuggestions("Hello ", "", listOf("world"), 1)
        Thread.sleep(100)
        assertTrue(results.isEmpty() && backend.calls.isEmpty())
        on.set(true)
        scorer.onSuggestions("Hello ", "", listOf("world"), 2)
        waitFor(1)
    }

    @Test fun newerRequestReplacesOlderOne() {
        backend.stepDelayMs = 300
        val scorer = ShadowScorer(engine, { results += it })
        val warm = CountDownLatch(1)
        engine.preload { _, _ -> warm.countDown() }
        warm.await(5, TimeUnit.SECONDS)
        scorer.onSuggestions("a ", "", listOf("x"), 1)
        Thread.sleep(60)
        scorer.onSuggestions("a b ", "", listOf("x"), 2)
        scorer.onSuggestions("a b c ", "", listOf("x"), 3)
        waitFor(1)
        Thread.sleep(800)
        assertEquals(listOf(3L), results.map { it.eventId })
    }
}
