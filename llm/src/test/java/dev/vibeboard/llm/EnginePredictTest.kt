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

/** [LlmEngine.predict]: one worker job (context, next tokens, gather, whole-word scoring) with a fake backend. */
class EnginePredictTest {
    private lateinit var model: File
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(b: FakeBackend) = LlmEngine(b, "", LlmEngine.Settings()).also { engines += it }

    private fun LlmEngine.predictAndWait(text: String, gather: (List<TokenScore>) -> List<String>): LlmOutcome<PredictResult> {
        val latch = CountDownLatch(1); val ref = AtomicReference<LlmOutcome<PredictResult>>()
        predict(text, 50, gather) { ref.set(it); latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome")
        return ref.get()
    }

    @Test fun contextTokensGatherAndScoringRunInOneJobOnTheWorker() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(7, -1f), TokenScore(9, -2f)) }
        val e = engine(b); e.setModel(model.path)
        var gatherThread = ""
        var seen = emptyList<TokenScore>()
        val r = e.predictAndWait("That was funny ") { top -> gatherThread = Thread.currentThread().name; seen = top; listOf("lol", "haha") }
        assertIs<LlmOutcome.Done<PredictResult>>(r)
        assertEquals("vb-llm", gatherThread, "the gather step runs on the model's worker")
        assertEquals(2, seen.size)
        assertEquals(listOf("lol", "haha"), r.value.words)
        assertEquals(2, r.value.score.words.size)
        assertEquals(listOf("setContext", "topTokens", "scoreWords"), b.calls.filter { it in setOf("setContext", "topTokens", "scoreWords") })
        assertEquals(listOf("That was funny "), b.contexts.toList())
        assertEquals(listOf(listOf("lol", "haha")), b.scored.toList())
        assertTrue(r.value.context.words >= 3 && r.value.context.prefixTokens > 0, "context size is reported")
        assertEquals(0, b.callsWithoutModel.get())
    }

    @Test fun noModelAndNoTokensAreReportedNotThrown() {
        val b = FakeBackend()
        val e = engine(b)
        assertIs<LlmOutcome.NoModel>(e.predictAndWait("x ") { emptyList() })
        e.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e.predictAndWait("x ") { emptyList() }, "the backend has no next tokens")
    }

    @Test fun anEmptyGatherSkipsScoring() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)) }
        val e = engine(b); e.setModel(model.path)
        val r = e.predictAndWait("x ") { emptyList() }
        assertIs<LlmOutcome.Done<PredictResult>>(r)
        assertTrue(r.value.words.isEmpty() && b.scored.isEmpty())
    }

    @Test fun aPredictionNeverCancelsOrReplacesAScoreRequest() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)); stepDelayMs = 60 }
        val e = engine(b); e.setModel(model.path)
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val done = CountDownLatch(2)
        e.score(ScoreRequest("hello ", listOf("a", "b"), 1)) { order += if (it is LlmOutcome.Done) "score" else "score-lost"; done.countDown() }
        Thread.sleep(30)   // the score request is running now
        e.predict("hello ", 50, { listOf("a") }) { order += if (it is LlmOutcome.Done) "predict" else "predict-lost"; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("score", "predict"), order.toList(), "the running score request finished, the prediction ran after it")
    }

    @Test fun aNewerPredictionSupersedesAnOlderOne() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)); stepDelayMs = 60 }
        val e = engine(b); e.setModel(model.path)
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val done = CountDownLatch(2)
        e.predict("one ", 50, { listOf("a") }) { order += if (it is LlmOutcome.Done) "first" else "first-lost"; done.countDown() }
        Thread.sleep(30)
        e.predict("one two ", 50, { listOf("a") }) { order += if (it is LlmOutcome.Done) "second" else "second-lost"; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("first-lost", "second"), order.toList())
    }
}
