// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The app's thread-priority step reaches the model worker (LlmEngine.niceOverride) without changing anything when it is not set. */
class EngineNiceTest {
    private lateinit var model: File
    private val backend = FakeBackend()
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(setup: ThreadSetup = ThreadSetup(), nice: Int = ThreadSetup.NO_NICE): LlmEngine =
        LlmEngine(backend, settings = LlmEngine.Settings(thread = setup)).also { engines += it; it.niceOverride = nice; it.setModel(model.path) }

    private fun score(e: LlmEngine) {
        val done = CountDownLatch(1)
        e.score(ScoreRequest("hello ", listOf("world"))) { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun withoutAnOverrideNothingIsAskedOfTheBackend() {
        score(engine())
        assertTrue("setWorkerNice" !in backend.calls)
        assertEquals(ThreadSetup.NO_NICE, backend.workerNice)
    }

    @Test fun theOverrideIsAppliedAfterThePriorityAndBeforeTheLoad() {
        score(engine(nice = -4))
        assertEquals(-4, backend.workerNice)
        assertTrue(backend.calls.indexOf("setWorkerPriority") < backend.calls.indexOf("setWorkerNice"))
        assertTrue(backend.calls.indexOf("setWorkerNice") < backend.calls.indexOf("load"), "the compute threads inherit it")
    }

    @Test fun aSetupThatIsNotTheDefaultKeepsItsOwnPriority() {
        score(engine(setup = ThreadSetup.PRESETS[1], nice = -4))
        assertEquals(ThreadSetup.PRIORITY_FOREGROUND, backend.workerPriority)
        assertTrue("setWorkerNice" !in backend.calls)
    }

    @Test fun theProviderValueIsUsedAtALoadWhenNoOverrideIsSetYetAndTheOverrideWins() {
        try {
            LlmEngine.niceProvider = { -4 }
            score(engine())
            assertEquals(-4, backend.workerNice)
            assertTrue(backend.calls.indexOf("setWorkerNice") < backend.calls.indexOf("load"), "before the compute threads exist")
            val b2 = FakeBackend()
            val e = LlmEngine(b2).also { engines += it; it.niceOverride = -2; it.setModel(model.path) }
            score(e)
            assertEquals(-2, b2.workerNice)
        } finally { LlmEngine.niceProvider = null }
    }

    @Test fun aProviderThatSaysNothingOrFailsChangesNothing() {
        try {
            LlmEngine.niceProvider = { ThreadSetup.NO_NICE }
            score(engine())
            assertTrue("setWorkerNice" !in backend.calls)
            LlmEngine.niceProvider = { throw IllegalStateException("x") }
            val b2 = FakeBackend()
            val e = LlmEngine(b2).also { engines += it; it.setModel(model.path) }
            score(e)
            assertTrue("load" in b2.calls && "setWorkerNice" !in b2.calls)
        } finally { LlmEngine.niceProvider = null }
    }

    @Test fun theLoadedListenerIsToldOncePerLoadAndItsFailureIsIgnored() {
        val told = java.util.concurrent.atomic.AtomicInteger()
        try {
            LlmEngine.loadedListener = { told.incrementAndGet(); throw IllegalStateException("x") }
            val e = engine()
            score(e)
            assertEquals(1, told.get())
            assertEquals(1, e.loadCount)
            assertTrue(backend.calls.indexOf("load") >= 0)
        } finally { LlmEngine.loadedListener = null }
    }


    @Test fun theOverrideIsAppliedAgainWhenTheSetupChanges() {
        val e = engine(nice = 5)
        score(e)
        assertEquals(5, backend.workerNice)
        e.setThreadSetup(ThreadSetup(pool = true, priority = ThreadSetup.PRIORITY_NORMAL, affinity = false, poll = ThreadSetup.POLL_SPIN))
        score(e)
        assertEquals(2, backend.calls.count { it == "setWorkerNice" })
    }
}
