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

class LlmEngineTest {
    private lateinit var model: File
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(b: FakeBackend, s: LlmEngine.Settings = LlmEngine.Settings(), clock: () -> Long = System::currentTimeMillis) =
        LlmEngine(b, "", s, clock).also { engines += it }

    private fun <T> LlmEngine.await(call: ((LlmOutcome<T>) -> Unit) -> Unit): LlmOutcome<T> {
        val latch = CountDownLatch(1)
        val ref = AtomicReference<LlmOutcome<T>>()
        call { ref.set(it); latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome")
        return ref.get()
    }

    private fun LlmEngine.scoreAndWait(text: String, words: List<String>) =
        await<ScoreResult> { cb -> score(ScoreRequest(text, words, 1), cb) }

    @Test fun scoresAndReloadsLazily() {
        val b = FakeBackend()
        val e = engine(b)
        assertIs<LlmOutcome.NoModel>(e.scoreAndWait("hello", listOf("a")))
        e.setModel(model.path)
        val r = e.scoreAndWait("hello wor", listOf("world", "word"))
        assertIs<LlmOutcome.Done<ScoreResult>>(r)
        assertEquals(2, r.value.score.words.size)
        assertEquals(1, b.loadCount.get())
        assertEquals(LlmEngine.State.Ready, e.state)
        assertEquals(0, b.callsWithoutModel.get())
    }


    /** a backend that shows what the marker file says at the moment the model is being loaded */
    private class MarkerSpy(val inner: FakeBackend, val marker: File) : LlmBackend by inner {
        @Volatile var seen: String? = null
        override fun load(path: String, contextTokens: Int, threads: Int): String { seen = try { marker.readText() } catch (_: Exception) { null }; return inner.load(path, contextTokens, threads) }
    }

    private fun marker() = File(model.path + LlmEngine.LOAD_MARKER)

    @Test fun aPinnedModelNeverGetsAMarkerAndIsNeverRefused() {
        marker().writeText("5\n\n")                                  // stale: some process died during a load long ago
        val b = FakeBackend(); val spy = MarkerSpy(b, marker())
        val e = LlmEngine(spy, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e.setModel(model.path, pinned = true)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b.loadCount.get()); assertTrue(!marker().exists() && !e.lastLoadDidNotFinish())
        assertEquals(null, spy.seen, "no marker was written for the load")
    }

    @Test fun anUnknownModelIsLoadedAgainAfterOneUnfinishedLoadAndRefusedAfterTwoInARow() {
        val b = FakeBackend()
        // first: one unfinished load in the past
        marker().writeText("1\n\n")
        var spy = MarkerSpy(b, marker())
        var e = LlmEngine(spy, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals("2\n\n", spy.seen, "this load is the second one that was started in a row: the count was written before it")
        assertTrue(!marker().exists() && !e.lastLoadDidNotFinish(), "a finished load resets the count")
        // then: two unfinished loads in a row
        marker().writeText("2\n\n")
        val b2 = FakeBackend()
        e = LlmEngine(b2, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(0, b2.loadCount.get(), "refused")
        assertTrue(e.lastLoadDidNotFinish()); assertEquals(LlmEngine.State.Unavailable, e.state); assertTrue(marker().exists())
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(0, b2.loadCount.get())
        e.retryAfterInterruption()
        assertTrue(!e.lastLoadDidNotFinish() && !marker().exists())
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b2.loadCount.get()); assertTrue(!marker().exists())
    }

    @Test fun aMarkerOfAnotherAppVersionDoesNotCount() {
        marker().writeText("7\n1.0/10\n")
        val b = FakeBackend()
        val e = LlmEngine(b, "", LlmEngine.Settings(appVersion = "1.1/11"), System::currentTimeMillis).also { engines += it }
        e.setModel(model.path)
        assertTrue(!e.lastLoadDidNotFinish(), "after an update the screen says nothing")
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b.loadCount.get()); assertTrue(!marker().exists())
    }

    @Test fun theMarkerIsRemovedWhenALoadFailsOrThrows() {
        val b = FakeBackend(loadError = "bad file")
        val e = engine(b)
        e.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertTrue(!marker().exists() && !e.lastLoadDidNotFinish(), "a load that returned an error is not an unfinished load")
        val t = FakeBackend(throwOnLoad = true)
        val e2 = engine(t)
        e2.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e2.scoreAndWait("hello", listOf("a")))
        assertTrue(!marker().exists() && !e2.lastLoadDidNotFinish())
    }

    @Test fun aNewlyImportedModelIsAFreshStart() {
        marker().writeText("2\n\n")
        val b = FakeBackend()
        val e = engine(b)
        e.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        marker().delete()                                         // what ModelStore.install does
        e.setModel(model.path)                                    // what the import does next
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
    }

    @Test fun latestWinsAndCancelsTheRunningRequest() {
        val b = FakeBackend(stepDelayMs = 400)
        val e = engine(b)
        e.setModel(model.path)
        e.await<Unit> { cb -> e.preload { _, _ -> cb(LlmOutcome.Done(Unit)) } }
        val outcomes = java.util.Collections.synchronizedList(ArrayList<String>())
        val done = CountDownLatch(3)
        fun submit(tag: String) = e.score(ScoreRequest("text $tag", listOf("x"), 0)) {
            outcomes += tag + ":" + (if (it is LlmOutcome.Done) "done" else if (it is LlmOutcome.Superseded) "superseded" else "other")
            done.countDown()
        }
        submit("a")
        Thread.sleep(80)       // a is running
        submit("b")            // waits; cancels a
        submit("c")            // replaces b
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertTrue("a:superseded" in outcomes && "b:superseded" in outcomes && "c:done" in outcomes, outcomes.toString())
        assertTrue(b.cancelCount.get() >= 1)
    }

    @Test fun failedLoadIsContainedAndRetriedLater() {
        var now = 0L
        val b = FakeBackend(loadError = "bad model")
        val e = engine(b, LlmEngine.Settings(retryAfterFailureMs = 1000), clock = { now })
        e.setModel(model.path)
        val r = e.scoreAndWait("hello", listOf("a"))
        assertIs<LlmOutcome.Failed>(r)
        assertEquals(LlmEngine.State.Unavailable, e.state)
        assertEquals(0, b.callsWithoutModel.get())
        assertTrue("setContext" !in b.calls)
        // within the cool-down no further load attempt
        val loads = b.calls.count { it == "load" }
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(loads, b.calls.count { it == "load" })
        // after the cool-down it tries again, and now succeeds
        b.loadError = ""
        now += 2000
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(LlmEngine.State.Ready, e.state)
    }

    @Test fun throwingNativeCallsAreContained() {
        val b = FakeBackend(throwOnLoad = true)
        val e = engine(b)
        e.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(LlmEngine.State.Unavailable, e.state)
    }

    @Test fun missingModelFileFailsWithoutNativeCalls() {
        val b = FakeBackend()
        val e = engine(b)
        e.setModel(File(model.parentFile, "does-not-exist.gguf").path)
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertTrue(b.calls.none { it == "load" || it == "setContext" })
    }

    @Test fun unusableBackendIsReported() {
        val b = FakeBackend(initFeatures = "")
        val e = engine(b)
        e.setModel(model.path)
        val r = e.scoreAndWait("hello", listOf("a"))
        assertIs<LlmOutcome.Failed>(r)
        assertTrue(b.calls.none { it == "load" })
    }

    @Test fun repeatedScoringFailuresUnloadAndPause() {
        val b = FakeBackend(failScoring = true)
        val e = engine(b, LlmEngine.Settings(maxConsecutiveFailures = 3, retryAfterFailureMs = 60_000))
        e.setModel(model.path)
        repeat(3) { assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a"))) }
        assertEquals(LlmEngine.State.Unavailable, e.state)
        assertTrue(!b.loaded)
        val before = b.calls.size
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(before, b.calls.size, "no native call while paused")
    }

    @Test fun idleUnloadAndReload() {
        val b = FakeBackend()
        val e = engine(b, LlmEngine.Settings(idleUnloadMs = 150))
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        val deadline = System.currentTimeMillis() + 3000
        while (b.loaded && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(!b.loaded, "unloaded after idle")
        assertEquals(LlmEngine.State.Unloaded, e.state)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello again", listOf("a")))
        assertEquals(2, b.loadCount.get())
    }

    @Test fun trimMemoryUnloadsAndRequestsReload() {
        val b = FakeBackend()
        val e = engine(b)
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        e.onTrimMemory()
        e.await<Unit> { cb -> e.exclusive({ 1 }) { cb(LlmOutcome.Done(Unit)) } }   // runs after the unload, reloads
        assertEquals(2, b.loadCount.get())
        assertEquals(1, b.unloadCount.get())
        assertEquals(0, b.callsWithoutModel.get())
    }

    @Test fun throwingListenerDoesNotKillTheWorker() {
        val b = FakeBackend()
        val e = engine(b)
        e.setModel(model.path)
        repeat(5) { e.score(ScoreRequest("hello", listOf("a"), 0)) { throw IllegalStateException("listener bug") } }
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(LlmEngine.State.Ready, e.state)
    }

    @Test fun changingTheModelPathUnloads() {
        val b = FakeBackend()
        val e = engine(b)
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        e.setModel(null)
        assertIs<LlmOutcome.NoModel>(e.scoreAndWait("hello", listOf("a")))
        assertTrue(!b.loaded)
    }
}
