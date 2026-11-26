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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The two thread settings (docs/engine-decoder.md section 71): the compute threads wait instead of spinning (default), and the thread count. */
class ThreadWaitTest {
    private lateinit var model: File
    private val backend = FakeBackend()
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-wait", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { ThreadCpu.override = null; engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(setup: ThreadSetup = ThreadSetup(), threads: Int = 4) =
        LlmEngine(backend, settings = LlmEngine.Settings(threads = threads, thread = setup)).also { engines += it; it.setModel(model.path) }

    private fun score(e: LlmEngine) {
        val done = CountDownLatch(1)
        e.score(ScoreRequest("hello ", listOf("world"))) { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun theDefaultSetupWaitsAndEveryPresetKeepsThePollLevelAsAnotherSetting() {
        assertTrue(ThreadSetup().waits)
        assertEquals(ThreadSetup.POLL_WAIT, ThreadSetup.PRESETS[0].poll)
        for ((i, p) in ThreadSetup.PRESETS.withIndex()) {
            assertEquals(i, ThreadSetup.presetIndex(p), "preset $i")
            assertEquals(i, ThreadSetup.presetIndex(p.withWait(false)), "preset $i spinning")
            assertFalse(p.withWait(false).waits)
            assertEquals(ThreadSetup.POLL_SPIN, p.withWait(false).poll)
            assertEquals(p, p.withWait(false).withWait(true))
        }
    }

    @Test fun theThreadCountRowCyclesAutomaticOneToFour() {
        var c = 0
        val seen = ArrayList<Int>()
        repeat(6) { c = LlmPrefs.nextThreadChoice(c); seen.add(c) }
        assertEquals(listOf(1, 2, 3, 4, 0, 1), seen)
        assertEquals(0, LlmPrefs.nextThreadChoice(6), "a larger number stored by an older build goes back to automatic")
    }

    @Test fun waitingIsTheDefaultAtLoadAndSpinningIsAppliedWhenChosen() {
        val e = engine()
        score(e)
        assertTrue("configureThreads" !in backend.calls, "the native default waits: nothing to configure")
        e.setThreadSetup(e.threadSetup().withWait(false))
        score(e)
        assertEquals(ThreadSetup.POLL_SPIN, backend.threadSetup?.poll)
        e.setThreadSetup(e.threadSetup().withWait(true))
        score(e)
        assertEquals(ThreadSetup.POLL_WAIT, backend.threadSetup?.poll)
        e.unloadNow()
        val spinning = engine(ThreadSetup().withWait(false))
        score(spinning)
        assertEquals(ThreadSetup.POLL_SPIN, backend.threadSetup?.poll, "a spinning choice is applied after the load")
    }

    @Test fun theThreadCountReachesTheLoadedModel() {
        val e = engine(threads = 4)
        score(e)
        e.setThreads(2)
        score(e)
        assertEquals(2, backend.threads)
        assertEquals(2, e.threads())
    }

    @Test fun eachCallReportsWallTimeCpuTimeAndTheSettingsInEffect() {
        val clock = AtomicLong(0)
        ThreadCpu.override = { clock.addAndGet(9_000_000) }
        val e = engine(threads = 3)
        val seen = ArrayList<List<Long>>()
        val latch = CountDownLatch(2)
        e.cpuListener = { _, _ -> }
        e.callListener = { _, wall, cpu, threads, poll -> synchronized(seen) { seen.add(listOf(wall, cpu, threads.toLong(), poll.toLong())) }; latch.countDown() }
        score(e)
        e.setThreadSetup(e.threadSetup().withWait(false))
        score(e)
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(2, seen.size)
        assertTrue(seen.all { it[0] > 0 && it[1] == 9_000_000L && it[2] == 3L }, "$seen")
        assertEquals(listOf(ThreadSetup.POLL_WAIT.toLong(), ThreadSetup.POLL_SPIN.toLong()), seen.map { it[3] })
    }
}
