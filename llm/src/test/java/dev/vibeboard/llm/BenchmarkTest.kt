// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BenchmarkTest {
    @Test fun measuresAgainstTheFakeBackend() {
        val model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") }
        val b = FakeBackend()
        val engine = LlmEngine(b)
        try {
            engine.setModel(model.path)
            val latch = CountDownLatch(1)
            val ref = AtomicReference<BenchmarkResult>()
            Benchmark.run(engine) { ref.set(it); latch.countDown() }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            val r = ref.get()
            assertNull(r.error)
            assertNotNull(r.loadMs)
            assertEquals(Benchmark.CANDIDATES.size, r.candidates)
            assertTrue(r.evalTokens > 0 && r.msPerToken > 0)
            assertEquals(4, b.threads, "thread count restored after the sweep")
            val text = r.format()
            assertTrue("ms/token" in text && "Score 20: batched" in text && "sequential" in text && "Score 10:" in text && "Append 1 word" in text, text)
            assertTrue(text.lines().size <= 16, "compact: ${text.lines().size} lines")
            assertTrue("One-token decode" in text && r.probes.size >= 9, text)
            assertEquals(ThreadSetup(), b.threadSetup, "the setup in use is restored after the probes")
            assertEquals(ThreadSetup.PRIORITY_NORMAL, b.workerPriority)
            assertNotNull(r.score20); assertNotNull(r.appendMs); assertNotNull(r.saveMs)
            assertEquals(0.0, r.strategyDiff!!, 0.0)
            assertEquals(0, b.callsWithoutModel.get())
            assertEquals(LlmStrategy.DEFAULT, b.strategy, "the strategy in use is restored after comparing both")
        } finally {
            engine.shutdown(); model.delete()
        }
    }

    @Test fun reportsLoadFailure() {
        val model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") }
        val engine = LlmEngine(FakeBackend(loadError = "bad"))
        try {
            engine.setModel(model.path)
            val latch = CountDownLatch(1)
            val ref = AtomicReference<BenchmarkResult>()
            Benchmark.run(engine) { ref.set(it); latch.countDown() }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertNotNull(ref.get().error)
            assertTrue(ref.get().format().startsWith("Benchmark failed"))
        } finally {
            engine.shutdown(); model.delete()
        }
    }
}
