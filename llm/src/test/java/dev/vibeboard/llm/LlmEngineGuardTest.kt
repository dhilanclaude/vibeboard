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

/**
 * The load guard: a load that never finished (the process died inside it) is not tried again at every key press or restart (a back-off counted from the
 * marker), for every model; a file that does not fit in the memory the device has free is not loaded at all (and asked again later).
 */
class LlmEngineGuardTest {
    private lateinit var model: File
    private val engines = ArrayList<LlmEngine>()
    @Volatile private var now = 0L

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm-guard", ".gguf").apply { writeText("GGUF") }; now = System.currentTimeMillis() }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; File(model.path + LlmEngine.LOAD_MARKER).delete(); model.delete() }

    private fun marker() = File(model.path + LlmEngine.LOAD_MARKER)
    private fun engine(b: FakeBackend, s: LlmEngine.Settings = LlmEngine.Settings()) = LlmEngine(b, "", s, nowMs = { now }).also { engines += it }

    private fun LlmEngine.scoreAndWait(text: String, words: List<String>): LlmOutcome<ScoreResult> {
        val latch = CountDownLatch(1)
        val ref = AtomicReference<LlmOutcome<ScoreResult>>()
        score(ScoreRequest(text, words, 1)) { ref.set(it); latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome")
        return ref.get()
    }

    @Test fun theBackoffDoublesAndIsCapped() {
        val e = engine(FakeBackend())
        assertEquals(LlmEngine.BACKOFF_FIRST_MS, e.unfinishedBackoffMs(1))
        assertEquals(2 * LlmEngine.BACKOFF_FIRST_MS, e.unfinishedBackoffMs(2))
        assertEquals(4 * LlmEngine.BACKOFF_FIRST_MS, e.unfinishedBackoffMs(3))
        assertEquals(LlmEngine.BACKOFF_MAX_MS, e.unfinishedBackoffMs(30))
        assertEquals(LlmEngine.BACKOFF_FIRST_MS, e.unfinishedBackoffMs(0))
    }

    @Test fun aLoadThatDidNotFinishIsNotRetriedUntilTheBackoffHasPassed() {
        for (pinned in listOf(false, true)) {
            marker().writeText("1\n\n")   // written just now: the process died inside the load a moment ago
            now = System.currentTimeMillis()
            val b = FakeBackend()
            val e = engine(b)
            e.setModel(model.path, pinned = pinned)
            // every key press asks: none of them loads
            repeat(5) { assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a"))) }
            assertEquals(0, b.loadCount.get(), "pinned=$pinned: no load during the back-off")
            assertTrue(e.loadWaitMs() > 0, "the screen can say how long")
            assertTrue(marker().exists(), "the marker stays")
            now += LlmEngine.BACKOFF_FIRST_MS + 5_000L
            assertEquals(0L, e.loadWaitMs())
            assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
            assertEquals(1, b.loadCount.get(), "pinned=$pinned: loaded after the back-off")
            assertTrue(!marker().exists())
        }
    }

    @Test fun aSecondUnfinishedLoadWaitsLonger() {
        marker().writeText("2\n\n")
        now = System.currentTimeMillis()
        val b = FakeBackend()
        val e = engine(b)
        e.setModel(model.path)
        now += LlmEngine.BACKOFF_FIRST_MS + 5_000L
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(0, b.loadCount.get())
        assertTrue(e.loadWaitMs() > 0, "two in a row wait twice as long: still waiting after one back-off")
        now += LlmEngine.BACKOFF_FIRST_MS
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b.loadCount.get(), "the automatic retry after the wait")
    }

    @Test fun aMarkerFromTheFutureCountsFromNow() {
        marker().writeText("1\n\n"); marker().setLastModified(System.currentTimeMillis() + 3_600_000L)
        now = System.currentTimeMillis()
        val e = engine(FakeBackend())
        e.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertTrue(e.loadWaitMs() in 1..LlmEngine.BACKOFF_FIRST_MS, "a clock set back does not block for hours: ${e.loadWaitMs()}")
    }

    @Test fun aFileThatDoesNotFitInTheFreeMemoryIsNotLoaded() {
        val free = AtomicReference(ModelMemory.Probe(50L shl 20))   // 50 MB free: even this tiny file needs the runtime's overhead
        val b = FakeBackend()
        val e = engine(b, LlmEngine.Settings(memoryProbe = { free.get() }))
        e.setModel(model.path)
        repeat(3) { assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a"))) }
        assertEquals(0, b.loadCount.get(), "no load was tried")
        assertEquals(LlmEngine.State.Unavailable, e.state)
        assertTrue("memory" in e.lastError, e.lastError)
        assertTrue(!marker().exists(), "a refusal is not an unfinished load")
        // memory came back: asked again after the retry time, and not before
        free.set(ModelMemory.Probe(3000L shl 20))
        now += LlmEngine.MEMORY_RETRY_MS / 2
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(0, b.loadCount.get())
        now += LlmEngine.MEMORY_RETRY_MS
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b.loadCount.get())
    }

    @Test fun aWarningOrAnUnknownMemoryStillLoads() {
        val b = FakeBackend()
        val e = engine(b, LlmEngine.Settings(memoryProbe = { null }))
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        val b2 = FakeBackend()
        val e2 = engine(b2, LlmEngine.Settings(memoryProbe = { ModelMemory.Probe(4000L shl 20, lowRam = true) }))
        e2.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e2.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b2.loadCount.get())
    }
}
