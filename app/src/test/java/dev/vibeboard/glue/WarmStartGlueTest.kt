// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * p2-warmstart: the model is woken when a field starts, a finished prefetch marks the context warm (so the first word of a field, and the first word after a
 * pause, are decided with the model), and the cascade says WHY it could not ask the model ([ModelWhy]).
 */
class WarmStartGlueTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val stages = CopyOnWriteArrayList<Pair<String, Float>>()
    private var enabled = true
    private var now = 1_000_000L
    private var loadingFlag = false
    private var unusableFlag = false
    private lateinit var core: LlmGlueCore

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) = false
        override fun attachStage(eventId: Long, stage: String, ms: Float) = false
        override fun timing(stage: String, ms: Float, n: Int) { stages += stage to ms }
        override fun overlay(line: String) {}
    }

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-warm", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        waitFor { engine.state != LlmEngine.State.NoModel }
        core = LlmGlueCore({ enabled }, { 0L }, { l -> ShadowScorer(engine, l) }, sink, nowMs = { now },
            modelReady = { engine.state == LlmEngine.State.Ready }, modelLoading = { loadingFlag }, modelUnusable = { unusableFlag },
            prefetcher = { c -> engine.prefetch(c) { info -> if (info != null) core.markWarm() } })
    }

    @AfterTest fun tearDown() { engine.shutdown(); model.delete() }

    private fun waitFor(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 8000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(cond())
    }

    @Test fun theReasonFollowsTheStateOfTheModel() {
        assertEquals(LlmEngine.State.Unloaded, engine.state)
        assertEquals(ModelWhy.NOT_LOADED, core.cascadeWhy(), "installed but not loaded")
        loadingFlag = true
        assertEquals(ModelWhy.LOADING, core.cascadeWhy())
        loadingFlag = false; unusableFlag = true
        assertEquals(ModelWhy.UNUSABLE, core.cascadeWhy(), "the engine gave up")
        unusableFlag = false; enabled = false
        assertEquals(ModelWhy.OFF, core.cascadeWhy())
        enabled = true
        assertTrue(!core.cascadeReady())
    }

    @Test fun wakingLoadsAnUnloadedModelAndWarmsItsContextSoTheFirstWordCanAskIt() {
        assertEquals(ModelWhy.NOT_LOADED, core.cascadeWhy())
        core.wake()
        assertTrue(core.cascadeWhy() in listOf(ModelWhy.LOADING, ModelWhy.COLD, ModelWhy.READY), "after the wake the model is on its way: ${core.cascadeWhy()}")
        waitFor { core.cascadeWhy() == ModelWhy.READY }
        assertTrue(core.cascadeReady() && backend.loadCount.get() == 1, "one load, then ready")
        assertTrue(stages.any { it.first == "llm_wake" } && stages.any { it.first == "llm_wake_ready" }, "$stages")
    }

    @Test fun aLoadedModelWithNothingEvaluatedIsColdUntilThePrefetchFinishes() {
        engine.prefetch("x ") {}; waitFor { engine.state == LlmEngine.State.Ready }
        assertEquals(ModelWhy.COLD, core.cascadeWhy(), "loaded, but nothing of this field evaluated yet")
        core.prefetch("hello there ")
        waitFor { core.cascadeWhy() == ModelWhy.READY }
    }

    @Test fun afterAPauseTheContextIsColdAgainAndAPrefetchWarmsItInsteadOfDroppingTheModel() {
        core.wake(); waitFor { core.cascadeReady() }
        now += LlmGlueCore.WARM_MS - 1
        assertTrue(core.cascadeReady())
        now += 2
        assertEquals(ModelWhy.COLD, core.cascadeWhy(), "a pause over the warm window")
        core.prefetch("some text ")
        waitFor { core.cascadeReady() }
        assertEquals(1, backend.loadCount.get(), "the model stayed loaded")
    }

    @Test fun anUnloadMakesTheContextColdAtOnce() {
        core.wake(); waitFor { core.cascadeReady() }
        core.markCold()
        assertEquals(ModelWhy.COLD, core.cascadeWhy())
    }

    @Test fun aFieldStartForgetsTheWarmMarkAndTheWakeSetsItAgain() {
        core.wake(); waitFor { core.cascadeReady() }
        core.clearSeen()
        assertEquals(ModelWhy.COLD, core.cascadeWhy(), "the field's context is gone")
        core.wake(); waitFor { core.cascadeReady() }
    }

    @Test fun nothingIsWokenWhileTheModelIsOff() {
        enabled = false
        core.wake(); core.prefetch("a ")
        Thread.sleep(100)
        assertEquals(0, backend.loadCount.get())
        assertTrue(stages.none { it.first == "llm_wake" || it.first == "llm_prefetch" })
    }

    @Test fun theReasonsHavePlainWords() {
        for (w in listOf(ModelWhy.OFF, ModelWhy.NOT_LOADED, ModelWhy.LOADING, ModelWhy.COLD, ModelWhy.UNUSABLE)) assertTrue(!ModelWhy.text(w).startsWith("no model"), ModelWhy.text(w))
        assertEquals("ready", ModelWhy.text(ModelWhy.READY))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), listOf(ModelWhy.READY, ModelWhy.OFF, ModelWhy.NOT_LOADED, ModelWhy.LOADING, ModelWhy.COLD, ModelWhy.UNUSABLE), "the numbers are in exports")
    }
}
