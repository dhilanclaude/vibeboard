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

    /** a marker as an earlier process left it: written [ageMs] ago (the load back-off counts from the marker's time; an hour is past every back-off) */
    private fun writeMarker(text: String, ageMs: Long = 3_600_000L) { marker().writeText(text); marker().setLastModified(System.currentTimeMillis() - ageMs) }

    @Test fun aPinnedModelIsGuardedLikeAnyOtherModel() {
        // a known (hash-verified) file can be killed for lack of memory too: it gets the marker, the automatic retry and the refusal
        writeMarker("5\n\n")
        val b = FakeBackend(); val spy = MarkerSpy(b, marker())
        val e = LlmEngine(spy, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e.setModel(model.path, pinned = true)
        assertTrue(!e.lastLoadDidNotFinish(), "before the one automatic retry the screen says nothing")
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b.loadCount.get()); assertTrue(!marker().exists() && !e.lastLoadDidNotFinish())
        assertEquals("6\n\nauto\n", spy.seen, "the marker was written for the load of the pinned model")
        // the retry died too: refused, until the user asks again
        writeMarker("3\n\nauto\n")
        val b2 = FakeBackend()
        val e2 = LlmEngine(b2, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e2.setModel(model.path, pinned = true)
        assertIs<LlmOutcome.Failed>(e2.scoreAndWait("hello", listOf("a")))
        assertEquals(0, b2.loadCount.get(), "refused"); assertTrue(e2.lastLoadDidNotFinish())
        e2.retryAfterInterruption()
        assertIs<LlmOutcome.Done<ScoreResult>>(e2.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b2.loadCount.get())
    }

    @Test fun anUnknownModelIsLoadedAgainAfterOneUnfinishedLoadAndRefusedAfterTwoInARow() {
        val b = FakeBackend()
        // first: one unfinished load in the past
        writeMarker("1\n\n")
        var spy = MarkerSpy(b, marker())
        var e = LlmEngine(spy, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals("2\n\n", spy.seen, "this load is the second one that was started in a row: the count was written before it")
        assertTrue(!marker().exists() && !e.lastLoadDidNotFinish(), "a finished load resets the count")
        // then: two unfinished loads in a row and the one automatic retry did not return either (the marker says "auto")
        writeMarker("3\n\nauto\n")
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

    @Test fun twoUnfinishedLoadsGetOneAutomaticRetryAtTheNextStartBeforeTheGuardGivesUp() {
        writeMarker("2\n\n")                                  // the process died inside two loads in a row; no retry made yet
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val b = FakeBackend(); val spy = MarkerSpy(b, marker())
        val e = LlmEngine(spy, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e.eventListener = LlmEngine.EngineListener { kind, _ -> events += kind }
        e.setModel(model.path)
        assertTrue(!e.lastLoadDidNotFinish(), "before the retry the screen says nothing")
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(1, b.loadCount.get(), "the retry loaded the model")
        assertEquals("3\n\nauto\n", spy.seen, "the count goes on and the marker says that the retry was made")
        assertTrue(!marker().exists() && !e.lastLoadDidNotFinish(), "it returned: the guard is gone")
        assertTrue("llm_load_unfinished" in events && "llm_load_auto_retry" in events && "llm_load_refused" !in events, "$events")
        // the retry itself died: the next start refuses and counts it
        writeMarker("3\n\nauto\n")
        val ev2 = java.util.concurrent.CopyOnWriteArrayList<String>()
        val b2 = FakeBackend()
        val e2 = LlmEngine(b2, "", LlmEngine.Settings(), System::currentTimeMillis).also { engines += it }
        e2.eventListener = LlmEngine.EngineListener { kind, _ -> ev2 += kind }
        e2.setModel(model.path)
        assertIs<LlmOutcome.Failed>(e2.scoreAndWait("hello", listOf("a")))
        assertEquals(0, b2.loadCount.get()); assertTrue(e2.lastLoadDidNotFinish())
        assertTrue("llm_load_refused" in ev2 && "llm_load_auto_retry" !in ev2, "$ev2")
    }

    @Test fun aMarkerOfAnotherAppVersionDoesNotCount() {
        writeMarker("7\n1.0/10\n")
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
        writeMarker("3\n\nauto\n")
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
        run { val end = System.currentTimeMillis() + 5000; while (e.state != LlmEngine.State.Unavailable && System.currentTimeMillis() < end) Thread.sleep(2) }   // the outcome is delivered before the worker counts the failure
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

    // ---- the block after repeated failures (p2-llmwait): only real errors count, it starts short and doubles, and the timing log says what happened

    @Test fun repeatedFailuresBlockShortlyFirstThenLongerAndTheLogSaysWhy() {
        var now = 0L
        val b = FakeBackend(failScoring = true)
        val e = engine(b, LlmEngine.Settings(maxConsecutiveFailures = 3, firstBlockMs = 30_000, retryAfterFailureMs = 5 * 60_000), clock = { now })
        val events = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Float>>()
        e.eventListener = LlmEngine.EngineListener { k, ms -> events += k to ms }
        e.setModel(model.path)
        val threeFailures = {
            val n = events.count { it.first == "llm_blocked" }
            repeat(3) { assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a"))) }
            val end = System.currentTimeMillis() + 5000   // the outcome is delivered before the worker counts the failure
            while (events.count { it.first == "llm_blocked" } == n && System.currentTimeMillis() < end) Thread.sleep(2)
        }
        threeFailures()
        assertEquals(LlmEngine.State.Unavailable, e.state)
        assertEquals(3, events.count { it.first == "llm_fail_score" })
        assertEquals(listOf(30_000f), events.filter { it.first == "llm_blocked" }.map { it.second }, "the first block: 30 s")
        assertEquals(1, events.count { it.first == "llm_unload_failure" })
        // during the block: refused without a native call, and counted
        val calls = b.calls.size
        now += 10_000
        assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a")))
        assertEquals(calls, b.calls.size)
        assertEquals(20_000f, events.single { it.first == "llm_refused_blocked" }.second)
        // after it, three more failures: twice as long
        now += 21_000
        threeFailures()
        assertEquals(listOf(30_000f, 60_000f), events.filter { it.first == "llm_blocked" }.map { it.second })
        // a success resets it: the next block is short again
        now += 61_000
        b.failScoring = false
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a")))
        b.failScoring = true
        threeFailures()
        assertEquals(listOf(30_000f, 60_000f, 30_000f), events.filter { it.first == "llm_blocked" }.map { it.second })
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L), (0..5).map { e.blockLengthMs(it) }, "doubling up to 5 min")
    }

    @Test fun cancelledCallsAndAThrowingCandidateGathererAreNotModelFailures() {
        val b = FakeBackend(stepDelayMs = 40).apply { topTokenList = listOf(TokenScore(1, -1f)) }
        val e = engine(b, LlmEngine.Settings(maxConsecutiveFailures = 3))
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        e.eventListener = LlmEngine.EngineListener { k, _ -> events += k }
        e.setModel(model.path)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("warm", listOf("a")))
        // predictions replaced while they run: each is canceled (Superseded), many in a row
        val outcomes = java.util.concurrent.CopyOnWriteArrayList<LlmOutcome<PredictResult>>()
        repeat(6) { i -> e.predict("text $i ", 4, { listOf("x") }) { outcomes += it }; Thread.sleep(10) }
        val end = System.currentTimeMillis() + 5000
        while (outcomes.size < 6 && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(outcomes.count { it is LlmOutcome.Superseded } >= 3, "replaced predictions: ${outcomes.map { it::class.simpleName }}")
        // a gatherer that throws: the request fails, the model does not
        b.stepDelayMs = 0
        repeat(4) { assertIs<LlmOutcome.Failed>(e.await<PredictResult> { cb -> e.predict("more ", 4, { throw IllegalStateException("x") }, cb) }) }
        assertEquals(4, events.count { it == "llm_gather_error" })
        assertTrue(events.none { it.startsWith("llm_fail_") || it == "llm_blocked" }, "$events")
        assertEquals(LlmEngine.State.Ready, e.state)
        assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("after", listOf("a")))
    }

    @Test fun theBoundaryTapGetsTheLongerListOfTheSameDistributionAndThePredictionItsOwnTopK() {
        val b = FakeBackend().apply { topTokenList = List(30) { TokenScore(it, -1f - it) }; pieceOf = { " w$it" } }
        val e = engine(b)
        e.setModel(model.path)
        // no tap: the prediction reads its own k only, no texts
        val r0 = e.await<PredictResult> { cb -> e.predict("a b ", 4, { listOf("x") }, cb) }
        assertEquals(4, (r0 as LlmOutcome.Done<PredictResult>).value.topTokens.size)
        assertTrue("tokenPieces" !in b.calls, "${b.calls}")
        val got = AtomicReference<Triple<String, List<TokenScore>, List<String>>>()
        e.boundaryTokens = 20
        e.boundaryTap = LlmEngine.BoundaryTap { text, tokens, pieces -> got.set(Triple(text, tokens, pieces)) }
        val seen = AtomicReference<List<TokenScore>>()
        val r = e.await<PredictResult> { cb -> e.predict("c d ", 4, { t -> seen.set(t); listOf("x") }, cb) }
        assertEquals(4, (r as LlmOutcome.Done<PredictResult>).value.topTokens.size)
        assertEquals(4, seen.get().size)
        assertEquals("c d ", got.get().first)
        assertEquals(20, got.get().second.size)
        assertEquals((0 until 20).map { " w$it" }, got.get().third)
        // a tap that throws: the prediction is unaffected
        e.boundaryTap = LlmEngine.BoundaryTap { _, _, _ -> throw IllegalStateException("x") }
        assertIs<LlmOutcome.Done<PredictResult>>(e.await<PredictResult> { cb -> e.predict("e f ", 4, { listOf("x") }, cb) })
    }

    // ---- health counters: the load guard hands a name (a number to count) to LlmEngine.healthSink, whichever listener is set

    private fun healthNames(block: () -> Unit): List<String> {
        val got = java.util.concurrent.CopyOnWriteArrayList<String>()
        LlmEngine.healthSink = { got += it }
        try { block() } finally { LlmEngine.healthSink = null }
        return got
    }

    @Test fun healthCounterLoadUnfinishedIsCountedOncePerStartThatFindsTheMarker() {
        writeMarker("1\n\n")   // an hour old: no back-off
        val got = healthNames { val e = engine(FakeBackend()); e.setModel(model.path); assertIs<LlmOutcome.Done<ScoreResult>>(e.scoreAndWait("hello", listOf("a"))); e.scoreAndWait("hello", listOf("a")) }
        assertEquals(listOf("load_unfinished"), got)
        assertEquals(emptyList(), healthNames { val e = engine(FakeBackend()); e.setModel(model.path); e.scoreAndWait("hello", listOf("a")) }, "no marker: nothing counted")
    }

    @Test fun healthCounterLoadBackoffIsCountedWhenTheStartHasToWait() {
        writeMarker("1\n\n", ageMs = 1_000L)   // a minute of back-off, counted from the marker's time
        val got = healthNames { val e = engine(FakeBackend()); e.setModel(model.path); e.scoreAndWait("hello", listOf("a")) }
        assertEquals(listOf("load_unfinished", "load_backoff"), got)
    }

    @Test fun healthCounterLoadRefusedIsCountedWhenTheRetryDidNotReturnEither() {
        writeMarker("3\n\nauto\n")
        val got = healthNames { val e = engine(FakeBackend()); e.setModel(model.path); assertIs<LlmOutcome.Failed>(e.scoreAndWait("hello", listOf("a"))) }
        assertEquals(listOf("load_unfinished", "load_refused"), got)
    }

    @Test fun healthCounterLoadNoMemoryIsCountedOncePerEpisode() {
        val s = LlmEngine.Settings(memoryProbe = { ModelMemory.Probe(1L shl 20) })   // 1 MB free: the memory rule refuses the file
        val b = FakeBackend()
        val got = healthNames { val e = engine(b, s); e.setModel(model.path); e.scoreAndWait("hello", listOf("a")); e.scoreAndWait("hello", listOf("a")) }
        assertEquals(listOf("load_no_memory"), got)
        assertEquals(0, b.loadCount.get())
    }
}
