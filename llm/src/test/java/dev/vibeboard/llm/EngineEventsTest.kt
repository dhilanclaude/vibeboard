// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EngineEventsTest {
    private lateinit var model: File
    private val backend = FakeBackend()
    private val events = CopyOnWriteArrayList<String>()
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(settings: LlmEngine.Settings = LlmEngine.Settings()) =
        LlmEngine(backend, settings = settings).also {
            engines += it
            it.eventListener = LlmEngine.EngineListener { kind, ms -> assertTrue(ms >= 0f); events += kind }
            it.setModel(model.path)
        }

    private fun score(e: LlmEngine) {
        val done = CountDownLatch(1)
        e.score(ScoreRequest("hello ", listOf("world"))) { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    private fun waitFor(kind: String) {
        val end = System.currentTimeMillis() + 5000
        while (kind !in events && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(kind in events, "no $kind in $events")
    }

    @Test fun loadAndTrimUnloadAreReportedAndNothingHappensWithoutARequest() {
        val e = engine()
        Thread.sleep(100)
        assertEquals(emptyList(), events.toList())
        assertTrue(backend.calls.isEmpty(), "no native call before the first request")
        score(e)
        assertEquals(listOf("llm_load"), events.toList())
        e.onTrimMemory()
        waitFor("llm_unload_trim")
        score(e)
        assertEquals(listOf("llm_load", "llm_unload_trim", "llm_load"), events.toList())
    }

    @Test fun idleAndShutdownUnloadsCarryTheirReason() {
        val e = engine(LlmEngine.Settings(idleUnloadMs = 60))
        score(e)
        waitFor("llm_unload_idle")
        score(e)
        e.shutdown()
        assertEquals(listOf("llm_load", "llm_unload_idle", "llm_load", "llm_unload_shutdown"), events.toList())
    }

    @Test fun nothingIsReportedForAnUnloadWithoutALoadedModel() {
        val e = engine()
        e.onTrimMemory()
        e.shutdown()
        assertEquals(emptyList(), events.toList())
    }
}
