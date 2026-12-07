// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Bug hunt 6, A: a request that runs while the model is replaced must not answer with the old model's numbers.
 * The replacement arrives when the running native call has passed its last cancellation check (the fake backend scores, then the
 * test replaces the model from inside the scoring hook, the way a model import on another thread can land at that moment).
 */
class VbHunt6ATest {
    private lateinit var modelA: File
    private lateinit var modelB: File
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() {
        modelA = File.createTempFile("vb-llm-a", ".gguf").apply { writeText("GGUF") }
        modelB = File.createTempFile("vb-llm-b", ".gguf").apply { writeText("GGUF") }
    }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; modelA.delete(); modelB.delete() }

    private fun engine(b: FakeBackend) = LlmEngine(b, "", LlmEngine.Settings()).also { engines += it }

    @Test fun aScoreThatFinishesWhileTheModelIsReplacedIsSuperseded() {
        val b = FakeBackend()
        val e = engine(b)
        e.setModel(modelA.path, identity = "A")
        val once = AtomicBoolean()
        b.scoreOf = { _, _ -> if (once.compareAndSet(false, true)) e.setModel(modelB.path, identity = "B"); -1f }
        val latch = CountDownLatch(1); val ref = AtomicReference<LlmOutcome<ScoreResult>>()
        e.score(ScoreRequest("so ", listOf("fun"), 1L)) { ref.set(it); latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome")
        assertIs<LlmOutcome.Superseded>(ref.get(), "the answer was made by model A, which is gone")
    }

    @Test fun aPredictionThatFinishesWhileTheModelIsReplacedIsSuperseded() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)) }
        val e = engine(b)
        e.setModel(modelA.path, identity = "A")
        val once = AtomicBoolean()
        b.scoreOf = { _, _ -> if (once.compareAndSet(false, true)) e.setModel(modelB.path, identity = "B"); -1f }
        val latch = CountDownLatch(1); val ref = AtomicReference<LlmOutcome<PredictResult>>()
        e.predict("so ", 5, { listOf("fun") }) { ref.set(it); latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome")
        assertIs<LlmOutcome.Superseded>(ref.get(), "the answer was made by model A, which is gone")
    }

    @Test fun theBoundaryTapIsNotGivenTheOldModelsDistributionAfterTheSwitch() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)) }
        val e = engine(b)
        e.setModel(modelA.path, identity = "A")
        e.boundaryTokens = 1
        val tapped = AtomicBoolean()
        e.boundaryTap = LlmEngine.BoundaryTap { _, _, _ -> tapped.set(true) }
        val once = AtomicBoolean()
        e.emojiTap = { _, _ -> if (once.compareAndSet(false, true)) e.setModel(modelB.path, identity = "B") }
        val latch = CountDownLatch(1)
        e.predict("so ", 1, { emptyList() }) { latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome")
        assertFalse(tapped.get(), "the key-target table of model A must not be stored after model B was set")
        assertTrue(once.get(), "the switch happened inside the job")
    }
}
