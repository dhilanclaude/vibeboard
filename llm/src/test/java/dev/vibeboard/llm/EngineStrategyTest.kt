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

class EngineStrategyTest {
    private lateinit var model: File
    private val backend = FakeBackend()
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(strategy: Int) = LlmEngine(backend, settings = LlmEngine.Settings(strategy = strategy)).also { engines += it; it.setModel(model.path) }

    private fun score(e: LlmEngine) {
        val done = CountDownLatch(1)
        e.score(ScoreRequest("hello ", listOf("world"))) { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun theConfiguredStrategyIsAppliedWhenTheModelLoadsAndNotBefore() {
        val e = engine(LlmStrategy.SEQUENTIAL)
        Thread.sleep(50)
        assertTrue(backend.calls.isEmpty(), "no native call before the first request")
        score(e)
        assertEquals(LlmStrategy.SEQUENTIAL, backend.strategy)
        assertTrue(backend.calls.indexOf("setStrategy") > backend.calls.indexOf("load"))
    }

    @Test fun changingTheStrategyReachesALoadedModelAndSurvivesAReload() {
        val e = engine(LlmStrategy.BATCHED)
        score(e)
        assertEquals(LlmStrategy.BATCHED, backend.strategy)
        e.setStrategy(LlmStrategy.AUTO)
        score(e)
        assertEquals(LlmStrategy.AUTO, backend.strategy)
        assertEquals(LlmStrategy.AUTO, e.strategy())
        e.unloadNow()
        score(e)
        assertEquals(LlmStrategy.AUTO, backend.strategy, "applied again after the reload")
        assertEquals(2, backend.loadCount.get())
    }

    @Test fun theDefaultIsTheCostStrategy() {
        assertEquals(LlmStrategy.COST, LlmStrategy.DEFAULT)   // p2-llmfast: flat or batched per group by the measured decode cost
        assertEquals("flat", LlmStrategy.name(LlmStrategy.FLAT)); assertEquals("cost", LlmStrategy.name(LlmStrategy.COST))
        assertEquals("sequential", LlmStrategy.name(LlmStrategy.SEQUENTIAL))
    }

    @Test fun priorityIsSetBeforeTheModelLoadsAndTheDefaultSetupNeedsNoReconfiguration() {
        val e = engine(LlmStrategy.BATCHED)
        score(e)
        assertEquals(ThreadSetup.PRIORITY_NORMAL, backend.workerPriority)
        assertTrue(backend.calls.indexOf("setWorkerPriority") < backend.calls.indexOf("load"), "the pool's threads inherit it")
        assertTrue("configureThreads" !in backend.calls, "the native default is the default setup")
    }

    @Test fun anotherSetupIsAppliedAfterTheLoadAndOnChange() {
        val e = LlmEngine(backend, settings = LlmEngine.Settings(thread = ThreadSetup(pool = false, priority = ThreadSetup.PRIORITY_LOW))).also { engines += it; it.setModel(model.path) }
        score(e)
        assertEquals(ThreadSetup(pool = false, priority = ThreadSetup.PRIORITY_LOW), backend.threadSetup)
        assertEquals(ThreadSetup.PRIORITY_LOW, backend.workerPriority)
        e.setThreadSetup(ThreadSetup.PRESETS[1])
        score(e)
        assertEquals(ThreadSetup.PRESETS[1], backend.threadSetup)
        assertEquals(ThreadSetup.PRIORITY_FOREGROUND, backend.workerPriority)
        assertEquals(ThreadSetup.PRESETS[1], e.threadSetup())
    }

    @Test fun presetsStartWithThePoolAtNormalPriority() {
        assertEquals(ThreadSetup(), ThreadSetup.PRESETS[0])
        assertEquals(ThreadSetup.PRESETS.size, ThreadSetup.PRESET_NAMES.size)
        assertTrue(ThreadSetup.PRESETS.any { !it.pool && it.priority == ThreadSetup.PRIORITY_LOW }, "the old behaviour stays selectable")
    }
}
