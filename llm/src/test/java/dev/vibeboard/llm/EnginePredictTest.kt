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

    @Test fun theChanceOfAnEmojiIsReadFromTheSameDistributionWhenAsked() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(7, -1f)); emojiNext = 0.25 }
        val e = engine(b); e.setModel(model.path)
        e.predictAndWait("so ") { emptyList() }
        assertEquals(0, b.calls.count { it == "emojiStart" }, "nobody asked")
        val got = ArrayList<Pair<String, Double>>()
        e.emojiTap = { t, p -> got += t to p }
        e.predictAndWait("so fun ") { emptyList() }
        assertEquals(listOf("so fun " to 0.25), got)
        e.emojiTap = { _, _ -> throw IllegalStateException() }
        assertIs<LlmOutcome.Done<PredictResult>>(e.predictAndWait("so ") { emptyList() }, "an error there does not cost the prediction")
    }

    @Test fun anEmptyGatherSkipsScoring() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)) }
        val e = engine(b); e.setModel(model.path)
        val r = e.predictAndWait("x ") { emptyList() }
        assertIs<LlmOutcome.Done<PredictResult>>(r)
        assertTrue(r.value.words.isEmpty() && b.scored.isEmpty())
    }

    /** the model-time budget (Purpose): a prediction goes before log-only shadow scoring; the running shadow request is put back, never lost */
    @Test fun aPredictionNeverLosesAScoreRequest() {
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)); stepDelayMs = 60 }
        val e = engine(b); e.setModel(model.path)
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val done = CountDownLatch(2)
        e.score(ScoreRequest("hello ", listOf("a", "b"), 1)) { order += if (it is LlmOutcome.Done) "score" else "score-lost"; done.countDown() }
        Thread.sleep(30)   // the score request is running now
        e.predict("hello ", 50, { listOf("a") }) { order += if (it is LlmOutcome.Done) "predict" else "predict-lost"; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("predict", "score"), order.toList(), "the running shadow request was put back, ran after the prediction and was answered")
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

    @Test fun aRequestThatArrivesWhileTheModelLoadsDoesNotAbortTheLoad() {
        // the real load evaluates the priming text with the cancel flag: a cancel meanwhile made it fail ("priming evaluation failed") and the model stayed unavailable for minutes
        val b = FakeBackend().apply { topTokenList = listOf(TokenScore(1, -1f)); loadDelayMs = 300 }
        val e = engine(b); e.setModel(model.path)
        val first = CountDownLatch(1)
        e.score(ScoreRequest("hello ", listOf("a"), 1)) { first.countDown() }      // the first request starts the load
        Thread.sleep(80)                                                           // the model is loading now
        e.predict("hello there ", 50, { listOf("a") }) { }                          // a prediction arrives
        e.preload { _, _ -> }                                                      // a control task arrives
        e.setThreads(2)
        e.score(ScoreRequest("hello there ", listOf("a"), 2)) { }                  // and the next word
        val until = System.currentTimeMillis() + 5000
        while (e.state != LlmEngine.State.Ready && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(LlmEngine.State.Ready, e.state, "the model loaded (last error: ${e.lastError})")
        assertEquals(1, b.loadCount.get())
        assertEquals("", e.lastError)
        assertTrue(first.await(5, TimeUnit.SECONDS))
    }
}
