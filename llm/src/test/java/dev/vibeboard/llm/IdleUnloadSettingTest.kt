// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The idle-unload setting: the defaults by model size, the cycle of the row, and the engine keeping a model loaded for "never". */
class IdleUnloadSettingTest {
    private fun <T> LlmEngine.await(call: ((LlmOutcome<T>) -> Unit) -> Unit): LlmOutcome<T> {
        val latch = java.util.concurrent.CountDownLatch(1)
        val ref = java.util.concurrent.atomic.AtomicReference<LlmOutcome<T>>()
        call { ref.set(it); latch.countDown() }
        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS), "no outcome")
        return ref.get()
    }
    private fun LlmEngine.scoreAndWait(text: String, words: List<String>) =
        await<ScoreResult> { cb -> score(ScoreRequest(text, words, 1), cb) }
    private val engines = ArrayList<LlmEngine>()
    private val files = ArrayList<File>()
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; files.forEach { it.delete() } }

    @Test fun aSmallModelStaysLoadedByDefaultAndALargeOneIsUnloadedAfterTenMinutes() {
        val mb = 1024L * 1024
        assertEquals("never", LlmPrefs.idleChoiceOf(null, 80 * mb))
        assertEquals("never", LlmPrefs.idleChoiceOf("", 149 * mb))
        assertEquals("10m", LlmPrefs.idleChoiceOf(null, 150 * mb), "150 MB and above: the current behavior")
        assertEquals("10m", LlmPrefs.idleChoiceOf(null, 229 * mb))
        assertEquals("10m", LlmPrefs.idleChoiceOf(null, 0), "no model file known: the current behavior")
        assertEquals("1h", LlmPrefs.idleChoiceOf("1h", 80 * mb), "a stored choice wins over the size")
        assertEquals("10m", LlmPrefs.idleChoiceOf("10m", 80 * mb))
        assertEquals(0L, LlmPrefs.idleMs("never")); assertEquals(600_000L, LlmPrefs.idleMs("10m")); assertEquals(3_600_000L, LlmPrefs.idleMs("1h"))
    }

    @Test fun theRowCyclesTenMinutesOneHourNever() {
        assertEquals("1h", LlmPrefs.nextIdleChoice("10m")); assertEquals("never", LlmPrefs.nextIdleChoice("1h")); assertEquals("10m", LlmPrefs.nextIdleChoice("never"))
    }

    @Test fun neverKeepsTheModelLoadedAndASettingChangeTakesEffectWithoutARestart() {
        val model = File.createTempFile("vb-idle", ".gguf").apply { writeText("GGUF") }.also { files += it }
        val b = FakeBackend()
        val e = LlmEngine(b, "", LlmEngine.Settings(idleUnloadMs = 0L), System::currentTimeMillis).also { engines += it }
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        Thread.sleep(400)
        assertTrue(b.loaded && b.loadCount.get() == 1, "never: still loaded after being idle")
        e.setIdleUnload(100)                                           // the user picks a time: it applies to the loaded model
        val deadline = System.currentTimeMillis() + 3000
        while (b.loaded && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(!b.loaded, "unloaded once a time is set")
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello again", listOf("a")))
        assertEquals(2, b.loadCount.get())
        e.setIdleUnload(0L)
        Thread.sleep(400)
        assertTrue(b.loaded && b.loadCount.get() == 2, "never again: stays")
        assertEquals(0L, e.idleUnloadMs())
    }
}
