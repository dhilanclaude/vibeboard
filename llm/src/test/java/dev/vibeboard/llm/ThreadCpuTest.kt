// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The battery account of the model: the engine reports the CPU time of the model threads per job, by purpose. */
class ThreadCpuTest {
    private lateinit var model: File
    private var engine: LlmEngine? = null

    @BeforeTest fun setUp() { model = File.createTempFile("vb-cpu", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { ThreadCpu.override = null; engine?.shutdown(); model.delete() }

    @Test fun eachJobReportsTheModelThreadsCpuTimeUnderItsPurpose() {
        val clock = AtomicLong(0)
        ThreadCpu.override = { clock.addAndGet(7_000_000) }   // each reading: 7 ms more than the one before (a job reads twice: 7 ms of CPU in it)
        val e = LlmEngine(FakeBackend()).also { engine = it; it.setModel(model.path) }
        val seen = ArrayList<Pair<Int, Long>>()
        val latch = CountDownLatch(2)
        e.cpuListener = { p, n -> synchronized(seen) { seen.add(p to n) }; latch.countDown() }
        e.score(ScoreRequest("hello", listOf("a"), 1), Purpose.DECISION) { }
        e.score(ScoreRequest("hello", listOf("a"), 1), Purpose.SHADOW) { }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "two reports")
        assertEquals(setOf(Purpose.DECISION, Purpose.SHADOW), seen.map { it.first }.toSet().intersect(setOf(Purpose.DECISION, Purpose.SHADOW)))
        assertTrue(seen.all { it.second == 7_000_000L }, "$seen")
    }

    @Test fun withoutAListenerTheThreadsAreNotRead() {
        var reads = 0
        ThreadCpu.override = { reads++; 0L }
        val e = LlmEngine(FakeBackend()).also { engine = it; it.setModel(model.path) }
        val latch = CountDownLatch(1)
        e.score(ScoreRequest("hello", listOf("a"), 1)) { latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(0, reads)
    }
}
