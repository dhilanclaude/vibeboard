// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * End-to-end test of the JNI layer and the Kotlin engine against the real model, on the host JVM. Runs only when
 * gradle gets -Pvb.llm.libdir (directory with the host build of libvb_llm.so) and -Pvb.llm.model (GGUF file).
 */
class NativeBackendHostTest {
    private val model = System.getProperty("vb.llm.model")?.takeIf { it.isNotEmpty() && File(it).isFile }

    // ggml's threads spin at barriers and crawl when more threads are runnable than cores (a busy shared build machine):
    // two threads keep these tests quick there
    @Test fun benchmarkMeasuresAboutSixtyFourTokens() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<BenchmarkResult>()
            Benchmark.run(engine) { ref.set(it); done.countDown() }
            assertTrue(done.await(600, TimeUnit.SECONDS), "benchmark did not finish")
            val r = ref.get()
            assertTrue(r.error == null, r.error ?: "")
            assertTrue(r.evalTokens in 56..80, "evaluated ${r.evalTokens} tokens")
            assertTrue(r.msPerToken > 0 && r.scoreMs > 0 && r.candidates == 20 && (r.loadMs ?: 0.0) > 0)
            assertTrue(r.format().contains("ms/token"))
        } finally {
            engine.shutdown()
        }
    }

    @Test fun sequentialAndBatchedScoringAgreeAndStateOpsAreMeasured() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<BenchmarkResult>()
            Benchmark.run(engine) { ref.set(it); done.countDown() }
            assertTrue(done.await(600, TimeUnit.SECONDS), "benchmark did not finish")
            val r = ref.get()
            assertTrue(r.error == null, r.error ?: "")
            println("BENCHMARK-OUTPUT\n" + r.format())
            val s = r.score20!!
            assertTrue(s.batchedMs > 0 && s.sequentialMs > 0 && s.nodes > 0)
            assertEquals(s.nodes, s.sequentialDecodes, "sequential: one decode per token")
            assertTrue(s.batchedDecodes < s.sequentialDecodes, "batched needs fewer decodes")
            assertTrue((r.strategyDiff ?: 99.0) < 0.5, "strategies differ by ${r.strategyDiff}")
            assertTrue(r.appendMs != null && r.saveMs != null && r.restoreMs != null && r.consistencyOneByOne != null)
            assertTrue(r.format().lines().size <= 16 && r.probes.size >= 5)
            assertEquals(LlmStrategy.DEFAULT, engine.strategy())
        } finally {
            engine.shutdown()
        }
    }

    @Test fun scoresThroughJniWithUnicodeText() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 4))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<LlmOutcome<ScoreResult>>()
            // emoji (surrogate pairs), accents and an apostrophe in the context; candidates with an apostrophe and accents
            engine.score(ScoreRequest("I can’t believe it 😂 café time, let’s go to the ", listOf("park", "Park", "café", "don't", "", "unbelievably"), 7)) {
                ref.set(it); done.countDown()
            }
            assertTrue(done.await(60, TimeUnit.SECONDS), "no result")
            val r = ref.get()
            assertIs<LlmOutcome.Done<ScoreResult>>(r)
            val w = r.value.score.words
            assertEquals(6, w.size)
            assertTrue(w[0].scorable && w[0].logProb < 0 && w[0].logProb <= w[0].firstLogProb + 1e-4f)
            assertTrue(!w[4].scorable, "empty word is not scorable")
            assertTrue(w[5].tokenCount > 1)
            assertEquals(LlmEngine.State.Ready, engine.state)
            // same text again: everything is reused
            val again = CountDownLatch(1)
            val second = AtomicReference<LlmOutcome<ScoreResult>>()
            engine.score(ScoreRequest("I can’t believe it 😂 café time, let’s go to the ", listOf("park"), 8)) { second.set(it); again.countDown() }
            assertTrue(again.await(60, TimeUnit.SECONDS))
            val s2 = (second.get() as LlmOutcome.Done<ScoreResult>).value
            assertEquals(0, s2.context.tokensEvaluated)
            // same word, scored alone instead of with five others: K-quant models depend slightly on the batch shape
            assertEquals(w[0].logProb, s2.score.words[0].logProb, 0.05f)
            // next words
            val nw = CountDownLatch(1)
            val nwRef = AtomicReference<LlmOutcome<NextWordsResult>>()
            engine.nextWords("Thank you so much for your ", "he", 5) { nwRef.set(it); nw.countDown() }
            assertTrue(nw.await(60, TimeUnit.SECONDS))
            val words = (nwRef.get() as LlmOutcome.Done<NextWordsResult>).value.words
            assertTrue(words.isNotEmpty() && words.all { it.word.startsWith("he", ignoreCase = true) && it.logProb.isFinite() }, words.toString())
        } finally {
            engine.shutdown()
        }
    }
}
